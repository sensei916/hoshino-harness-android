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

    @Test fun autoFreezeFallsBackToSuspend() {
        val steps = AppTweaks.freezeSteps(AppTweaks.FreezeMode.Auto, "com.ss.android.ugc.aweme")
        assertEquals(listOf(AppTweaks.FreezeMode.Disable, AppTweaks.FreezeMode.Suspend), steps.map { it.mode })
        assertTrue(steps[1].command.startsWith("pm suspend --user 0 com.ss.android.ugc.aweme"))
        assertTrue(AppTweaks.freezeSteps(AppTweaks.FreezeMode.Auto, "bad;pkg").isEmpty())
    }

    @Test fun readBackDecidesSuccess() {
        // HyperOS: disable-user "succeeds" but the app is still enabled.
        assertTrue(!AppTweaks.took(AppTweaks.FreezeMode.Disable, enabled = true, suspended = false, installed = true))
        assertTrue(AppTweaks.took(AppTweaks.FreezeMode.Suspend, enabled = true, suspended = true, installed = true))
        assertTrue(AppTweaks.took(AppTweaks.FreezeMode.Hide, enabled = true, suspended = false, installed = false))
    }

    @Test fun unfreezeUndoesEveryMode() {
        val c = AppTweaks.unfreezeCommand("com.a.b")
        assertTrue(c.contains("pm enable") && c.contains("pm unsuspend") && c.contains("install-existing"))
    }

    @Test fun xiaomiRefusalExplained() =
        assertTrue(AppTweaks.explain("java.lang.SecurityException: Shell cannot change component state for com.a.b to 3")!!.contains("USB 调试（安全设置）"))

    @Test fun hyperOsSystemAppUsesInstallerHide() {
        val steps = AppTweaks.freezeSteps(AppTweaks.FreezeMode.Auto, "com.miui.video", system = true, installerHide = "HIDE")
        assertEquals(listOf(AppTweaks.FreezeMode.Disable, AppTweaks.FreezeMode.Hide, AppTweaks.FreezeMode.Suspend), steps.map { it.mode })
        assertTrue(steps[1].command.endsWith("HIDE"))
    }

    @Test fun xiaomiCoreAppsRefused() =
        assertTrue(AppTweaks.check(AppTweaks.Action.Freeze, "com.xiaomi.finddevice", own, true) is AppTweaks.Verdict.Refused)
}
