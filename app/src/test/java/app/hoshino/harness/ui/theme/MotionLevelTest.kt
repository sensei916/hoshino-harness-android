package app.hoshino.harness.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionLevelTest {
    @Test fun parsesKeysNamesAndLabels() {
        assertEquals(MotionLevel.Off, MotionLevel.parse("off"))
        assertEquals(MotionLevel.Rich, MotionLevel.parse("Rich"))
        assertEquals(MotionLevel.Subtle, MotionLevel.parse("简洁"))
        assertEquals(MotionLevel.Standard, MotionLevel.parse(" standard "))
        assertNull(MotionLevel.parse("bogus"))
        assertNull(MotionLevel.parse(null))
    }

    @Test fun offDisablesEverything() {
        assertFalse(MotionLevel.Off.enabled)
        assertEquals(0f, MotionLevel.Off.durationScale)
        assertEquals(1f, MotionLevel.Off.pressScale)
        assertEquals(0, HoshinoMotion.ms(MotionLevel.Off, 300))
    }

    @Test fun levelsAreOrdered() {
        assertTrue(MotionLevel.Subtle.durationScale < MotionLevel.Standard.durationScale)
        assertTrue(MotionLevel.Standard.durationScale < MotionLevel.Rich.durationScale)
        assertTrue(MotionLevel.Rich.pressScale < MotionLevel.Standard.pressScale)
        assertEquals(300, HoshinoMotion.ms(MotionLevel.Standard, 300))
    }
}
