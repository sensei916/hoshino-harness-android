package app.hoshino.harness.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayTrialTest {
    @Test fun restoresTheExactOverrideOrFactoryDefault() {
        assertEquals("reset", DisplaySetting.Density.previous("Physical density: 440"))
        assertEquals("390", DisplaySetting.Density.previous("Physical density: 440\nOverride density: 390"))
        assertEquals("1080x2400", DisplaySetting.Size.previous("Physical size: 1440x3200\nOverride size: 1080x2400"))
        assertNull(DisplaySetting.Size.previous("Physical size: 1440x3200\nOverride size: ?"))
        assertNull(DisplaySetting.Density.previous("Unknown display"))
    }

    @Test fun verifiesBoundsAndArmsRollbackBeforeChangingDisplay() {
        assertTrue(DisplaySetting.Size.accepts("2400x1080"))
        assertFalse(DisplaySetting.Size.accepts("480x4200"))
        assertFalse(DisplaySetting.Density.accepts("641"))
        assertFalse(DisplaySetting.Density.accepts("360; id"))
        val command = DisplayTrial.arm(DisplaySetting.Density, "a".repeat(32), "reset", "360")
        assertTrue(command.contains("sleep 15"))
        assertTrue(command.indexOf("wm density reset") < command.indexOf("kill -0"))
        assertTrue(command.endsWith("wm density 360"))
    }
}
