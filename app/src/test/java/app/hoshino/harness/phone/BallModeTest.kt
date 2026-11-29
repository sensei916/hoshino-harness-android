package app.hoshino.harness.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BallModeTest {
    private fun input(
        mode: BallMode = BallMode.Smart, phoneActive: Boolean = false, needsYou: Boolean = false, turnRunning: Boolean = false,
        lastPhoneAt: Long? = null, finishedAt: Long? = null, snoozed: Boolean = false, panelOpen: Boolean = false, now: Long = 100_000L,
    ) = BallPolicy.Input(mode, phoneActive, needsYou, turnRunning, lastPhoneAt, finishedAt, snoozed, panelOpen, now)

    @Test fun smartHiddenWithNoTask() = assertFalse(BallPolicy.decide(input()).want)

    @Test fun smartShownWhileDrivingPhone() = assertTrue(BallPolicy.decide(input(phoneActive = true)).want)

    @Test fun smartStaysBetweenStepsThenTucksAway() {
        val d = BallPolicy.decide(input(turnRunning = true, lastPhoneAt = 90_000L))
        assertTrue(d.want); assertEquals(90_000L + BallPolicy.IDLE_GRACE_MS, d.recheckAt)
        assertFalse(BallPolicy.decide(input(turnRunning = true, lastPhoneAt = 100_000L - BallPolicy.IDLE_GRACE_MS)).want)
    }

    @Test fun plainChatNeverShowsBall() = assertFalse(BallPolicy.decide(input(turnRunning = true, lastPhoneAt = null)).want)

    @Test fun doneFlashThenHide() {
        val d = BallPolicy.decide(input(finishedAt = 99_500L))
        assertTrue(d.want); assertTrue(d.done)
        assertFalse(BallPolicy.decide(input(finishedAt = 100_000L - BallPolicy.DONE_FLASH_MS)).want)
    }

    @Test fun snoozeHidesButNeedsYouWins() {
        assertFalse(BallPolicy.decide(input(phoneActive = true, snoozed = true)).want)
        assertTrue(BallPolicy.decide(input(phoneActive = true, snoozed = true, needsYou = true)).want)
    }

    @Test fun offNeverShows() {
        assertFalse(BallPolicy.decide(input(mode = BallMode.Off, phoneActive = true, needsYou = true, panelOpen = true)).want)
    }

    @Test fun alwaysShows() {
        val d = BallPolicy.decide(input(mode = BallMode.Always))
        assertTrue(d.want); assertNull(d.recheckAt)
    }

    @Test fun openPanelNotPulledAway() = assertTrue(BallPolicy.decide(input(panelOpen = true, snoozed = true)).want)

    @Test fun cycleOrder() {
        assertEquals(BallMode.Always, BallMode.Smart.next())
        assertEquals(BallMode.Off, BallMode.Always.next())
        assertEquals(BallMode.Smart, BallMode.Off.next())
    }
}
