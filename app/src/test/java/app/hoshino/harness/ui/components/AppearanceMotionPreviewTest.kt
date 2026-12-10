package app.hoshino.harness.ui.components

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceMotionPreviewTest {
    @Test fun returnsToTheMeasuredCenterAndCanRetargetInFlight() {
        val anchor = Rect(132f, 0f, 246f, 104f)
        val end = Rect(0f, 0f, 378f, 104f)
        val sim = UpstreamLiquidSpring(0.0)
        assertEquals(anchor, anchoredPreviewBounds(anchor, 378f, 104f, sim.x.toFloat()))
        repeat(8) { sim.step(1.0, 18.0, .91, 1.0 / 120) }
        val turn = sim.x
        assertTrue(turn in .1..0.9)
        val before = anchoredPreviewBounds(anchor, 378f, 104f, turn.toFloat())
        sim.step(0.0, 18.0, .91, 0.0)
        val same = anchoredPreviewBounds(anchor, 378f, 104f, sim.x.toFloat())
        assertEquals(before.left, same.left, .001f)
        assertEquals(before.right, same.right, .001f)
        repeat(120) { sim.step(0.0, 18.0, .91, 1.0 / 120) }
        assertEquals(anchor, anchoredPreviewBounds(anchor, 378f, 104f, sim.x.toFloat()))
        repeat(120) { sim.step(1.0, 18.0, .91, 1.0 / 120) }
        assertEquals(end, anchoredPreviewBounds(anchor, 378f, 104f, sim.x.toFloat()))
    }

    @Test fun saneCornersAtEitherEdge() {
        for (x in listOf(0f, 132f, 264f)) {
            val start = Rect(x, 0f, x + 114f, 104f)
            val mid = anchoredPreviewBounds(start, 378f, 104f, .5f)
            assertTrue(mid.left <= start.left && mid.right >= start.right)
            assertEquals(start, anchoredPreviewBounds(start,378f,104f,-.05f))
            assertEquals(Rect(0f,0f,378f,104f), anchoredPreviewBounds(start,378f,104f,1.02f))
        }
    }
}
