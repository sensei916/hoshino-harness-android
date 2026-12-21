package app.hoshino.harness.ui.chat

import androidx.compose.runtime.Immutable
import app.hoshino.harness.core.ApprovalDecision
import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.DeliveredFile
import app.hoshino.harness.core.DiffState
import app.hoshino.harness.core.TailSnapshot
import app.hoshino.harness.core.SessionState
import app.hoshino.harness.core.TurnItems
import app.hoshino.harness.core.TurnMark
import java.util.IdentityHashMap

/**
 * 一轮的展示结构（m2.29 Codex 式）：用户消息 → 步骤流（思考/工具/命令/改文件/中间回复/审批/提问，按发生顺序，
 * 审批与提问内联在流里）→ 最终回答 → 交付文件 → 用量。[actions] 是流里仍待用户处理的条目（待审批、待回答、待确认的 diff）。
 * [rows] 是这一轮在消息列表里的行（显示顺序），每行一个 LazyColumn item，带稳定 key 与 contentType。
 */
@Immutable
data class TurnPresentation(
    val id: String,
    val user: ChatItem.User?,
    val process: List<ChatItem>,
    val finalItems: List<ChatItem>,
    val actions: List<ChatItem>,
    val files: List<DeliveredFile> = emptyList(),
    val rows: List<ChatRow> = emptyList(),
)

/** 消息列表的一行。都是不可变的：已完成轮次的行在后续更新里是同一个实例，Compose 直接跳过。 */
@Immutable
sealed interface ChatRow {
    val turnKey: String
    val key: String
    val contentType: String

    @Immutable
    data class UserRow(override val turnKey: String, val item: ChatItem.User) : ChatRow {
        override val key get() = "u:${item.id}"
        override val contentType get() = "user"
    }

    /**
     * 一轮的步骤流。[live] = 这一轮仍在运行（展开、实时更新）；结束后折叠成「已完成 N 步 · 用时」。
     * [startedAt]/[finishedAt] 来自轮次标记，[durationMs] 优先用内核报的本轮用时。
     */
    @Immutable
    data class ProcessRow(
        override val turnKey: String,
        val items: List<ChatItem>,
        val waiting: Boolean,
        val live: Boolean = false,
        val startedAt: Long = 0L,
        val finishedAt: Long = 0L,
        val durationMs: Long = 0L,
        val elapsedStart: Long? = null,
        val measuredDuration: Long? = null,
    ) : ChatRow {
        override val key get() = "p:$turnKey"
        override val contentType get() = "process"
    }

    @Immutable
    data class ItemRow(override val turnKey: String, val item: ChatItem) : ChatRow {
        override val key get() = "i:${item.id}"
        override val contentType get() = when (item) {
            is ChatItem.Assistant -> "assistant"
            is ChatItem.Approval -> "approval"
            is ChatItem.Question -> "question"
            is ChatItem.Diff -> "diff"
            is ChatItem.UsageFooter -> "usage"
            is ChatItem.Notice -> "notice"
            else -> "item"
        }
    }

    @Immutable
    data class FilesRow(override val turnKey: String, val files: List<DeliveredFile>) : ChatRow {
        override val key get() = "f:$turnKey"
        override val contentType get() = "files"
    }
}

/**
 * 把 [SessionState] 变成按轮次的展示结构，并按 [TurnItems] 身份缓存：
 * 已完成轮次的 [TurnItems] 在流式更新里始终是同一个实例，因此只有当前轮会被重新计算。
 * 纯 Kotlin，无 Compose 依赖，可在 JVM 单测里断言重算次数。
 */
class TurnPresenter {
    private class Entry(val collapse: Boolean, val files: List<DeliveredFile>, val timing: Timing, val presentation: TurnPresentation)

    /** 本轮是否在跑、开始/结束时刻（参与缓存判定：轮次结束时条目实例可能不变，但要从「进行中」变成折叠）。 */
    data class Timing(
        val live: Boolean = false, val startedAt: Long = 0L, val finishedAt: Long = 0L,
        val elapsedStart: Long? = null, val measuredDuration: Long? = null,
    )

    private var cache = IdentityHashMap<TurnItems, Entry>()
    private var lastDeliveries: List<DeliveredFile>? = null
    private var lastMarks: List<TurnMark>? = null
    private var previousTurns: List<TurnItems>? = null
    private var previousCollapse: Boolean? = null
    private var presentedPrefix: List<TurnPresentation>? = null
    private var placement: Map<String, List<DeliveredFile>> = emptyMap()
    private var indexedMarks: List<TurnMark>? = null
    private var marksByGroup: Map<String, TurnMark> = emptyMap()

    /** 计算过的轮次数（测试/诊断用）。 */
    var turnsComputed: Long = 0; private set
    var placementsComputed: Long = 0; private set
    internal var markIndexesComputed: Long = 0; private set

    /** Historical group visits, not elapsed UI frames or a device benchmark. */
    internal var historyTurnsVisited: Long = 0; private set

    fun present(state: SessionState, collapseApprovals: Boolean): List<TurnPresentation> {
        val turns = state.turns
        val oldTurns = previousTurns
        val sameHistory = turns === oldTurns || (turns is TailSnapshot && oldTurns is TailSnapshot &&
            turns.prefix === oldTurns.prefix && turns.tail.key == oldTurns.tail.key)
        val metadataChanged = state.deliveries !== lastDeliveries || state.turnMarks !== lastMarks
        if (!sameHistory || metadataChanged) {
            placement = placeDeliveries(state.deliveries, state.turnMarks, turns)
            lastDeliveries = state.deliveries
            lastMarks = state.turnMarks
            placementsComputed++
        }
        // Token streaming replaces items, not immutable history marks. Rebuild only when that snapshot changes.
        if (indexedMarks !== state.turnMarks) {
            // 一组可能对应多个 dsh 轮次（插话）：开始取最早，结束取最晚。
            val index = HashMap<String, TurnMark>(state.turnMarks.size * 2)
            for (mark in state.turnMarks) {
                val previous = index[mark.groupKey]
                index[mark.groupKey] = if (previous == null) mark else previous.copy(
                    startedAt = minOf(previous.startedAt, mark.startedAt),
                    finishedAt = maxOf(previous.finishedAt, mark.finishedAt),
                    elapsedStart = mark.elapsedStart ?: previous.elapsedStart,
                    elapsedMs = if (previous.elapsedMs != null && mark.elapsedMs != null) previous.elapsedMs + mark.elapsedMs else null,
                )
            }
            marksByGroup = index
            indexedMarks = state.turnMarks
            markIndexesComputed++
        }
        val last = turns.lastOrNull()
        val oldLast = oldTurns?.lastOrNull()
        val oldLastEntry = oldLast?.let { cache[it] }
        fun calculate(group: TurnItems): Entry {
            val files = placement[group.key].orEmpty()
            val mark = marksByGroup[group.key]
            val live = state.running && group === last
            val timing = Timing(
                live, mark?.startedAt ?: 0L, if (live) 0L else mark?.finishedAt ?: 0L,
                if (live) state.pendingTurn?.elapsedStart ?: mark?.elapsedStart else null,
                if (live) null else mark?.elapsedMs,
            )
            val hit = cache[group]
            if (hit != null && hit.collapse == collapseApprovals && hit.files == files && hit.timing == timing) return hit
            val before = hit ?: if (group.key == oldLast?.key) oldLastEntry else null
            val result = reuseRows(before?.presentation, presentTurn(group, files, collapseApprovals, timing))
            turnsComputed++
            return Entry(collapseApprovals, files, timing, result)
        }

        val prefix = presentedPrefix
        previousTurns = turns
        val sameStyle = previousCollapse == collapseApprovals
        previousCollapse = collapseApprovals
        if (last != null && sameHistory && sameStyle && !metadataChanged && prefix != null) {
            // No guessing by count, timestamp, ID, or first/last item. The store guarantees this
            // exact immutable prefix is shared. A historical correction always takes the slow path.
            val entry = calculate(last)
            if (oldLast !== last && oldLast != null) cache.remove(oldLast)
            cache[last] = entry
            return TailSnapshot(prefix, entry.presentation)
        }

        val next = IdentityHashMap<TurnItems, Entry>(turns.size)
        val history = ArrayList<TurnPresentation>((turns.size - 1).coerceAtLeast(0))
        for (i in 0 until turns.lastIndex) {
            val group = turns[i]
            val entry = calculate(group)
            next[group] = entry
            history.add(entry.presentation)
            historyTurnsVisited++
        }
        val result = if (last != null) {
            val entry = calculate(last)
            next[last] = entry
            TailSnapshot(history, entry.presentation)
        } else emptyList()
        cache = next
        presentedPrefix = history
        return result
    }

    /** 新旧展示中 key 相同且内容相等的行，沿用旧实例（Compose 用引用比较即可判定未变化）。 */
    private fun reuseRows(previous: TurnPresentation?, next: TurnPresentation): TurnPresentation {
        if (previous == null) return next
        val old = HashMap<String, ChatRow>(previous.rows.size * 2).apply { previous.rows.forEach { put(it.key, it) } }
        var reused = false
        val rows = next.rows.map { row -> val o = old[row.key]; if (o != null && o !== row && o == row) { reused = true; o } else row }
        return if (reused) next.copy(rows = rows) else next
    }

    companion object {
        /**
         * m2.29：除用户消息、最终回答（最后一条助手消息，且其后没有别的过程步骤）与用量外，全部按发生顺序进步骤流；
         * 审批 / 提问 / 待确认 diff 内联在流里（[TurnPresentation.actions] 仍列出待处理的，供通知与测试使用）。
         * [collapseApprovals] 保留签名兼容旧调用，已不影响布局（处理过的审批在流里就是一行）。
         */
        fun presentTurn(group: TurnItems, files: List<DeliveredFile>, @Suppress("UNUSED_PARAMETER") collapseApprovals: Boolean, timing: Timing = Timing()): TurnPresentation {
            val items = group.items
            val user = items.firstOrNull() as? ChatItem.User
            val lastAssistant = items.indexOfLast { it is ChatItem.Assistant }
            // 回答之后若还有过程步骤（模型说完一句又去调工具），它只是中间回复，留在流里。
            val final = if (lastAssistant >= 0 && items.subList(lastAssistant + 1, items.size).all { it is ChatItem.UsageFooter || it is ChatItem.Notice }) items[lastAssistant] else null
            val actions = ArrayList<ChatItem>()
            val finals = ArrayList<ChatItem>()
            val process = ArrayList<ChatItem>()
            for (item in items) {
                when {
                    item === user -> Unit
                    item === final || item is ChatItem.UsageFooter || (item is ChatItem.Tool && item.name in setOf("render_interactive_ui","custom_ai_propose_patch") && item.status == app.hoshino.harness.core.ToolStatus.Success && !item.callId.isNullOrBlank()) -> finals.add(item)
                    else -> {
                        process.add(item)
                        if (item is ChatItem.Approval && item.decision == null || item is ChatItem.Question && item.answer == null || item is ChatItem.Diff && item.state == DiffState.Pending) actions.add(item)
                    }
                }
            }
            // 待确认的 diff 是事后复核，不算「等你处理」（否则这一轮永远不折叠）。
            val waiting = actions.any { it is ChatItem.Approval || it is ChatItem.Question }
            val usage = finals.filterIsInstance<ChatItem.UsageFooter>().lastOrNull()?.usage?.durationMs ?: 0L
            val rows = ArrayList<ChatRow>(items.size + 2)
            user?.let { rows.add(ChatRow.UserRow(group.key, it)) }
            if (process.any { it !is ChatItem.Notice } || timing.live && user != null) rows.add(ChatRow.ProcessRow(group.key, process, waiting, timing.live, timing.startedAt, timing.finishedAt, usage, timing.elapsedStart, timing.measuredDuration))
            else process.forEach { rows.add(ChatRow.ItemRow(group.key, it)) }
            // 文件卡紧跟最终回答，在用量脚注之前。
            var filesPlaced = files.isEmpty()
            for (item in finals) {
                if (!filesPlaced && item is ChatItem.UsageFooter) { rows.add(ChatRow.FilesRow(group.key, files)); filesPlaced = true }
                rows.add(ChatRow.ItemRow(group.key, item))
            }
            if (!filesPlaced) rows.add(ChatRow.FilesRow(group.key, files))
            return TurnPresentation(user?.id ?: group.key, user, process, finals, actions, files, rows)
        }

        /**
         * 交付文件归属：
         * 1. 有 turnId 且该轮在本会话中 → 该轮；
         * 2. 否则按 deliveredAt 归到开始时间不晚于它的最近一轮（早于所有轮次则归第一轮）；
         * 3. 都没有（无时间或无轮次标记）→ 最后一轮。
         */
        fun placeDeliveries(deliveries: List<DeliveredFile>, marks: List<TurnMark>, turns: List<TurnItems>): Map<String, List<DeliveredFile>> {
            if (deliveries.isEmpty() || turns.isEmpty()) return emptyMap()
            val keys = HashSet<String>(turns.size * 2).apply { turns.forEach { add(it.key) } }
            val byTurn = HashMap<String, String>(marks.size * 2).apply { marks.forEach { if (it.groupKey in keys) put(it.turnId, it.groupKey) } }
            val timed = marks.filter { it.groupKey in keys && it.startedAt > 0 }.sortedBy { it.startedAt }
            val last = turns.last().key
            // 插话（steer）的用户消息在界面上另起一组，但仍属于同一个 dsh 轮次：把文件放到该轮最后一个插话分组里，
            // 让文件卡紧跟这一轮真正的最终回答。只跨过没有自己轮次标记、且以插话开头的分组。
            val marked = HashSet<String>(marks.size * 2).apply { marks.forEach { add(it.groupKey) } }
            val index = HashMap<String, Int>(turns.size * 2).apply { turns.forEachIndexed { i, t -> put(t.key, i) } }
            fun spanEnd(key: String): String {
                var i = index[key] ?: return key
                while (i + 1 < turns.size) {
                    val next = turns[i + 1]
                    if (next.key in marked || (next.items.firstOrNull() as? ChatItem.User)?.steer != true) break
                    i++
                }
                return turns[i].key
            }
            val out = LinkedHashMap<String, MutableList<DeliveredFile>>()
            for (f in deliveries) {
                val key = f.turnId?.let { byTurn[it] }?.let(::spanEnd)
                    ?: if (f.deliveredAt > 0 && timed.isNotEmpty()) {
                        var lo = 0; var hi = timed.lastIndex; var found = -1
                        while (lo <= hi) { val mid = (lo + hi) ushr 1; if (timed[mid].startedAt <= f.deliveredAt) { found = mid; lo = mid + 1 } else hi = mid - 1 }
                        spanEnd(timed[if (found < 0) 0 else found].groupKey)
                    } else last
                out.getOrPut(key) { ArrayList() }.add(f)
            }
            return out
        }

        /** 折叠后留在过程组里的一行小字，例如「已允许 · write report.md」。 */
        fun approvalLine(item: ChatItem.Approval): String {
            val verb = when (item.decision) {
                ApprovalDecision.AllowOnce -> "已允许"
                ApprovalDecision.AllowSession -> "已允许（本会话）"
                ApprovalDecision.Deny -> "已拒绝"
                null -> "等待审批"
            }
            val first = item.detail.lineSequence().firstOrNull()?.trim().orEmpty()
            val looksLikePath = first.isNotEmpty() && first.length <= 160 && !first.startsWith("{") &&
                (first.contains('/') || first.contains('.') && !first.contains(' '))
            val target = if (looksLikePath) first.trimEnd('/').substringAfterLast('/') else null
            val command = item.command.lineSequence().firstOrNull()?.trim()?.take(80).orEmpty()
            val what = listOfNotNull(command.takeIf { it.isNotEmpty() }, target?.takeIf { it.isNotEmpty() && !command.contains(it) })
                .joinToString(" ").ifBlank { item.title }
            return "$verb · $what"
        }
    }
}

/** 兼容旧调用：一次性按用户消息分组展示（不折叠已处理审批）。 */
internal fun presentTurns(items: List<ChatItem>): List<TurnPresentation> =
    TurnPresenter().present(SessionState.of(items), collapseApprovals = false)

/** 消息列表的行（反向，配合 reverseLayout）。只在展示结果变化时重建。 */
fun flattenRowsReversed(turns: List<TurnPresentation>): List<ChatRow> {
    val out = ArrayList<ChatRow>(turns.sumOf { it.rows.size })
    for (t in turns.indices.reversed()) { val rows = turns[t].rows; for (r in rows.indices.reversed()) out.add(rows[r]) }
    return out
}


internal data class TurnJump(val listIndex: Int, val turnNumber: Int)
internal const val MAX_TURN_JUMPS = 24

/** Chronological guides over reverse-layout message rows. Sampling affects only the rail, never the conversation. */
internal fun turnJumps(rows: List<ChatRow>, maxVisible: Int): List<TurnJump> {
    val count = rows.count { it is ChatRow.UserRow }
    val size = minOf(count, maxVisible, MAX_TURN_JUMPS)
    if (size < 3) return emptyList()
    val out = ArrayList<TurnJump>(size)
    var number = count
    for (i in rows.indices) {
        if (rows[i] !is ChatRow.UserRow) continue
        // Pick both ends and evenly spaced positions. Long multiplication also avoids overflow.
        val latestOffset = (out.size.toLong() * (count - 1) / (size - 1)).toInt()
        if (count - number == latestOffset) {
            out.add(TurnJump(i + 1, number)) // +1 for the bottom LazyColumn spacer
            if (out.size == size) break
        }
        number--
    }
    return out.asReversed()
}
