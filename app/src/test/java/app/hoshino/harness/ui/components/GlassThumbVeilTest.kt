package app.hoshino.harness.ui.components

import app.hoshino.harness.ui.theme.MotionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassThumbVeilTest {
    @Test fun onlyRealContactExpandsAnEligibleThumb() {
        assertTrue(expandsLiquidThumb(motion = true, enabled = true, active = true))
        assertFalse(expandsLiquidThumb(motion = true, enabled = true, active = false))
        assertFalse(expandsLiquidThumb(motion = true, enabled = false, active = true))
        assertFalse(expandsLiquidThumb(motion = false, enabled = true, active = true))
    }

    @Test fun operatingSystemAndPowerFallbacksNeverAskForHeavyOptics() {
        assertEquals(ThumbOptics.Solid, thumbOptics(MotionLevel.Off, 36, false))
        assertEquals(ThumbOptics.Solid, thumbOptics(MotionLevel.Rich, 36, true))
        assertEquals(ThumbOptics.Solid, thumbOptics(MotionLevel.Standard, 30, false))
        assertEquals(ThumbOptics.Soft, thumbOptics(MotionLevel.Rich, 32, false))
        assertEquals(ThumbOptics.Soft, thumbOptics(MotionLevel.Subtle, 36, false))
        assertEquals(ThumbOptics.Clear, thumbOptics(MotionLevel.Standard, 36, false))
        assertEquals(ThumbOptics.Rich, thumbOptics(MotionLevel.Rich, 36, false))
    }
}
