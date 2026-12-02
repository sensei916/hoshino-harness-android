package app.hoshino.harness.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** m2.26 灵动岛式形变：弹簧参数、吸入曲线、形状始终从球心长出 / 收回球心、内容透明度先后。 */
class CapsuleMorphTest {
    private val ball = Box.circle(1040f, 800f, 66f)
    private val card = Box.of(36f, 300f, 1008f, 1300f)

    @Test fun springSlightOvershootAndSettles() {
        val (peak, settle) = CapsuleMorph.expandPeak()
        // 微过冲（灵动岛手感）：1%–4%，0.7s 内落定。
        assertTrue("peak=$peak", peak in 1.01f..1.04f)
        assertTrue("settle=$settle", settle in 0.4f..0.7f)
        val s = CapsuleMorph.Spring(0f, 1f, CapsuleMorph.EXPAND_V0)
        assertEquals(0f, s.value(0f), 1e-4f)
        assertEquals(CapsuleMorph.EXPAND_V0, s.velocity(0f), 1e-3f)
        assertEquals(1f, s.value(s.settleSeconds()), 0.003f)
    }

    @Test fun burstOutFasterThanFromRest() {
        // 带初速度「吐出来」：同一时刻比静止起步走得更远。
        val burst = CapsuleMorph.Spring(0f, 1f, CapsuleMorph.EXPAND_V0)
        val rest = CapsuleMorph.Spring(0f, 1f, 0f)
        assertTrue(burst.value(0.05f) > rest.value(0.05f))
    }

    @Test fun reversingKeepsPositionContinuous() {
        // 收起到一半再展开：弹簧从当前位置接着走，不跳。
        val s = CapsuleMorph.Spring(0.37f, 1f, 0f)
        assertEquals(0.37f, s.value(0f), 1e-4f)
    }

    @Test fun swallowAcceleratesToTheEnd() {
        assertEquals(1f, CapsuleMorph.swallow(1f, 0f), 1e-6f)
        assertEquals(0f, CapsuleMorph.swallow(1f, 1f), 1e-6f)
        // 前半段几乎不动（内容先淡出），后段越来越快（被吞没）。
        val firstHalf = 1f - CapsuleMorph.swallow(1f, 0.5f)
        val lastTenth = CapsuleMorph.swallow(1f, 0.9f) - CapsuleMorph.swallow(1f, 1f)
        assertTrue(firstHalf < 0.15f)
        assertTrue(lastTenth > 0.25f)
        assertEquals(0L, CapsuleMorph.swallowMs(1f, 0f))
        assertTrue(CapsuleMorph.swallowMs(0.2f, 1f) >= (CapsuleMorph.SWALLOW_MS * 0.4f).toLong())
    }

    @Test fun shapeStartsAtBallEndsAtCard() {
        assertEquals(ball, CapsuleMorph.shape(ball, card, 0f))
        assertEquals(card, CapsuleMorph.shape(ball, card, 1f))
        // 半程：中心在两者中心连线上（朝球心收缩 / 从球心长出）。
        val mid = CapsuleMorph.shape(ball, card, 0.5f)
        assertEquals((ball.cx + card.cx) / 2f, mid.cx, 0.01f)
        assertEquals((ball.cy + card.cy) / 2f, mid.cy, 0.01f)
    }

    @Test fun radiusIsCircleAtBallAndNeverExceedsHalfSide() {
        assertEquals(66f, CapsuleMorph.radius(72f, 0f, ball), 0.01f)
        // 前段是胶囊（圆角 = 短边一半）：像从球里鼓出来，不是小方块。
        val early = CapsuleMorph.shape(ball, card, 0.1f)
        assertTrue(CapsuleMorph.radius(72f, 0.1f, early) > 0.9f * minOf(early.w, early.h) / 2f)
        for (i in 0..20) {
            val p = i / 20f
            val s = CapsuleMorph.shape(ball, card, p)
            assertTrue(CapsuleMorph.radius(72f, p, s) <= minOf(s.w, s.h) / 2f + 1e-3f)
        }
        assertEquals(72f, CapsuleMorph.radius(72f, 1.02f, CapsuleMorph.shape(ball, card, 1.02f)), 0.01f)
    }

    @Test fun contentFadesInLateAndOutEarly() {
        // 展开：形状够大前完全不显示内容。
        assertEquals(0f, CapsuleMorph.contentAlpha(0.4f, opening = true), 1e-6f)
        assertEquals(1f, CapsuleMorph.contentAlpha(0.9f, opening = true), 1e-6f)
        // 收起：形状才缩一点点内容就已经淡完。
        assertEquals(0f, CapsuleMorph.contentAlpha(CapsuleMorph.OUT_TO, opening = false), 1e-6f)
        assertEquals(1f, CapsuleMorph.contentAlpha(1f, opening = false), 1e-6f)
        assertEquals(1f, CapsuleMorph.labelAlpha(0f), 1e-6f)
        assertEquals(0f, CapsuleMorph.labelAlpha(0.3f), 1e-6f)
    }

    @Test fun fillBlendsBallToCard() {
        val ballC = 0xB8636369.toInt(); val cardC = 0xFFFFFFFF.toInt()
        assertEquals(ballC, CapsuleMorph.fill(ballC, cardC, 0f))
        assertEquals(cardC, CapsuleMorph.fill(ballC, cardC, CapsuleMorph.COLOR_TO))
        assertEquals(cardC, CapsuleMorph.fill(ballC, cardC, 1.02f))
    }

    @Test fun motionOffMeansInstant() {
        assertEquals(0f, CapsuleMorph.response(0f), 0f)
        assertTrue(CapsuleMorph.response(1.15f) > CapsuleMorph.response(1f))
    }
}
