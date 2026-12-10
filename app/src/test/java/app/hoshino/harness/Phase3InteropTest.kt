package app.hoshino.harness

import app.hoshino.harness.core.DesktopRemoteClient
import app.hoshino.harness.core.DesktopRemotePairing
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class Phase3InteropTest {
    @Test fun pairsByVerifiedTlsAndMovesOnlyTheOwnerOptedInDemoOnLoopback() = runBlocking {
        val project = generateSequence(File(".").canonicalFile) { it.parentFile }
            .take(8).first { File(it, "pc-bridge/companion.py").isFile }
        val fixture = """
            from companion import open_demo
            with open_demo(host="127.0.0.1", port=0, share_demo=True, allow_manual_tap=True) as (server, pair):
                print(pair, flush=True)
                server.serve_forever()
        """.trimIndent()
        val process = ProcessBuilder("python3", "-u", "-c", fixture).directory(project)
            .apply { environment()["PYTHONPATH"] = File(project, "pc-bridge").absolutePath }.start()
        val reader = Executors.newSingleThreadExecutor()
        try {
            val ready = reader.submit<String> { process.inputStream.bufferedReader().readLine().orEmpty() }
            val uri = ready.get(15, TimeUnit.SECONDS)
            check(uri.startsWith("hoshino-pc://pair?")) { "Companion did not start its paired test surface" }
            val bad = Regex("pin=([0-9a-f])").replaceFirst(uri, "pin=" + if (uri.contains("pin=0")) "1" else "0")
            check(bad != uri)
            val wrong = DesktopRemoteClient(DesktopRemotePairing.parse(bad))
            try {
                assertTrue("A different TLS fingerprint must not redeem a pairing code", withTimeout(10_000) {
                    runCatching { wrong.pair() }.isFailure
                })
            } finally { wrong.close() }
            val client = DesktopRemoteClient(DesktopRemotePairing.parse(uri))
            try {
                withTimeout(20_000) {
                    assertTrue(client.pair())
                    val original = client.frame()
                    assertTrue(original.size in 8..2*1024*1024)
                    client.tap(0.71, 0.56)
                    kotlinx.coroutines.delay(275)
                    assertFalse("Manual tap must visibly change the actual served frame", original.contentEquals(client.frame()))
                    client.revoke()
                    assertTrue("A second pair with the old code may not create another lease", runCatching {
                        val replay = DesktopRemoteClient(DesktopRemotePairing.parse(uri))
                        try { replay.pair() } finally { replay.close() }
                    }.isFailure)
                }
            } finally { client.close() }
        } finally {
            process.destroy()
            if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly()
            reader.shutdownNow()
        }
    }
}
