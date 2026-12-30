package app.hoshino.harness.phone

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*

class PhoneDispatchesTest {
    private val manual = ManualTakeover()
    private val calls = PhoneDispatches()

    @Test fun stopWakesManualGateBeforeHandBack() = runBlocking {
        manual.begin("s", null)
        val ticket = calls.begin("s", "collect", manual)
        val wait = async(start = CoroutineStart.UNDISPATCHED) { manual.awaitAiAllowed(60000, ticket.cancelled) }
        calls.stop("s", "stop")
        assertFalse(withTimeout(2000) { wait.await() }.allowed)
        manual.end(null)
        assertNotNull(ticket.stopped(manual))
    }

    @Test fun stopBetweenUnlockSlicesIsStickyForTheRetriedOperationOnly() {
        val ticket = calls.begin("s", "a", manual)
        calls.pause(ticket)
        assertTrue(calls.stop("s", "stop"))
        assertNotNull(calls.begin("s", "a", manual).stopped(manual))
        assertNull(calls.begin("s", "b", manual).stopped(manual))
    }

    @Test fun laterCallCannotClearStopAndLateAbortCannotStopNewCall() {
        val old = calls.begin("s", "old", manual)
        calls.stop("s", "用户停止")
        val fresh = calls.begin("s", "new", manual)
        assertNotNull(old.stopped(manual))
        calls.finish(old)
        assertFalse(calls.stop("s", "late", "old"))
        assertNull(fresh.stopped(manual))
        assertFalse(calls.stop("s", "early", "future"))
        assertNotNull(calls.begin("s", "future", manual).stopped(manual))
        assertNull(calls.begin("other", "future", manual).stopped(manual))
    }

    @Test fun takeoverDuringUnlockOrQueueInvalidatesEveryOldScrollEvenAfterReturn() {
        val first = calls.begin("s", "steps", manual)
        val queued = calls.begin("s", "find", manual)
        manual.begin("s", null)
        manual.end(null)
        assertSame(first, calls.begin("s", "steps", manual))
        assertEquals("user_takeover", first.stopped(manual))
        assertEquals("user_takeover", queued.stopped(manual))
        assertNull(calls.begin("s", "new", manual).stopped(manual))
    }
}
