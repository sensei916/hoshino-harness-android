package dev.hoshino.bridge.phone.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageOpsTest {
    @Test fun commandRunsAsOneShotAppProcess() {
        val c = PackageOps.command("/data/app/x/base.apk", "com.miui.video")
        assertTrue(c.startsWith("CLASSPATH='/data/app/x/base.apk' app_process /system/bin dev.hoshino.bridge.phone.shell.PackageOps uninstall-keep 'com.miui.video' 0"))
    }

    @Test fun parsesResultLine() {
        assertEquals(0 to "", PackageOps.parse("noise\nstatus=0 message="))
        assertEquals(1 to "DELETE_FAILED_INTERNAL_ERROR", PackageOps.parse("status=1 message=DELETE_FAILED_INTERNAL_ERROR"))
        assertNull(PackageOps.parse("java.lang.SecurityException"))
    }
}
