package app.hoshino.harness.ui.components

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.*
import org.junit.Test

class GlassDialogExitTest {
    @Test fun cssCurveAndCenteredPaneUseSourceStops() {
        val exit = GlassDialogExit()
        val token = Any()
        val box = Rect(40f, 80f, 360f, 280f)
        exit.open(token)
        exit.close(token, box, 1f, 1f)
        assertEquals(box, exit.frame()!!.bounds)
        val reference = listOf(.77538166f, .96598256f, .99736225f)
        for (p in reference) {
            exit.advance(token, 37.5f)
            val f = exit.frame()!!
            assertEquals(1f - p, f.alpha, 1e-6f)
            assertEquals(1f - .03f * p, f.scale, 1e-6f)
            assertEquals(box.center, f.bounds.center)
        }
        exit.advance(token, 37.5f)
        assertNull(exit.frame())
    }

    @Test fun detectsNativeDecorLocalCoordinatesWithoutRecenteringValidInsets() {
        val viewport = Rect(0f, 32f, 1076f, 2372f)
        val dialogLocal = Rect(8f, 0f, 1068f, 600f)
        val centered = GlassDialogExit.resolvePosition(dialogLocal, viewport, 126f)
        assertEquals(viewport.center, centered.center)
        assertEquals(dialogLocal.size, centered.size)
        val measuredWithInsets = Rect(8f, 330f, 1068f, 930f)
        assertEquals(measuredWithInsets, GlassDialogExit.resolvePosition(measuredWithInsets, viewport, 126f))
        val fullPane = Rect(8f, 32f, 1068f, 2340f)
        assertEquals(fullPane, GlassDialogExit.resolvePosition(fullPane, viewport, 126f))
    }

    @Test fun releasesItsOldShellOnReopenAndRejectsOldDismissal() {
        val exit = GlassDialogExit()
        val a = Any()
        val b = Any()
        val box = Rect(40f, 80f, 360f, 280f)
        exit.open(a)
        exit.close(a, box, .94f, .5f)
        assertEquals(.94f, exit.frame()!!.scale, 0f)
        assertEquals(.5f, exit.frame()!!.alpha, 0f)
        exit.open(b)
        assertNull(exit.frame())
        exit.close(a, box, 1f, 1f)
        assertNull(exit.frame())
        exit.close(b, box, 1f, 1f)
        exit.advance(a, 150f)
        assertNotNull(exit.frame())
        exit.advance(b, 150f)
        assertNull(exit.frame())
    }
}
