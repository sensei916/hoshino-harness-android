// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package app.hoshino.harness.phone

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import app.hoshino.harness.phone.PhoneSurface.EventClock
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.TREE_RECHECK_MS
import app.hoshino.harness.phone.AndroidPhoneScreen.Companion.EVENT_RECHECK_MS

/**
 * A-1 (WP-1): tree hash and frame signature are taken and the event subscription is live before [block] acts; the
 * wait then follows [ChangeWait] against that baseline. Mika's verified()/withEventClock, with the tree hash only
 * recomputed when events arrived (or every [TREE_RECHECK_MS]) so polling stays cheap.
 */
internal suspend fun <T> PhoneSurface.watch(block: suspend (ChangeProbe) -> T): T = coroutineScope {
    service() // fails fast when accessibility is off; the event channel itself is process-wide (survives reconnects)
    val beforeTree = treeHash()
    val beforeFrame = frameSignature()
    val clock = EventClock(now())
    // UNDISPATCHED: the collector is registered on the shared flow before this line returns, i.e. before the action.
    val job = launch(start = CoroutineStart.UNDISPATCHED) {
        PhoneAccessibilityService.changesOn(displayId).collect { clock.mark(now(), it) }
    }
    var hashAt = Long.MIN_VALUE
    var hashEvents = -1L
    var hash = beforeTree
    fun currentTree(): Long {
        val t = now()
        val n = clock.count.value
        if (n != hashEvents || t - hashAt >= TREE_RECHECK_MS) { hash = treeHash(); hashEvents = n; hashAt = t }
        return hash
    }
    val probe = object : ChangeProbe {
        private var x = 0
        private var y = 0
        private var patch: IntArray? = null
        override fun trackTap(x: Int, y: Int) {
            this.x = x
            this.y = y
            patch = display?.tapPatch(x, y)
        }
        override fun visualChange() = FrameMath.differs(beforeFrame, frameSignature()) ||
            patch != null && FrameMath.patchDiffers(patch, display?.tapPatch(x, y))
        override fun clickAcknowledged() = clock.clicked
        override suspend fun awaitStableChange() = awaitStableChange(ChangeWait.CAP_MS)
        override suspend fun awaitStableChange(capMs: Long) = AdaptiveChangeWait.awaitStableChange(
            now = ::now,
            sleep = { delay(it) },
            frame = ::frameSignature,
            quietForMs = { now() - clock.last.get() },
            treeChanged = { currentTree() != beforeTree },
            beforeFrame = beforeFrame,
            eventsSinceAction = { clock.count.value },
            capMs = capMs,
            noEventCapMs = StepRunner.noEventCap(last),
            loading = { AdaptiveChangeWait.busy(last) && currentTree() == beforeTree },
        )
        override fun events(): Long = clock.count.value
        override suspend fun awaitEventAfter(seen: Long, timeoutMs: Long): Boolean =
            withTimeoutOrNull(minOf(timeoutMs, EVENT_RECHECK_MS).coerceAtLeast(1)) { clock.count.first { it > seen }; true } ?: false
    }
    try { block(probe) } finally { job.cancel() }
}

internal suspend fun PhoneSurface.waitQuiet(quietMs: Long, timeoutMs: Long): Boolean {
    val deadline = now() + timeoutMs
    var hash = AccessibilityReader.hash(service().windowsOn(displayId))
    while (now() < deadline) {
        val changed = awaitChange(minOf(quietMs, deadline - now()))
        val h = AccessibilityReader.hash(service().windowsOn(displayId))
        if (!changed && h == hash) return true
        hash = h
    }
    return false
}
