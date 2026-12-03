package app.hoshino.harness.workbench

import android.app.Application
import app.hoshino.harness.core.PrintableDocument
import app.hoshino.harness.phone.BuiltinAppGuides
import app.hoshino.harness.phone.setup.BackgroundGuide
import dev.hoshino.bridge.SessionClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class, manifest = Config.NONE)
class ZeroCostTest {
    @Test fun desktopOriginsRejectPlaintextNetworkAndEmbeddedCredentials() {
        assertEquals("https://my-host.example:9443/", SessionClient.desktopOrigin("https://my-host.example:9443").toString())
        assertEquals("http://127.0.0.1:3080/", SessionClient.desktopOrigin("http://127.0.0.1:3080").toString())
        assertEquals("http://[::1]:3080/", SessionClient.desktopOrigin("http://[::1]:3080").toString())
        for (address in listOf("http://10.0.0.9:3080", "http://localhost:3080", "https://name@my-host.example",
            "https://my-host.example/subpath", "https://my-host.example/?token=value", "http://127.0.0.1.example")) {
            assertTrue(address, runCatching { SessionClient.desktopOrigin(address) }.isFailure)
        }
    }

    @Test fun mailboxOriginsAreHttpsOrAnExplicitLoopbackTunnel() {
        assertEquals("https://my-host.example/private", PeerMailbox.endpoint("https://my-host.example/private").toString())
        assertEquals("http://127.0.0.1:47817", PeerMailbox.endpoint("http://127.0.0.1:47817").toString())
        for (bad in listOf("http://192.0.2.10:47817", "https://name@my-host.example", "https://my-host.example/?token=a", "file:///sdcard/tasks")) {
            assertTrue(bad, runCatching { PeerMailbox.endpoint(bad) }.isFailure)
        }
    }

    @Test fun wrapsPagesAtLineBoundaries() {
        assertEquals(listOf(0), PrintableDocument.pageStarts(intArrayOf(0, 14, 28), 28))
        assertEquals(listOf(0, 2, 4), PrintableDocument.pageStarts(intArrayOf(0, 14, 27, 40, 50, 63), 28))
        assertTrue(PrintableDocument.pageStarts(intArrayOf(0), 28).isEmpty())
    }

    @Test fun detectsVendorAliasesWithoutFollowingAnUnrelatedBrand() {
        assertEquals(BackgroundGuide.Xiaomi, BackgroundGuide.forDevice(" Xiaomi", "POCO"))
        assertEquals(BackgroundGuide.Oppo, BackgroundGuide.forDevice("OnePlus", "ONEPLUS"))
        assertEquals(BackgroundGuide.Vivo, BackgroundGuide.forDevice("vivo", "iQOO"))
        assertEquals(BackgroundGuide.Honor, BackgroundGuide.forDevice("HUAWEI", "Honor"))
        assertEquals(BackgroundGuide.Huawei, BackgroundGuide.forDevice("HUAWEI", "HUAWEI"))
        assertEquals(BackgroundGuide.Android, BackgroundGuide.forDevice("Google", "Pixel"))
    }

    @Test fun matchesBuiltinAppPackagesAndRecognizedAliases() {
        assertEquals("微信", BuiltinAppGuides.resolve("WeChat")?.name)
        assertEquals("Chrome", BuiltinAppGuides.resolve("com.android.chrome")?.name)
        assertEquals(null, BuiltinAppGuides.resolve("com.unrelated.chrome"))
    }

    @Test fun usesExplicitParameterSlotsForRepeatedEditableTargets() {
        val action = RecordedAction("tap", "com.example:id/search", parameterInput = true)
        val demo = Walkthrough("com.example", "App", 0, actions = listOf(action, action, RecordedAction("hold", "com.example:id/item")))
        val prompt = demonstrationPrompt(demo)
        assertEquals(2, "候选参数 1".toRegex().findAll(prompt).count())
        assertTrue(prompt.contains("长按 com.example:id/item"))
        assertFalse(prompt.contains("候选参数 2"))
    }

    @Test fun opensNodeCompatibleAesGcmAndRejectsTampering() {
        val key = ByteArray(32) { it.toByte() }
        // Node crypto, nonce 00 through 0b, AAD HOSHINO1, plaintext {"text":"星野"}.
        val fixture = Base64.getDecoder().decode("SE9TSElOTzEAAQIDBAUGBwgJCgs8IKJ+vZHgIa+nDxRYbvZP/h++hRLXzGl+PKCNRMsXWF8=")
        assertEquals("星野", TaskExchange.open(fixture, key).getString("text"))
        fixture[fixture.lastIndex] = (fixture.last().toInt() xor 1).toByte()
        assertTrue(runCatching { TaskExchange.open(fixture, key) }.isFailure)
        val packet = TaskExchange.seal(JSONObject().put("text", "返还"), key)
        assertEquals("返还", TaskExchange.open(packet, key).getString("text"))
        assertTrue(runCatching { TaskExchange.open(packet, ByteArray(32)) }.isFailure)
    }
}
