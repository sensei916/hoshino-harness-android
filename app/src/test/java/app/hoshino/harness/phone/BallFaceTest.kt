package app.hoshino.harness.phone

import app.hoshino.harness.phone.PhoneTaskState.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BallFaceTest {
    @Test fun doneWinsOverEverything() = assertEquals("✓", BallFace.label(done = true, needsYou = true, status = Status.Working, steps = 5))
    @Test fun needsYouShowsBang() = assertEquals("!", BallFace.label(false, true, Status.Approval, 3))
    @Test fun waitingUnlockShowsLock() = assertEquals("🔒", BallFace.label(false, false, Status.WaitingUnlock, 3))
    @Test fun workingShowsSteps() = assertEquals("7", BallFace.label(false, false, Status.Working, 7))
    @Test fun workingCapsAt99() = assertEquals("99+", BallFace.label(false, false, Status.Working, 120))
    @Test fun workingBeforeFirstStepShowsH() = assertEquals("H", BallFace.label(false, false, Status.Working, 0))
    @Test fun idleShowsH() = assertEquals("H", BallFace.label(false, false, Status.Idle, 9))

    @Test fun textShrinksWithLength() {
        assertEquals(16f, BallFace.textSp("H"), 0f)
        assertEquals(14f, BallFace.textSp("12"), 0f)
        assertEquals(11f, BallFace.textSp("99+"), 0f)
    }

    @Test fun stepsNeverNegative() {
        assertEquals(3, BallFace.stepsOfTask(10, 7))
        assertEquals(0, BallFace.stepsOfTask(2, 7))
    }

    @Test fun dockPositions() {
        assertEquals(0, BallFace.dockX(left = true, screenW = 1000, ball = 100, tucked = false))
        assertEquals(-50, BallFace.dockX(left = true, screenW = 1000, ball = 100, tucked = true))
        assertEquals(900, BallFace.dockX(left = false, screenW = 1000, ball = 100, tucked = false))
        assertEquals(950, BallFace.dockX(left = false, screenW = 1000, ball = 100, tucked = true))
    }

    @Test fun tuckRules() {
        assertTrue(BallFace.shouldTuck(enabled = true, needsYou = false, panelOpen = false, touching = false, done = false))
        assertFalse(BallFace.shouldTuck(false, false, false, false, false))
        assertFalse(BallFace.shouldTuck(true, true, false, false, false))
        assertFalse(BallFace.shouldTuck(true, false, true, false, false))
        assertFalse(BallFace.shouldTuck(true, false, false, true, false))
        assertFalse(BallFace.shouldTuck(true, false, false, false, true))
    }
}
