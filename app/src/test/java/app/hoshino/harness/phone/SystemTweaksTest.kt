package app.hoshino.harness.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemTweaksTest {
    private fun shell(s: String, v: String?) = (SystemTweaks.plan(s, v) as SystemTweaks.Plan.Shell).command

    @Test fun wifiOnOff() {
        assertTrue(shell("wifi", "off").startsWith("cmd wifi set-wifi-enabled disabled"))
        assertTrue(shell("wifi", "打开").contains("enabled"))
    }

    @Test fun missingValueIsInvalid() = assertTrue(SystemTweaks.plan("bluetooth", null) is SystemTweaks.Plan.Invalid)

    @Test fun brightnessPercent() = assertTrue(shell("brightness", "50%").endsWith("screen_brightness 128"))

    @Test fun volumeGoesThroughAudioManager() = assertEquals(SystemTweaks.Plan.Volume(3, 30), SystemTweaks.plan("volume_media", "30"))

    @Test fun dndModes() {
        assertEquals("cmd notification set_dnd none", shell("dnd", "silence"))
        assertEquals("cmd notification set_dnd off", shell("dnd", "off"))
    }

    @Test fun densityReset() = assertEquals("wm density reset", shell("density", "reset"))

    @Test fun unknownSetting() = assertTrue(SystemTweaks.plan("format_phone", "on") is SystemTweaks.Plan.Invalid)

    @Test fun permissionCommands() {
        val c = SystemTweaks.permissionCommand("com.tencent.mm", "camera", grant = false)!!
        assertTrue(c.contains("pm revoke --user 0 com.tencent.mm android.permission.CAMERA"))
        assertEquals("cmd appops set --user 0 com.foo.bar SYSTEM_ALERT_WINDOW allow", SystemTweaks.permissionCommand("com.foo.bar", "overlay", grant = true))
        assertNull(SystemTweaks.permissionCommand("com.foo;rm", "camera", true))
        assertNull(SystemTweaks.permissionCommand("com.foo.bar", "root", true))
    }
}
