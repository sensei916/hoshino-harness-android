package app.hoshino.harness.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** m2.26 悬浮卡自由缩放：四角拖动、捏合、上下限、不出屏、按模式持久化的键与编码。 */
class CapsuleSizeTest {
    private val d = 3f
    private val sw = 1080; private val sh = 2400
    private val edge = 24f

    @Test fun limitsAndDefaults() {
        val l = CapsuleSize.limits(sw, sh, d, CapsuleSize.Mode.Chat)
        assertEquals((264 * d).toInt(), l.minW)
        assertEquals(sw - 48, l.maxW)
        assertEquals(sh - 48, l.maxH)
        val (cw, ch) = CapsuleSize.default(sw, sh, d, CapsuleSize.Mode.Chat, false)
        assertEquals(sw - 72, cw); assertEquals(1440, ch)
        val (vw, vh) = CapsuleSize.default(sw, sh, d, CapsuleSize.Mode.Screen, false)
        assertEquals(864, vw); assertEquals(1728, vh)
        // 小屏：最小值不超过最大值。
        val tiny = CapsuleSize.limits(600, 700, d, CapsuleSize.Mode.Screen)
        assertTrue(tiny.minW <= tiny.maxW && tiny.minH <= tiny.maxH)
    }

    @Test fun everyCornerKeepsOppositeCornerFixed() {
        val l = CapsuleSize.limits(sw, sh, d, CapsuleSize.Mode.Chat)
        val start = Box.of(100f, 400f, 900f, 1200f)
        val br = CapsuleSize.resizeByCorner(start, CapsuleSize.Corner.BottomRight, -100f, 200f, l, sw, sh, edge)
        assertEquals(start.l, br.l, 0f); assertEquals(start.t, br.t, 0f); assertEquals(800f, br.w, 0f); assertEquals(1400f, br.h, 0f)
        val tl = CapsuleSize.resizeByCorner(start, CapsuleSize.Corner.TopLeft, 50f, -100f, l, sw, sh, edge)
        assertEquals(start.r, tl.r, 0.01f); assertEquals(start.b, tl.b, 0.01f); assertEquals(850f, tl.w, 0.01f); assertEquals(1300f, tl.h, 0.01f)
        val tr = CapsuleSize.resizeByCorner(start, CapsuleSize.Corner.TopRight, 30f, 40f, l, sw, sh, edge)
        assertEquals(start.l, tr.l, 0.01f); assertEquals(start.b, tr.b, 0.01f)
        val bl = CapsuleSize.resizeByCorner(start, CapsuleSize.Corner.BottomLeft, -30f, -40f, l, sw, sh, edge)
        assertEquals(start.r, bl.r, 0.01f); assertEquals(start.t, bl.t, 0.01f)
    }

    @Test fun resizeClampsToLimitsAndScreen() {
        val l = CapsuleSize.limits(sw, sh, d, CapsuleSize.Mode.Screen)
        val start = Box.of(100f, 400f, 900f, 1200f)
        val small = CapsuleSize.resizeByCorner(start, CapsuleSize.Corner.BottomRight, -5000f, -5000f, l, sw, sh, edge)
        assertEquals(l.minW.toFloat(), small.w, 0f); assertEquals(l.minH.toFloat(), small.h, 0f)
        val big = CapsuleSize.resizeByCorner(start, CapsuleSize.Corner.BottomRight, 5000f, 5000f, l, sw, sh, edge)
        assertTrue(big.r <= sw - edge + 0.01f && big.b <= sh - edge + 0.01f)
        val bigTl = CapsuleSize.resizeByCorner(start, CapsuleSize.Corner.TopLeft, -5000f, -5000f, l, sw, sh, edge)
        assertTrue(bigTl.l >= edge - 0.01f && bigTl.t >= edge - 0.01f)
    }

    @Test fun pinchScalesAboutCenterAndStaysOnScreen() {
        val l = CapsuleSize.limits(sw, sh, d, CapsuleSize.Mode.Chat)
        val start = Box.of(200f, 600f, 800f, 1000f)
        val p = CapsuleSize.pinch(start, 1.1f, l, sw, sh, edge)
        assertEquals(start.cx, p.cx, 0.5f); assertEquals(start.cy, p.cy, 0.5f)
        assertEquals(880f, p.w, 0.5f); assertEquals(1100f, p.h, 0.5f)
        // 放大到碰屏幕边：整体挪回屏幕内（中心跟着让一点），不出屏。
        val edgeHit = CapsuleSize.pinch(start, 1.2f, l, sw, sh, edge)
        assertEquals(sw - edge, edgeHit.r, 0.5f)
        val huge = CapsuleSize.pinch(start, 9f, l, sw, sh, edge)
        assertTrue(huge.l >= edge - 0.01f && huge.r <= sw - edge + 0.01f && huge.t >= edge - 0.01f && huge.b <= sh - edge + 0.01f)
        val tiny = CapsuleSize.pinch(start, 0.1f, l, sw, sh, edge)
        assertEquals(l.minW.toFloat(), tiny.w, 0f); assertEquals(l.minH.toFloat(), tiny.h, 0f)
    }

    @Test fun cornerHitZones() {
        val card = Box(100f, 100f, 900f, 1100f)
        assertEquals(CapsuleSize.Corner.TopLeft, CapsuleSize.cornerAt(card, 95f, 110f, 66f, 42f))
        assertEquals(CapsuleSize.Corner.TopRight, CapsuleSize.cornerAt(card, 890f, 60f, 66f, 42f))
        assertEquals(CapsuleSize.Corner.BottomLeft, CapsuleSize.cornerAt(card, 150f, 1120f, 66f, 42f))
        assertEquals(CapsuleSize.Corner.BottomRight, CapsuleSize.cornerAt(card, 899f, 1099f, 66f, 42f))
        assertNull(CapsuleSize.cornerAt(card, 500f, 600f, 66f, 42f))
        // 卡片右上 ✕ 按钮的中心（离角约 26dp）不在把手区里。
        assertNull(CapsuleSize.cornerAt(card, 900f - 26 * d, 100f + 26 * d, 22 * d, 14 * d))
        assertNull(CapsuleSize.cornerAt(card, 500f, 40f, 66f, 42f))
    }

    @Test fun positionClampedOnScreen() {
        val (x, y) = CapsuleSize.clampPosition(-200f, 3000f, 800f, 900f, sw, sh, edge)
        assertEquals(edge, x, 0f); assertEquals(sh - edge - 900f, y, 0f)
    }

    @Test fun persistenceKeysPerModeAndOrientation() {
        assertEquals("size_chat", CapsuleSize.prefKey(CapsuleSize.Mode.Chat, true))
        assertEquals("size_screen_portrait", CapsuleSize.prefKey(CapsuleSize.Mode.Screen, false))
        assertEquals("size_screen_landscape", CapsuleSize.prefKey(CapsuleSize.Mode.Screen, true))
        assertEquals("size_takeover_portrait", CapsuleSize.prefKey(CapsuleSize.Mode.Takeover, false))
        assertEquals(864 to 1728, CapsuleSize.decode(CapsuleSize.encode(864, 1728)))
        assertNull(CapsuleSize.decode("x")); assertNull(CapsuleSize.decode(null)); assertNull(CapsuleSize.decode("0x5")); assertNull(CapsuleSize.decode("12xab"))
    }

    @Test fun aspectFitForPicture() {
        assertEquals(450 to 1000, AspectBox.fit(800, 1000, 540, 1200))
        assertEquals(800 to 360, AspectBox.fit(800, 1000, 2400, 1080))
        assertEquals(0 to 0, AspectBox.fit(0, 1000, 540, 1200))
    }
}
