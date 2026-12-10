package app.hoshino.harness

import app.hoshino.harness.core.DesktopFramePacket
import app.hoshino.harness.core.DesktopRemoteClient
import app.hoshino.harness.core.DesktopRemotePairing
import app.hoshino.harness.core.DesktopRemoteStatus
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
class DesktopAdaptiveInteropTest {
    private suspend fun withPeer(mode: String, body: suspend (DesktopRemoteClient) -> Unit) {
        val project = generateSequence(File(".").canonicalFile) { it.parentFile }
            .take(8).first { File(it, "pc-bridge/companion.py").isFile }
        val fixture = """
            import sys
            from companion import open_demo, Session, Problem
            mode = sys.argv[1]
            if mode == "legacy" or mode == "denied":
                def unavailable(self, token, since):
                    self.check(token)
                    raise Problem(404 if mode == "legacy" else 401)
                Session.frame_v2 = unavailable
            with open_demo(host="127.0.0.1", port=0, share_demo=True, allow_manual_tap=True) as (server, pair):
                print(pair, flush=True)
                server.serve_forever()
        """.trimIndent()
        val process = ProcessBuilder("python3", "-u", "-c", fixture, mode).directory(project)
            .apply { environment()["PYTHONPATH"] = File(project, "pc-bridge").absolutePath }.start()
        val reader = Executors.newSingleThreadExecutor()
        try {
            val ready = reader.submit<String> { process.inputStream.bufferedReader().readLine().orEmpty() }
            val uri = ready.get(15, TimeUnit.SECONDS)
            check(uri.startsWith("hoshino-pc://pair?"))
            val client = DesktopRemoteClient(DesktopRemotePairing.parse(uri))
            try { withTimeout(15_000) { assertTrue(client.pair()); body(client) } }
            finally { client.close() }
        } finally {
            process.destroy()
            if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly()
            reader.shutdownNow()
        }
    }

    @Test fun realPinnedConnectionStreamsPatchIdleAndFreshKeyframe() = runBlocking {
        withPeer("adaptive") {
            val first = it.framePacket(null) as DesktopFramePacket.Full
            assertEquals(0L, first.sequence)
            assertEquals(DesktopFramePacket.Idle(0), it.framePacket(first.sequence))
            it.tap(.82,.78)
            val patch = it.framePacket(first.sequence) as DesktopFramePacket.Patch
            assertEquals(1L, patch.sequence)
            assertEquals(0L, patch.base)
            assertTrue(patch.rect.fits(768,432))
            val key = it.framePacket(null) as DesktopFramePacket.Full
            assertEquals(patch.sequence,key.sequence)
            assertTrue(patch.png.size < key.png.size)
            it.revoke()
        }
    }

    @Test fun onlyCapabilityFailureFallsBackToExistingFrameEndpoint() = runBlocking {
        withPeer("legacy") {
            val first = it.framePacket(null) as DesktopFramePacket.Full
            assertNull(first.sequence)
            assertTrue(first.png.size > 1000)
        }
        withPeer("denied") {
            val failure = runCatching { it.framePacket(null) }.exceptionOrNull()
            assertEquals(401, (failure as? DesktopRemoteStatus)?.status)
        }
    }
}
