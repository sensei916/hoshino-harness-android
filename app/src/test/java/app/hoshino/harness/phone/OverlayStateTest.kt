package app.hoshino.harness.phone

import app.hoshino.harness.phone.OverlayState.Event
import app.hoshino.harness.phone.OverlayState.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** m2.27 悬浮层状态机：合法路径、反向、挂起选附件、非法转移被拒绝。 */
class OverlayStateTest {
    @Test fun fullCycle() {
        val s = OverlayState()
        assertEquals(Phase.Hidden, s.phase)
        assertTrue(s.on(Event.Show)); assertTrue(s.ballVisible)
        assertTrue(s.on(Event.Expand)); assertEquals(Phase.Expanding, s.phase); assertTrue(s.cardAttached); assertFalse(s.ballVisible)
        assertTrue(s.on(Event.Settled)); assertTrue(s.cardInteractive)
        assertTrue(s.on(Event.Collapse)); assertEquals(Phase.Collapsing, s.phase); assertFalse(s.cardInteractive)
        assertTrue(s.on(Event.Swallowed)); assertEquals(Phase.Ball, s.phase); assertFalse(s.cardAttached)
    }

    @Test fun reverseMidway() {
        val s = OverlayState(); s.on(Event.Show); s.on(Event.Expand)
        assertTrue(s.on(Event.Collapse)); assertEquals(Phase.Collapsing, s.phase)
        assertTrue(s.on(Event.Expand)); assertEquals(Phase.Expanding, s.phase)
    }

    @Test fun pickingKeepsCard() {
        val s = OverlayState(); s.on(Event.Show); s.on(Event.Expand); s.on(Event.Settled)
        assertTrue(s.on(Event.PickStart)); assertEquals(Phase.Picking, s.phase)
        assertTrue(s.cardAttached); assertFalse(s.cardInteractive); assertFalse(s.ballVisible)
        // 挂起中不能被「点球展开」打断
        assertFalse(s.on(Event.Expand)); assertEquals(Phase.Picking, s.phase)
        assertTrue(s.on(Event.PickEnd)); assertEquals(Phase.Card, s.phase)
    }

    @Test fun illegalRejected() {
        val s = OverlayState()
        assertFalse(s.on(Event.Settled))
        assertFalse(s.on(Event.Swallowed))
        assertFalse(s.on(Event.PickStart))
        assertEquals(3, s.rejected)
        assertEquals(Phase.Hidden, s.phase)
    }

    @Test fun hideFromAnywhere() {
        for (p in Phase.values()) assertEquals(Phase.Hidden, OverlayState.next(p, Event.Hide))
    }
}

/** m2.27 帧耗时统计。 */
class FrameStatsTest {
    @Test fun countsJank() {
        val f = FrameStats(16_666_667L)
        var t = 0L
        repeat(10) { f.frame(t); t += 16_666_667L }
        f.frame(t + 30_000_000L) // 一帧 ≈ 46ms
        assertEquals(11, f.frames)
        assertEquals(1, f.janks)
        assertTrue(f.summary("morph").startsWith("morph: frames=11"))
        f.reset(); assertEquals(0, f.frames)
    }
}
