package app.hoshino.harness.ui.settings

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, manifest = Config.NONE)
class ExecutorFormTest {
    @Test fun addressAcceptsWebSocketOrAbsolutePath() {
        assertNull(ExecutorForm.addressProblem("ws://192.168.1.10:4500"))
        assertNull(ExecutorForm.addressProblem("ws://127.0.0.1:4500"))
        assertNull(ExecutorForm.addressProblem("wss://pc.local/app"))
        assertNull(ExecutorForm.addressProblem("/data/local/bin/codex"))
        assertNotNull(ExecutorForm.addressProblem("wss://user:pass@pc.local/app"))
        assertNotNull(ExecutorForm.addressProblem("wss://pc.local/app?token=1"))
        assertNotNull(ExecutorForm.addressProblem("/data/../bin/codex"))
        assertNotNull(ExecutorForm.addressProblem("http://pc:4500"))
        assertNotNull(ExecutorForm.addressProblem("codex"))
        assertNotNull(ExecutorForm.addressProblem(""))
    }

    @Test fun hashAndUrlChecks() {
        val hex = "a".repeat(64)
        assertNull(ExecutorForm.hashProblem(hex))
        assertNull(ExecutorForm.hashProblem("sha256:" + hex.uppercase()))
        assertNotNull(ExecutorForm.hashProblem("abc"))
        assertNull(ExecutorForm.urlProblem("https://example.org/codex"))
        assertNull(ExecutorForm.urlProblem("http://127.0.0.1:8080/codex"))
        assertNotNull(ExecutorForm.urlProblem("http://example.org/codex"))
    }

    @Test fun connectionLabelIsPlainChinese() {
        assertEquals("已连接", ExecutorForm.connectionLabel(JSONObject().put("connected", true)))
        assertEquals("未设置地址", ExecutorForm.connectionLabel(JSONObject().put("endpoint", JSONObject.NULL)))
        assertEquals("未连接", ExecutorForm.connectionLabel(JSONObject().put("endpoint", "ws://a:1")))
        assertEquals("读取中…", ExecutorForm.connectionLabel(null))
    }

    @Test fun bModeEligibilityAndTokenRules() {
        assertTrue(ExecutorForm.isLoopbackWs("ws://127.0.0.1:8765"))
        assertTrue(ExecutorForm.isLoopbackWs("ws://127.0.0.1:4500"))
        assertTrue(ExecutorForm.isLoopbackWs("ws://localhost:4500/ws"))
        assertFalse(ExecutorForm.isLoopbackWs("ws://192.168.1.10:4500"))
        assertFalse(ExecutorForm.isLoopbackWs("wss://127.0.0.1:4500"))

        assertTrue(ExecutorForm.supportsBearerToken("wss://pc.local:4500"))
        assertTrue(ExecutorForm.supportsBearerToken("ws://127.0.0.1:8765"))
        assertTrue(ExecutorForm.supportsBearerToken("ws://127.0.0.1:4500"))
        assertFalse(ExecutorForm.supportsBearerToken("ws://192.168.1.10:4500"))
        assertFalse(ExecutorForm.supportsBearerToken("/usr/local/bin/codex"))

        assertTrue(ExecutorForm.bModeAddressNote("/usr/local/bin/codex")!!.contains("stdio"))
        assertTrue(ExecutorForm.bModeAddressNote("ws://127.0.0.1:8765")!!.contains("回环"))
        assertTrue(ExecutorForm.bModeAddressNote("wss://pc.local:4500")!!.contains("Keystore"))
        assertTrue(ExecutorForm.bModeAddressNote("ws://192.168.1.10:4500")!!.contains("必须使用 wss://"))
    }

    @Test fun bModeSwitchesAndGateBadges() {
        val verified = JSONObject()
            .put("available", true)
            .put("canAutoProbe", true)
            .put("probe", JSONObject().put("serverVersion", "0.163.0-termux.3"))
        assertEquals("已通过 6 项门禁 · 0.163.0-termux.3", ExecutorForm.bGateBadge(verified))
        assertTrue(ExecutorForm.canToggleB(verified, hasSession = true, currentDriver = "A"))
        assertFalse(ExecutorForm.canToggleB(verified, hasSession = false, currentDriver = "A"))
        assertTrue(ExecutorForm.canToggleDefaultB(verified))

        val autoProbe = JSONObject().put("available", false).put("canAutoProbe", true).put("endpoint", "/bin/codex")
        assertTrue(ExecutorForm.canToggleB(autoProbe, hasSession = true, currentDriver = "A"))
        assertTrue(ExecutorForm.canToggleDefaultB(autoProbe))
        assertTrue(ExecutorForm.bGateBadge(autoProbe).contains("自动校验"))

        val missingToken = JSONObject()
            .put("available", false)
            .put("canAutoProbe", false)
            .put("endpoint", "wss://pc.local:4500")
            .put("requiresToken", true)
            .put("hasToken", false)
        assertFalse(ExecutorForm.canToggleB(missingToken, hasSession = true, currentDriver = "A"))
        assertFalse(ExecutorForm.canToggleDefaultB(missingToken))
        assertEquals("缺少 Keystore 访问令牌", ExecutorForm.bGateBadge(missingToken))
    }

    @Test fun editedEndpointAndTokenOverrideSavedGateState() {
        val loopback = "ws://127.0.0.1:8765"
        val saved = JSONObject().put("endpoint", loopback).put("canAutoProbe", true)
        assertFalse(ExecutorForm.inputChanged(saved, " $loopback ", ""))
        assertTrue(ExecutorForm.inputChanged(saved, "", ""))
        assertTrue(ExecutorForm.inputChanged(saved, loopback, "changed"))
        assertTrue(ExecutorForm.inputChanged(saved, "wss://pc.local", ""))
        assertTrue(ExecutorForm.canProbeInput(loopback, ""))
        assertTrue(ExecutorForm.canProbeInput("wss://pc.local", "changed"))
        assertFalse(ExecutorForm.canProbeInput("ws://pc.local", ""))
        assertFalse(ExecutorForm.inputChanged(JSONObject().put("endpoint", JSONObject.NULL), "", ""))
        saved.put("probe", JSONObject().put("ok", false))
        assertEquals("未通过门禁", ExecutorForm.bGateBadge(saved))
        assertTrue(ExecutorForm.canToggleDefaultB(saved))
    }

    @Test fun onlyNewestStatusRequestMayPublish() {
        val order = ExecutorRefreshOrder()
        val initial = order.begin()
        val refresh = order.begin()
        assertFalse(order.current(initial))
        assertTrue(order.current(refresh))
        assertFalse(order.current(initial))
    }

    @Test fun versionedTokenSurvivesCrashOnEitherSideOfHostCommit() = kotlinx.coroutines.runBlocking {
        val slots = mutableMapOf("LEGACY" to "first")
        var published = ""
        fun active() = if (published == "clear") null else slots[app.hoshino.harness.core.executorSlot("LEGACY", published)]
        suspend fun update(value: String, clear: Boolean = false, crash: String = "") =
            app.hoshino.harness.core.configureExecutorCredential("LEGACY", value, clear, slots::get,
                { k, v -> slots[k] = v }, { slots.remove(it) }) { version ->
                check(crash != "before")
                val old = published
                if (version != null) published = version
                check(crash != "after")
                JSONObject().put("credentialVersion", published).put("previousVersion", old)
            }
        update("")
        assertEquals("first", active())
        assertTrue(runCatching { update("staged", crash = "before") }.isFailure)
        assertEquals("first", active())
        update("second")
        assertFalse(slots.containsKey("LEGACY"))
        assertTrue(runCatching { update("third", crash = "after") }.isFailure)
        update("")
        assertEquals("third", active())
        assertTrue(runCatching { update("", true, "before") }.isFailure)
        assertEquals("third", active())
        update("", true)
        assertNull(active())
        assertFalse(slots.containsValue("third"))
        update("fourth")
        assertTrue(runCatching { update("", true, "after") }.isFailure)
        assertNull(active())
    }

    @Test fun missingStagedCredentialCannotBePublished() = kotlinx.coroutines.runBlocking {
        var published = false
        val result = runCatching {
            app.hoshino.harness.core.configureExecutorCredential("REF", "fixture", false, { null }, { _, _ -> }, {}) {
                published = true
                JSONObject()
            }
        }
        assertTrue(result.isFailure)
        assertFalse(published)
    }
}
