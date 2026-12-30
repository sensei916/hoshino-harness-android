package app.hoshino.harness.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MovingTargetGuardTest {
    private val target = UiElement(role = "btn", name = "移动", bounds = listOf(8, 9, 12, 20))
    private val step = PhoneStep(StepKind.tap, target = target.name)
    private val screen = ScreenSnapshot("1", "demo", 500, 900, listOf(target))

    @Test fun requiresMovementEvenAcrossBatches() {
        val guard = MovingTargetGuard("demo", "a", null)
        assertTrue(guard.accepts(step, target, screen))
        assertFalse(guard.accepts(step, target, screen.copy(snapshotId = "2")))
        val next = MovingTargetGuard("demo", "a", guard.last)
        assertFalse(next.accepts(step, target, screen))
        val moved = target.copy(bounds = listOf(14, 50, 16, 80))
        assertTrue(next.accepts(step, moved, screen.copy(elements = listOf(moved))))
        assertFalse(MovingTargetGuard("demo", "b", next.last).accepts(step, target, screen))
    }

    @Test fun stopsOnPopupAmbiguityOrAppChange() {
        val guard = MovingTargetGuard("demo", "a", null)
        assertFalse(guard.accepts(step, target, screen.copy(overlayPackages = listOf("dialog"))))
        assertFalse(guard.accepts(step, target, screen.copy(elements = listOf(target, target))))
        assertFalse(guard.accepts(step, target, screen.copy(packageName = "other")))
    }

    @Test fun changedTargetCannotReuseOldCoordinatesOrAdvanceCheckpoint() {
        val guard = MovingTargetGuard("demo", "a", null)
        val moved = target.copy(bounds = listOf(20, 30, 40, 50))
        val current = screen.copy(elements = listOf(moved))
        assertFalse(guard.accepts(step, target, current))
        assertTrue(guard.last == null)
        assertTrue(guard.accepts(step, moved, current))
        assertTrue(guard.accepts(step.copy(retry = TapRoute.Gesture), moved, current))
        assertFalse(guard.accepts(step.copy(retry = TapRoute.Gesture), moved, screen))
    }

    @Test fun sameCenterAcrossBatchesIsNotMovementAndPolicyStaysWithRunner() {
        val submit = target.copy(name = "提交", bounds = listOf(8, 10, 12, 20))
        val tap = step.copy(target = submit.name)
        val first = screen.copy(elements = listOf(submit))
        val guard = MovingTargetGuard("demo", "a", null)
        assertTrue(guard.accepts(tap, submit, first))
        val zoom = submit.copy(bounds = listOf(7, 9, 13, 21))
        assertFalse(MovingTargetGuard("demo", "a", guard.last).accepts(tap, zoom, first.copy(elements = listOf(zoom))))
    }
}
