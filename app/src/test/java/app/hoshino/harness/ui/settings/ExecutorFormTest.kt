package app.hoshino.harness.ui.settings

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.app.Application

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, manifest = Config.NONE)
class ExecutorFormTest {
    @Test fun addressAcceptsWebSocketOrAbsolutePath() {
        assertNull(ExecutorForm.addressProblem("ws://192.168.1.10:4500"))
        assertNull(ExecutorForm.addressProblem("wss://pc.local/app"))
        assertNull(ExecutorForm.addressProblem("/data/local/bin/codex"))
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
}
