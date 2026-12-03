package app.hoshino.harness.ui.chat

import app.hoshino.harness.core.elapsedSince
import app.hoshino.harness.core.formatLiveElapsed

import app.hoshino.harness.core.ChatItem
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.SessionStore
import app.hoshino.harness.core.ToolKind
import app.hoshino.harness.core.ToolStatus
import app.hoshino.harness.core.UnavailableHarnessClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveElapsedTimerTest {
    @Test fun advancesWithoutEventsAndResynchronizesAfterCollectorReturns() = runTest {
        val clock = { testScheduler.currentTime + 1_000 }
        val store = SessionStore(object : UnavailableHarnessClient() {}, backgroundScope, clock = clock)
        val sid = "live"
        fun runItem() = TurnPresenter().present(store.state(sid).value, true)
            .single().rows.filterIsInstance<ChatRow.ProcessRow>().single()
        store.dispatch(HarnessEvent.TurnStarted(sid, "turn", at = 90_000))
        store.dispatch(HarnessEvent.UserMessage(sid, "user", "你好", emptyList()))
        store.dispatch(HarnessEvent.ToolCallStarted(sid, "tool", "web_fetch", "打开", "{}", ToolKind.Generic))
        val row = runItem()
        val step = row.items.filterIsInstance<ChatItem.Tool>().single()
        val headerStart = requireNotNull(row.elapsedStart)
        val header = mutableListOf<String>()
        val expandedStep = mutableListOf<String>()
        val collapsed = backgroundScope.launch {
            elapsedTicks(clock).take(101).map { formatLiveElapsed(elapsedSince(headerStart, it)) }.toList(header)
        }
        backgroundScope.launch {
            elapsedTicks(clock).take(101).map { formatLiveElapsed(elapsedSince(step.startedAt, it)) }.toList(expandedStep)
        }
        advanceTimeBy(10_100)
        runCurrent()
        assertEquals("0.0s", header.first())
        assertEquals("0.1s", header[1])
        assertEquals("10.0s", header.last())
        assertEquals(header, expandedStep)
        collapsed.cancel()
        advanceTimeBy(2_390)
        assertEquals("12.4s", formatLiveElapsed(elapsedSince(headerStart, elapsedTicks(clock).first())))

        // Wall-clock time moved backwards. Live durations still freeze on the monotonic clock.
        store.dispatch(HarnessEvent.ToolCallFinished(sid, "tool", ToolStatus.Success, at = 80_000))
        store.dispatch(HarnessEvent.TurnFinished(sid, "turn", cancelled = false, at = 80_000))
        advanceTimeBy(3_000)
        val finished = runItem()
        assertFalse(finished.live)
        assertEquals(12_490L, finished.measuredDuration)
        assertEquals(12_490L, finished.items.filterIsInstance<ChatItem.Tool>().single().durationMs)
    }

    @Test fun historyUsesRecordedTimesInsteadOfReplaySpeed() = runTest {
        val store = SessionStore(object : UnavailableHarnessClient() {}, backgroundScope, clock = { 12_000 })
        val sid = "replayed"
        store.dispatch(HarnessEvent.TurnStarted(sid, "turn", at = 50_000, replayed = true))
        store.dispatch(HarnessEvent.UserMessage(sid, "user", "你好", emptyList()))
        store.dispatch(HarnessEvent.ToolCallStarted(sid, "tool", "web_fetch", "打开", "{}", ToolKind.Generic, recordedAt = 51_000))
        store.dispatch(HarnessEvent.ToolCallFinished(sid, "tool", ToolStatus.Success, at = 59_000))
        store.dispatch(HarnessEvent.TurnFinished(sid, "turn", cancelled = false, at = 61_500))
        val row = TurnPresenter().present(store.state(sid).value, true).single().rows
            .filterIsInstance<ChatRow.ProcessRow>().single()
        assertEquals(11_500L, row.measuredDuration)
        assertEquals(8_000L, row.items.filterIsInstance<ChatItem.Tool>().single().durationMs)
    }
}
