package app.hoshino.harness.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppTweaksTest {
    private val own = "dev.hoshino.app"

    @Test fun freezeCommand() = assertEquals("pm disable-user --user 0 com.tencent.mm", AppTweaks.command(AppTweaks.Action.Freeze, "com.tencent.mm"))

    @Test fun rejectsInjection() {
        assertNull(AppTweaks.command(AppTweaks.Action.Freeze, "com.a; reboot"))
        assertNull(AppTweaks.command(AppTweaks.Action.ClearData, "com.a\$(id)"))
        assertNull(AppTweaks.launchCommand("../x"))
    }

    @Test fun protectsCritical() {
        assertTrue(AppTweaks.check(AppTweaks.Action.Freeze, "com.android.systemui", own, true) is AppTweaks.Verdict.Refused)
        assertTrue(AppTweaks.check(AppTweaks.Action.UninstallKeep, own, own, false) is AppTweaks.Verdict.Refused)
        assertTrue(AppTweaks.check(AppTweaks.Action.Freeze, "com.foo.launcher", own, false, defaultLauncher = "com.foo.launcher") is AppTweaks.Verdict.Refused)
        assertTrue(AppTweaks.check(AppTweaks.Action.Freeze, "com.sohu.inputmethod.sogou", own, false, defaultIme = "com.sohu.inputmethod.sogou") is AppTweaks.Verdict.Refused)
    }

    @Test fun unfreezeAlwaysAllowed() = assertTrue(AppTweaks.check(AppTweaks.Action.Unfreeze, "com.android.systemui", own, true) is AppTweaks.Verdict.Ok)

    @Test fun systemAppWarns() = assertTrue(AppTweaks.check(AppTweaks.Action.Freeze, "com.miui.video", own, true) is AppTweaks.Verdict.Warn)

    @Test fun userAppOk() = assertTrue(AppTweaks.check(AppTweaks.Action.Freeze, "com.ss.android.ugc.aweme", own, false) is AppTweaks.Verdict.Ok)

    @Test fun parsesPmList() = assertEquals(setOf("com.a.b", "com.c.d"), AppTweaks.parsePackageList("package:com.a.b\npackage:com.c.d uid:10234\njunk\n"))

    @Test fun densityClamped() {
        assertEquals("wm density 120", AppTweaks.density(10))
        assertEquals("wm density reset", AppTweaks.density(null))
    }
}
