package app.hoshino.harness.squad

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlin.time.TimeSource

/** A relay for one explicit send. Only completed, public answers are handed to speakers.
 * Two bounded lanes, one chance per planned step, no coordinator model and no durable queue.
 * Missed/late turns are never retried. Pausing the owner's scope also cancels both lanes. */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun <T : Any> RunPlan.discuss(
    graceMs: Long,
    skip: suspend (Round) -> Unit,
    speak: suspend (Round, Map<String, T>, Set<String>) -> T?,
): Set<String> = coroutineScope {
    val all = rounds
    require(all.isNotEmpty() && all.size <= SquadPlan.MaxRounds && all.all { it.phase == RoundRole.Statement })
    val first = all.distinctBy { it.seat.id }
    val opener = first.first()
    val original = first.associateBy { it.seat.id }
    val pending = all.toMutableList()
    val complete = linkedMapOf<String, T>()
    val failed = linkedSetOf<String>()
    val running = mutableSetOf<String>()
    val results = Channel<Pair<Round, T?>>(all.size)
    val clock = TimeSource.Monotonic.markNow()
    var lastFirstAdmission = 0L
    fun ms() = clock.elapsedNow().inWholeMilliseconds
    fun settled(round: Round) = round.id in complete || round.id in failed
    fun record(done: Pair<Round, T?>) {
        val (r, answer) = done
        running.remove(r.id)
        if (answer == null) failed += r.id else complete[r.id] = answer
    }
    try {
        while (pending.isNotEmpty() || running.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            // If two members completed together, give the next speaker both receipts
            // rather than arbitrarily stopping after whichever woke this coroutine first.
            while (true) record(results.tryReceive().getOrNull() ?: break)
            val blocked = pending.filter { original.getValue(it.seat.id).id in failed }
            for (r in blocked) {
                skip(r)
                pending.remove(r)
                failed += r.id
            }
            var waitMs: Long? = null
            while (running.size < 2 && pending.isNotEmpty()) {
                waitMs = null
                val now = ms()
                fun waitUntil(limit: Long): Boolean {
                    if (now >= limit) return false
                    waitMs = minOf(waitMs ?: Long.MAX_VALUE, limit-now)
                    return true
                }
                val next = pending.firstOrNull { r ->
                    val ownFirst = original.getValue(r.seat.id)
                    when {
                        r == opener -> true
                        !settled(opener) && waitUntil(graceMs) -> false
                        r == ownFirst -> true
                        ownFirst.id !in complete -> false
                        // Let the second pass respond to someone else, but a single stuck
                        // peer cannot hold a healthy voice behind a five-minute idle timeout.
                        first.none { it.seat.id != r.seat.id && settled(it) } &&
                            waitUntil(lastFirstAdmission + graceMs) -> false
                        else -> true
                    }
                } ?: break
                pending.remove(next)
                if (next == original[next.seat.id]) lastFirstAdmission = now
                running += next.id
                val confirmedAtAdmission = complete.toMap()
                val missingAtAdmission = failed.toSet()
                launch {
                    results.send(next to speak(next, confirmedAtAdmission, missingAtAdmission))
                }
            }
            if (running.isEmpty()) {
                check(pending.isEmpty()) { "群聊调度存在无法满足的依赖" }
                break
            }
            val delay = waitMs?.takeIf { running.size < 2 }
            // If the timer races a completion, do not cancel a receive after delivery.
            val done = if (delay == null) results.receive() else select<Pair<Round, T?>?> {
                results.onReceive { it }
                onTimeout(delay) { null }
            }
            done?.let(::record)
        }
        complete.keys.toSet()
    } finally { results.cancel() }
}
