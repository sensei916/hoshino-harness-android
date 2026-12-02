package app.hoshino.harness.phone

import app.hoshino.harness.phone.SharedAppGuard.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class SharedAppGuardTest {
    @Test fun agentStillHasItsApp() = assertEquals(Verdict.Fine, SharedAppGuard.verdict("com.ss.android.ugc.aweme", "com.ss.android.ugc.aweme", "com.miui.home", false))

    @Test fun userPulledItToMain() = assertEquals(Verdict.UserHasIt, SharedAppGuard.verdict("com.ss.android.ugc.aweme", null, "com.ss.android.ugc.aweme", false))

    @Test fun userLeftAfterWeWaited() = assertEquals(Verdict.UserLeft, SharedAppGuard.verdict("com.ss.android.ugc.aweme", null, "com.miui.home", true))

    @Test fun userWatchingOtherAppIsNotOurBusiness() {
        assertEquals(Verdict.Fine, SharedAppGuard.verdict("com.taobao.taobao", "com.taobao.taobao", "tv.danmaku.bili", false))
        assertEquals(Verdict.Fine, SharedAppGuard.verdict(null, null, "tv.danmaku.bili", false))
    }

    @Test fun parsesFocusOp() = assertEquals("ignore", PhoneLedger.parseMode("TAKE_AUDIO_FOCUS: ignore; time=+1s", "TAKE_AUDIO_FOCUS"))
}
