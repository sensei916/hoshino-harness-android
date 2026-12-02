package app.hoshino.harness.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** m2.25：悬浮层动效与悬浮球几何——缩放原点永远在卡片内、球永远不碰窗口边。 */
class OverlayMotionTest {
    @Test fun originAlwaysInsideCard() {
        // 球在卡片上方很远 / 下方很远 / 中间：y 都夹在 0..h；x 贴球所在一侧。
        for (ballY in listOf(-500, 0, 300, 5000)) {
            val (x, y) = OverlayMotion.origin(ballOnLeft = false, ballCenterY = ballY, cardTop = 200, cardW = 800, cardH = 1200)
            assertEquals(800f, x)
            assertTrue(y in 0f..1200f)
        }
        assertEquals(0f, OverlayMotion.origin(true, 100, 200, 800, 1200).first)
    }

    @Test fun scaledContentStaysInWindow() {
        // 以卡片内的点为原点缩放（≤1），四角都落在卡片矩形内 → 不会被窗口切出方角。
        val w = 800f; val h = 1200f
        for (v in listOf(0f, 0.3f, 0.7f, 1f)) {
            val s = OverlayMotion.scaleAt(v)
            assertTrue(s in OverlayMotion.FROM_SCALE..1f)
            val (ox, oy) = OverlayMotion.origin(false, 900, 0, w.toInt(), h.toInt())
            for ((cx, cy) in listOf(0f to 0f, w to 0f, 0f to h, w to h)) {
                val x = ox + (cx - ox) * s; val y = oy + (cy - oy) * s
                assertTrue(x in 0f..w && y in 0f..h)
            }
        }
    }

    @Test fun alphaLeadsScale() {
        assertEquals(0f, OverlayMotion.alphaAt(0f))
        assertEquals(1f, OverlayMotion.alphaAt(0.5f))
        assertEquals(1f, OverlayMotion.alphaAt(1f))
        assertEquals(0L, OverlayMotion.duration(OverlayMotion.IN_MS, 0f))
        assertEquals(OverlayMotion.IN_MS, OverlayMotion.duration(OverlayMotion.IN_MS, 1f))
    }

    @Test fun ballGeometry() {
        val d = 132; val room = 18; val m = 12; val w = 1080
        val win = BallGeometry.windowSize(d, room)
        assertEquals(168, win)
        // 贴边：可见圆离屏幕边 m。
        val right = BallGeometry.windowX(false, w, d, room, m, false)
        assertEquals(w - m, right + room + d)
        val left = BallGeometry.windowX(true, w, d, room, m, false)
        assertEquals(m, left + room)
        // 吸边：圆心正好在屏幕边上。
        assertEquals(w, BallGeometry.centerX(BallGeometry.windowX(false, w, d, room, m, true), d, room))
        assertEquals(0, BallGeometry.centerX(BallGeometry.windowX(true, w, d, room, m, true), d, room))
    }

    @Test fun ballViewAlphaHelper() {
        assertEquals(0x80FFFFFF.toInt(), BallView.withAlpha(0xFFFFFFFF.toInt(), 128f / 255f))
        assertEquals(0x00123456, BallView.withAlpha(0xFF123456.toInt(), 0f))
    }
}
