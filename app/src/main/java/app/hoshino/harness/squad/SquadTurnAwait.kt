package app.hoshino.harness.squad

import app.hoshino.harness.core.ConnectionState
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.SquadTurnReceipt
import app.hoshino.harness.ui.squad.publicSquadText
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.flow.*
import app.hoshino.harness.squad.SquadCoordinator.Answer
import app.hoshino.harness.squad.SquadCoordinator.TurnAborted

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun SquadCoordinator.awaitTurn(session: String, submitted: Deferred<Unit>, onStarted: suspend () -> Unit,
                              onTerminal: suspend () -> Unit, preview: (String) -> Unit): Answer = coroutineScope {
    val started = CompletableDeferred<String>()
    val activity = Channel<Unit>(Channel.CONFLATED)
    val recovery = Channel<SquadTurnReceipt>(1)
    val inbox = Channel<HarnessEvent>(64)
    // Subscribe synchronously before issuing the HTTP prompt. The bounded channel builds
    // backpressure, but never samples or drops chunks as a way of animating the reply.
    val feed = launch(start = CoroutineStart.UNDISPATCHED) {
        transport.events.filter { it.sessionId == session }.collect { inbox.send(it) }
    }
    suspend fun readObserved(id: String): SquadTurnReceipt? =
        withTimeoutOrNull(4_000L) {
            try { transport.recover(session, id) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
    suspend fun recoverObserved(id: String): Boolean {
        val receipt = readObserved(id) ?: return false
        // Concurrent probes target the same observed turn; a full slot already
        // contains its authoritative receipt and is not a reason to fail the scope.
        recovery.trySend(receipt)
        return true
    }
    val watchdog = launch {
        submitted.await()
        val observed = deadline(SquadDispatchStep.EventStart, eventStartTimeout,
            "内核确认接收，但本机没有收到这一轮的开始事件；不会自动补发") { started.await() }
        // This is a silence budget, not a three-minute limit on a reply that is still arriving.
        val hardEnd = android.os.SystemClock.elapsedRealtime() + hardTurnTimeout
        while (true) {
            val remaining = hardEnd - android.os.SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            if (withTimeoutOrNull(minOf(turnTimeout, remaining)) { activity.receive() } == null) break
        }
        if (!recoverObserved(observed)) throw SquadDispatchException(SquadDispatchStep.TurnEnd,
            "没有收到本轮结束确认，且未找到本轮完成记录；已收到的正文会保留，不会自动重发")
    }
    val linkHadGap = java.util.concurrent.atomic.AtomicBoolean(false)
    val link = transport.connectionState?.let { state ->
        launch {
            while (isActive) {
                // NativeKernel maps SessionClient's real "reconnecting" notification
                // to Connecting, while a fully stopped/lost kernel is Disconnected.
                val lost = state.first { it != ConnectionState.Connected }
                linkHadGap.set(true)
                val observed = if (started.isCompleted) started.await() else null
                if (observed != null && recoverObserved(observed)) return@launch
                // A transport bounce is not an upstream failure. Keep exactly the same
                // subscription alive for a short grace period. Do not prompt/steer again.
                // While the native socket is actively reconnecting, let the ordinary
                // silence/hard deadlines bound the turn instead of cutting it short.
                val next = if (lost == ConnectionState.Connecting)
                    state.first { it != ConnectionState.Connecting } else lost
                val back = next == ConnectionState.Connected || withTimeoutOrNull(reconnectGrace) {
                    state.first { it == ConnectionState.Connected }
                } != null
                val endFor = if (started.isCompleted) started.await() else null
                if (endFor != null && recoverObserved(endFor)) return@launch
                if (!back) throw SquadDispatchException(
                    if (endFor == null) SquadDispatchStep.EventStart else SquadDispatchStep.TurnEnd,
                    "本地内核连接断开，未能确认本轮结果；保留已收到的内容，不会自动补发")
            }
        }
    }

    var turn: String? = null
    var probe: Job? = null
    var tokens: Int? = null
    val cardCalls=linkedMapOf<String,String>();val completedCards=mutableListOf<String>();val cardText=mutableMapOf<String,String>();val cardFallback=mutableListOf<String>()
    val parts = linkedMapOf<String, StringBuilder>()
    var dirty = false
    var projectedAt: Long? = null
    val frameNanos = 33_333_333L
    fun publicReply(finished:Boolean) = splitReplyFiles(publicSquadText((parts.values.map{it.toString()}+if(finished)cardFallback else emptyList()).joinToString("\n")),finished)
    fun flush() {
        if (!dirty) return
        preview(publicReply(false).text)
        projectedAt = System.nanoTime()
        dirty = false
    }
    try {
        var finished: HarnessEvent.TurnFinished? = null
        while (finished == null) {
            val elapsed = projectedAt?.let { System.nanoTime() - it } ?: frameNanos
            if (dirty && elapsed >= frameNanos) flush()
            val incoming = select<Any?> {
                inbox.onReceive { it }
                recovery.onReceive { it }
                if (dirty) {
                    val waitMillis = ((frameNanos - elapsed) / 1_000_000).coerceAtLeast(1)
                    onTimeout(waitMillis) { null }
                }
            }
            if (incoming is SquadTurnReceipt) {
                watchdog.cancel()
                link?.cancel()
                onTerminal()
                if (incoming.cancelled) throw TurnAborted()
                if (!incoming.failure.isNullOrBlank()) {
                    if (parts.isEmpty() && incoming.text.isNotBlank()) {
                        parts["recorded"] = StringBuilder(incoming.text)
                        dirty = true
                    }
                    throw SquadDispatchException(SquadDispatchStep.TurnEnd, incoming.failure)
                }
                return@coroutineScope Answer(splitReplyFiles(publicSquadText(incoming.text), true), tokens)
            }
            val e = incoming as? HarnessEvent
            if (e == null) { flush(); continue }
            when (e) {
                is HarnessEvent.TurnStarted -> if (!e.replayed && turn == null) {
                    turn = e.turnId
                    started.complete(e.turnId)
                    onStarted()
                }
                is HarnessEvent.AssistantDelta -> if (turn != null) {
                    if (e.delta.isNotEmpty()) activity.trySend(Unit)
                    val size = parts.values.sumOf { it.length }
                    if (size < 28000 && (e.id in parts || parts.size < 12)) {
                        parts.getOrPut(e.id) { StringBuilder() }.append(e.delta.take(28000 - size))
                        dirty = true
                        if (projectedAt == null) flush()
                    }
                }
                is HarnessEvent.ThinkingDelta -> if (turn != null && e.delta.isNotEmpty()) { activity.trySend(Unit); Unit } else Unit
                is HarnessEvent.AssistantDone -> {
                    val observed = turn
                    if (observed != null && probe == null) probe = launch {
                        // Stream end alone is not turn end (there may be several assistant
                        // messages). Make one read-only journal check if a terminal is late.
                        delay(8_000)
                        recoverObserved(observed)
                    }
                }
                is HarnessEvent.ItemDiscarded -> if (turn != null && parts.remove(e.id) != null) {
                    dirty = true
                    flush()
                }
                is HarnessEvent.ToolCallStarted -> if(turn!=null && e.recordedAt==null && e.name=="render_interactive_ui" && e.callId!=null && cardCalls.size<8){cardCalls[e.id]=e.callId;Unit}else Unit
                is HarnessEvent.ToolCallOutput -> if(e.id in cardCalls){cardText[e.id]=(cardText[e.id].orEmpty()+e.delta.take(2000)).take(2000);Unit}else Unit
                is HarnessEvent.ToolCallFinished -> cardCalls.remove(e.id)?.let{call->
                    val fallback=cardText.remove(e.id)
                    if(turn!=null && e.status==app.hoshino.harness.core.ToolStatus.Success){
                        if(completedCards.size<8 && transport.hasRenderedCard(session,call))completedCards.add(call)
                        else if(!fallback.isNullOrBlank() && cardFallback.size<3)cardFallback.add(fallback.take(1000))
                    };Unit
                }?:Unit
                is HarnessEvent.UsageReported -> if (turn != null && e.turnId == turn) tokens = e.usage.total else Unit
                // An initial replay cannot arm a listener. A reconnect may deliver the
                // exact same already-observed live turn's terminal event in a snapshot.
                is HarnessEvent.TurnFinished -> if (turn != null && e.turnId == turn) finished = e
                else -> Unit
            }
        }
        watchdog.cancel()
        link?.cancel()
        onTerminal()
        if (finished.cancelled) throw TurnAborted()
        val failure = finished.failure?.trim()?.take(180)
        if (!failure.isNullOrEmpty()) throw SquadDispatchException(SquadDispatchStep.TurnEnd, failure)
        if (linkHadGap.get()) {
            // A matching live end alone cannot reconstruct chunks missed during a
            // disconnect. Replace (never append) the preview with the exact durable turn.
            val receipt = readObserved(finished.turnId) ?: throw SquadDispatchException(
                SquadDispatchStep.TurnEnd, "已重连并收到结束事件，但本轮完整正文尚无法核对；保留已收到的片段，不会重发",
                invalidatesSession = true)
            if (receipt.cancelled) throw TurnAborted()
            if (!receipt.failure.isNullOrBlank()) throw SquadDispatchException(SquadDispatchStep.TurnEnd, receipt.failure)
            return@coroutineScope Answer(splitReplyFiles(publicSquadText(receipt.text),true), tokens)
        }
        Answer(publicReply(true), tokens,completedCards.toList())
    } finally {
        // Flush the exact last accumulated public fragment even when Pause or a timeout
        // occurs between display frames. Private protocol/file bytes never become preview.
        flush()
        watchdog.cancel()
        link?.cancel()
        feed.cancel()
        probe?.cancel()
        inbox.cancel()
        activity.cancel()
        recovery.cancel()
    }
}
