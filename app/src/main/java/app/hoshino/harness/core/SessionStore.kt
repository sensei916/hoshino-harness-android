package app.hoshino.harness.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 订阅 [HarnessClient.events]，按会话归约出 [SessionState]。应用级单例（见 [Hoshino]）。
 *
 * 性能要点（M2.7）：
 * - 流式 delta 约每帧（[coalesceMs]）合并提交一次；任何非 delta 事件到来前先冲刷，保证顺序不变。
 * - 文本用 [StreamText] 追加，O(delta)；工具/终端输出只留尾部 [OutputTail.TAIL_LIMIT]。
 * - 状态按轮次分组：一次更新只复制最后一组的条目，其他轮次的 [TurnItems] 保持同一实例。
 * - 轨迹只存摘要。
 * - 只在内存保留最近 [maxRetainedSessions] 个会话（运行中、有排队消息、正在被界面订阅的会话不淘汰）；
 *   被淘汰的会话由 [HarnessClient.releaseSession] 释放，切回时从 dsh 持久化重放恢复。
 */
class SessionStore(
    private val client: HarnessClient,
    private val scope: CoroutineScope,
    private val maxRetainedSessions: Int = 4,
    private val coalesceMs: Long = 32,
    private val maxTrajectoryEntries: Int = 1000,
    /** 步骤计时的时钟（测试可注入）。 */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val awaitFrame: suspend () -> Unit = { delay(coalesceMs) },
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private val reducer = SessionReducer(clock, wallClock, maxTrajectoryEntries)

    private val statesLock = Any()
    /** 访问顺序的 LinkedHashMap = LRU。 */
    private val states = LinkedHashMap<String, MutableStateFlow<SessionState>>(16, 0.75f, true)
    private val evicted = HashSet<String>()

    private val pendingLock = Any()
    private val pending = LinkedHashMap<String, Pair<HarnessEvent, StringBuilder>>()
    private var flushScheduled = false
    /** Multiple screens can observe the same end-of-turn event; only one may claim its followup. */
    private val claimedFollowups = LinkedHashSet<Pair<String, String>>()

    /** 归约次数统计（测试与诊断用）。 */
    @Volatile var reduceCount: Long = 0; private set
    @Volatile var publishCount: Long = 0; private set

    init {
        scope.launch { client.events.collect { dispatch(it) } }
    }

    /** 事件入口（测试可直接调用）。 */
    fun dispatch(e: HarnessEvent) {
        when (e) {
            is HarnessEvent.AssistantDelta -> buffer("a|${e.sessionId}|${e.id}", e, e.delta)
            is HarnessEvent.ThinkingDelta -> buffer("t|${e.sessionId}|${e.id}", e, e.delta)
            is HarnessEvent.ToolCallOutput -> buffer("o|${e.sessionId}|${e.id}", e, e.delta)
            else -> synchronized(pendingLock) { flushLocked(); reduce(e) }
        }
    }

    /** 立即提交所有攒着的 delta（测试用；正常路径由定时器提交）。 */
    fun flushNow() = synchronized(pendingLock) { flushLocked() }

    private fun buffer(key: String, e: HarnessEvent, delta: String) = synchronized(pendingLock) {
        val hit = pending[key]
        if (hit == null) {
            // 新条目的第一个 delta 立即提交，首字不等待。
            if (pending.isEmpty() && !flushScheduled) {
                reduce(e)
                scheduleFlush()
                return@synchronized
            }
            pending[key] = e to StringBuilder(delta)
            if (!flushScheduled) scheduleFlush()
        } else hit.second.append(delta)
    }

    private fun scheduleFlush() {
        flushScheduled = true
        scope.launch {
            awaitFrame()
            synchronized(pendingLock) {
                flushScheduled = false
                flushLocked()
            }
        }
    }

    private fun flushLocked() {
        if (pending.isEmpty()) return
        val batch = pending.values.toList(); pending.clear()
        for ((e, text) in batch) reduce(
            when (e) {
                is HarnessEvent.AssistantDelta -> e.copy(delta = text.toString())
                is HarnessEvent.ThinkingDelta -> e.copy(delta = text.toString())
                is HarnessEvent.ToolCallOutput -> e.copy(delta = text.toString())
                else -> e
            },
        )
    }

    // ------------------------------------------------------------------ 会话保留（LRU）

    private fun flow(sessionId: String): MutableStateFlow<SessionState> {
        var restore = false
        val result = synchronized(statesLock) {
            states[sessionId] ?: MutableStateFlow(SessionState()).also {
                states[sessionId] = it
                restore = evicted.remove(sessionId)
            }
        }
        if (restore) client.retainSession(sessionId)
        trim()
        return result
    }

    /** 当前在内存中的会话 id（最近访问的在后）。 */
    fun retainedSessions(): List<String> = synchronized(statesLock) { states.keys.toList() }

    private fun pinned(flow: MutableStateFlow<SessionState>): Boolean {
        val s = flow.value
        return s.running || s.queued.isNotEmpty() || flow.subscriptionCount.value > 0
    }

    private fun trim() {
        if (!client.sessionRestoreSupported) return
        val released = mutableListOf<String>()
        synchronized(statesLock) {
            if (states.size <= maxRetainedSessions) return@synchronized
            val newest = states.keys.last()
            val it = states.entries.iterator()
            while (states.size > maxRetainedSessions && it.hasNext()) {
                val (id, f) = it.next()
                // 刚被访问的会话（正要被显示或刚收到事件）永不淘汰。
                if (id == newest || pinned(f)) continue
                it.remove(); evicted.add(id); released.add(id)
            }
        }
        for (id in released) client.releaseSession(id)
    }

    fun state(sessionId: String): StateFlow<SessionState> = flow(sessionId).asStateFlow()

    fun enqueue(sessionId: String, message: QueuedMessage) =
        flow(sessionId).update { it.copy(queued = it.queued + message) }

    fun removeQueued(sessionId: String, messageId: String) =
        flow(sessionId).update { s -> s.copy(queued = s.queued.filterNot { it.id == messageId }) }

    fun popQueued(sessionId: String): QueuedMessage? {
        var popped: QueuedMessage? = null
        flow(sessionId).update { s ->
            popped = s.queued.firstOrNull()
            if (popped == null) s else s.copy(queued = s.queued.drop(1))
        }
        return popped
    }

    internal fun claimFollowup(e: HarnessEvent.TurnFinished): QueuedMessage? {
        if (e.replayed || e.cancelled || e.failure != null || e.turnId.isBlank()) return null
        synchronized(pendingLock) {
            val key = e.sessionId to e.turnId
            if (key in claimedFollowups) return null
            val state = flow(e.sessionId)
            while (true) {
                val s = state.value
                if (s.running) return null
                val q = s.queued.firstOrNull { !it.id.startsWith("waiting:") && it.turnOptions != null } ?: return null
                val rest = s.queued.filterNot { it.id == q.id }
                if (state.compareAndSet(s, s.copy(queued = rest))) {
                    claimedFollowups.add(key)
                    if (claimedFollowups.size > 256) claimedFollowups.iterator().also { it.next(); it.remove() }
                    return q
                }
            }
        }
    }

    fun clear(sessionId: String) {
        synchronized(statesLock) { states.remove(sessionId); evicted.remove(sessionId) }
    }

    // ------------------------------------------------------------------ 归约

    private fun reduce(e: HarnessEvent) {
        reduceCount++
        flow(e.sessionId).update { s -> reducer.reduceState(s, e) }
        publishCount++
        if (e is HarnessEvent.TurnFinished) trim()
    }

}
