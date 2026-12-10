package app.hoshino.harness.ui.components

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassOverlayMotionTest {
    @Test fun opensFromTheNearEdgeAndUsesFasterTravelInTheLeadingAxis() {
        val menu = IntRect(100, 120, 300, 320)
        val below = GlassMenuMotion.Placement(IntRect(100, 72, 148, 120), menu)
        val first = GlassMenuMotion.frame(below, 200f, 200f, 24f, 0.0)
        val mid = GlassMenuMotion.frame(below, 200f, 200f, 24f, 0.5)
        val final = GlassMenuMotion.frame(below, 200f, 200f, 24f, 1.0)
        assertEquals(Rect(0f, 0f, 48f, 48f), first.rect)
        assertTrue(mid.rect.height > mid.rect.width)
        assertEquals(Rect(0f, 0f, 200f, 200f), final.rect)
        assertEquals(24f, final.corner)
        assertTrue(first.corner >= mid.corner / 2f)

        val above = GlassMenuMotion.Placement(IntRect(120, 320, 168, 368), menu)
        val startsAtBottom = GlassMenuMotion.frame(above, 200f, 200f, 24f, 0.0)
        assertEquals(200f, startsAtBottom.rect.bottom)
        assertEquals(152f, startsAtBottom.rect.top)
    }

    @Test fun freezeOrOvershootNeverChangesWindowBounds() {
        val menu = IntRect(0, 0, 200, 200)
        val anchor = IntRect(192, -51, 240, -3)
        val placement = GlassMenuMotion.Placement(anchor, menu)
        val rect = Rect(0f, 0f, 200f, 200f)
        assertEquals(rect, GlassMenuMotion.frame(placement, 200f, 200f, 24f, 1.02).rect)
        assertEquals(rect, GlassMenuMotion.frame(null, 200f, 200f, 24f, 1.0).rect)
        for (i in 0..100) {
            val step = GlassMenuMotion.frame(placement, 200f, 200f, 24f, i / 100.0)
            assertTrue(step.rect.left >= 0f && step.rect.right <= 200f)
            assertTrue(step.rect.top >= 0f && step.rect.bottom <= 200f)
        }
        assertEquals(0f, GlassMenuMotion.contentAlpha(0.4))
        assertEquals(0.5f, GlassMenuMotion.contentAlpha(0.65), 0.00001f)
        assertEquals(1f, GlassMenuMotion.contentAlpha(0.9))
    }

    @Test fun reusesSourceSpringAndActuallySettles() {
        assertEquals(0.82, GlassMenuMotion.spring.zeta, 1e-12)
        assertEquals(2.0 * Math.PI / 0.94, GlassMenuMotion.spring.omega, 1e-12)
        val s = LiquidPhysics.Spring()
        var crossed = false
        var moving = false
        repeat(240) {
            moving = LiquidPhysics.stepSpring(s, 1.0, GlassMenuMotion.spring, 1.0 / 120)
            crossed = crossed || s.x > 1.0
        }
        assertTrue(crossed)
        assertFalse(moving)
        assertEquals(1.0, s.x, 0.0)
        assertEquals(0.0, s.v, 0.0)
    }

    @Test fun putsPopupBelowFirstThenAboveNearTheBottomAndUsesRtlAnchorAlignment() {
        val window = IntSize(415, 750)
        val popup = IntSize(180, 216)
        val offset = IntOffset(8, 9)
        val high = IntRect(240, 100, 302, 145)
        assertEquals(IntOffset(114, 154), glassMenuPosition(high, window, popup, offset, 48, LayoutDirection.Ltr))
        assertEquals(IntOffset(114, 154), glassMenuPosition(high, window, popup, offset, 48, LayoutDirection.Rtl))
        val center = IntRect(100, 100, 310, 145)
        assertEquals(108, glassMenuPosition(center, window, popup, offset, 48, LayoutDirection.Ltr).x)
        assertEquals(122, glassMenuPosition(center, window, popup, offset, 48, LayoutDirection.Rtl).x)
        val low = IntRect(240, 629, 302, 676)
        assertEquals(404, glassMenuPosition(low, window, popup, offset, 48, LayoutDirection.Ltr).y)
    }

    @Test fun clampsOversizedOrOffscreenGeometryToWindow() {
        val position = glassMenuPosition(
            IntRect(-90, 2, -42, 28), IntSize(300, 400), IntSize(380, 390), IntOffset.Zero,
            48, LayoutDirection.Ltr,
        )
        assertEquals(IntOffset(0, 5), position)
    }
}
