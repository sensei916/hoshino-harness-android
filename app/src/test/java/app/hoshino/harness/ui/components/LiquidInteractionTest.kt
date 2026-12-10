package app.hoshino.harness.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidInteractionTest {
    @Test fun underdampedPressMatchesUpstreamReference() {
        // Fixtures run against the unmodified engine.ts stepSpring body, not Compose's spring.
        val s = LiquidPhysics.Spring()
        assertTrue(LiquidPhysics.stepSpring(s, 1.0, LiquidPhysics.Press, 1.0 / 60.0))
        assertEquals(0.03186261557235326, s.x, 1e-12)
        assertEquals(3.608297868933005, s.v, 1e-12)
    }

    @Test fun criticallyDampedReleaseMatchesUpstreamReference() {
        val s = LiquidPhysics.Spring(1.1, 0.4)
        assertTrue(LiquidPhysics.stepSpring(s, 0.0, LiquidPhysics.LightFade, 0.067))
        assertEquals(0.818233236882206, s.x, 1e-12)
        assertEquals(-6.054133951169721, s.v, 1e-12)
    }

    @Test fun sourceSpringsSettleAtTheirTargetAndDoNotNeedIdleFrames() {
        val settings = listOf(LiquidPhysics.Press, LiquidPhysics.HoverX, LiquidPhysics.HoverY)
        val steps = settings.map { tune ->
            val spring = LiquidPhysics.Spring()
            var frames = 0
            do { frames++ } while (LiquidPhysics.stepSpring(spring, 1.0, tune, 1.0 / 60) && frames < 300)
            assertEquals(1.0, spring.x, 0.0)
            assertEquals(0.0, spring.v, 0.0)
            assertFalse(LiquidPhysics.stepSpring(spring, 1.0, tune, 1.0 / 60))
            frames
        }
        assertEquals(listOf(52, 69, 113), steps)
    }

    @Test fun opticalBodyUsesOriginalGrowthCapAndPressOvershootLimit() {
        val resting = LiquidPhysics.lensScale(width = 48f, height = 48f, press = 0.0, hoverX = 0.0, hoverY = 0.0)
        assertEquals(LiquidPhysics.Scale(1f, 1f), resting)
        assertEquals(1.08f, LiquidPhysics.lensScale(48f, 48f, 1.0, 0.0, 0.0).x, 1e-6f)
        assertEquals(1.05f, LiquidPhysics.lensScale(240f, 48f, 1.0, 0.0, 0.0).x, 1e-6f)
        assertEquals(1.092f, LiquidPhysics.lensScale(48f, 48f, 2.0, 0.0, 0.0).x, 1e-6f)
        val hover = LiquidPhysics.lensScale(192f, 48f, 0.0, 1.0, 1.0)
        assertEquals(1.04f, hover.x, 1e-6f)
        assertEquals(1.16f, hover.y, 1e-6f)
    }

    @Test fun sourceLightUsesTheRadiusClampAndSeparateWhiteBlackStrengths() {
        assertEquals(36f, LiquidPhysics.lightRadiusDp(17f), 0f)
        assertEquals(43.2f, LiquidPhysics.lightRadiusDp(48f), 1e-5f)
        assertEquals(180f, LiquidPhysics.lightRadiusDp(640f), 0f)
        assertEquals(.16f, LiquidPhysics.lightStrength(0f), 0f)
        assertEquals(.30f, LiquidPhysics.lightStrength(1f), 0f)
        assertEquals(.23f, LiquidPhysics.lightStrength(.425f), 1e-6f)
    }

    @Test fun tabTravelAndFingerFollowUseDifferentUpstreamSprings() {
        val slide = LiquidPhysics.Spring()
        val drag = LiquidPhysics.Spring()
        assertTrue(LiquidPhysics.stepSpring(slide, 72.0, LiquidPhysics.Slide, 1.0 / 60))
        assertTrue(LiquidPhysics.stepSpring(drag, 72.0, LiquidPhysics.Drag, 1.0 / 60))
        assertEquals(1.7422830930246533, slide.x, 1e-12)
        assertEquals(196.6574045882404, slide.v, 1e-12)
        assertEquals(10.393597737248214, drag.x, 1e-12)
        assertEquals(986.2722050791708, drag.v, 1e-12)
        repeat(45) { LiquidPhysics.stepSpring(slide, 72.0, LiquidPhysics.Slide, 1.0 / 60) }
        repeat(17) { LiquidPhysics.stepSpring(drag, 72.0, LiquidPhysics.Drag, 1.0 / 60) }
        assertEquals(72.0, slide.x, 0.0)
        assertEquals(72.0, drag.x, 0.0)
        assertEquals(0.0, slide.v, 0.0)
        assertEquals(0.0, drag.v, 0.0)
    }

    @Test fun tabSwellsOnlyUntilItEntersItsArrivalZone() {
        assertTrue(LiquidPhysics.isTabTraveling(95.1, 100.0, 80f))
        assertFalse(LiquidPhysics.isTabTraveling(95.3, 100.0, 80f))
        assertEquals(LiquidPhysics.Scale(1f, 1f), LiquidPhysics.tabScale(0.0))
        assertEquals(1.12f, LiquidPhysics.tabScale(1.0).x, 1e-6f)
        assertEquals(1.35f, LiquidPhysics.tabScale(1.0).y, 1e-6f)
        assertEquals(1.4025f, LiquidPhysics.tabScale(2.0).y, 1e-6f)
    }

    @Test fun tabPointerUsesSourceSlopAndTracksBackWithoutRearmingIt() {
        assertFalse(LiquidPhysics.tabMoved(90f, 93.99f, hadMoved = false))
        assertTrue(LiquidPhysics.tabMoved(90f, 94f, hadMoved = false))
        assertTrue(LiquidPhysics.tabMoved(90f, 91f, hadMoved = true))
        // Native selected tab opens in place; an ordinary quick tap elsewhere still slides.
        assertEquals(80f, LiquidPhysics.tabTouchGoal(90f, 93f, 80f, 3, selectedAtDown = true, moved = false)!!, 0f)
        assertNull(LiquidPhysics.tabTouchGoal(90f, 93f, 80f, 3, selectedAtDown = false, moved = false))
        assertEquals(51f, LiquidPhysics.tabTouchGoal(90f, 91f, 80f, 3, selectedAtDown = false, moved = true)!!, 0f)
        assertEquals(0f, LiquidPhysics.tabTouchGoal(90f, -100f, 80f, 3, selectedAtDown = true, moved = true)!!, 0f)
        assertEquals(160f, LiquidPhysics.tabTouchGoal(90f, 300f, 80f, 3, selectedAtDown = true, moved = true)!!, 0f)
        assertNull(LiquidPhysics.tabTouchGoal(90f, 0f, Float.NaN, 3, selectedAtDown = true, moved = true))
    }

    @Test fun tabLandingUsesBriefRiseAndFadeWithoutIdleAnimation() {
        val cue = LiquidPhysics.TabLanding()
        val dt = 1.0 / 120
        assertFalse(cue.step(arrived = false, dt))
        assertTrue(cue.step(arrived = true, dt))
        assertEquals(0.17335853f, cue.amount, 1e-7f)
        repeat(7) { assertTrue(cue.step(arrived = false, dt)) }
        assertEquals(0.9822317f, cue.amount, 1e-6f)
        repeat(48) { assertTrue(cue.step(arrived = false, dt)) }
        assertEquals(0.07084118f, cue.amount, 1e-6f)
        repeat(120) { cue.step(arrived = false, dt) }
        assertEquals(0f, cue.amount, 0f)
        assertFalse(cue.step(arrived = false, dt))
    }

    @Test fun buttonPullUsesTheBoundedRubberBandAndThinsAcrossThePull() {
        assertEquals(11.2, LiquidPhysics.pullReach(48.0), 1e-10)
        assertEquals(10.0, LiquidPhysics.pullReach(220.0), 1e-10)
        assertEquals(-6.671480144404332, LiquidPhysics.rubberBand(-30.0, 11.2), 1e-10)
        assertEquals(10.488081725312144, LiquidPhysics.rubberBand(300.0, 11.2), 1e-10)
        assertEquals(1.0 - 0.42, LiquidPhysics.pullTuning(48.0, held = false).zeta, 0.0)
        assertEquals(1.0, LiquidPhysics.pullTuning(48.0, held = true).zeta, 0.0)
        val stretched = LiquidPhysics.pullScale(48.0, 48.0, LiquidPhysics.Spring(100.0), LiquidPhysics.Spring())
        assertEquals(1.20f, stretched.x, 1e-6f)
        assertEquals((1.0 / kotlin.math.sqrt(1.2)).toFloat(), stretched.y, 1e-6f)
    }
}
