package app.hoshino.harness.core

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.hoshino.bridge.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/** Exercise NativeKernel.start(), authenticated /ready, the real loopback cookie and WebSocket.
 * The only substituted component is the Android-only ARM64 proot launcher. No provider calls. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class KernelPrewarmRecoveryTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private class TestLauncher(val failFirst: Boolean = false) : KernelLauncher {
        val calls = AtomicInteger()
        val launches = kotlinx.coroutines.channels.Channel<JSONObject>(8)
        var lastExit: ((Int) -> Unit)? = null
        override suspend fun launch(context: Context, bootstrap: JSONObject, onExit: (Int) -> Unit,
                                    onDiagnostic: (String) -> Unit, level: KernelStartLevel, timeline: StartupTimeline?): Process {
            if (calls.incrementAndGet() == 1 && failFirst) throw IOException("synthetic")
            lastExit = onExit
            launches.send(bootstrap)
            return object : Process() {
                override fun getOutputStream() = java.io.ByteArrayOutputStream()
                override fun getInputStream() = java.io.ByteArrayInputStream(byteArrayOf())
                override fun getErrorStream() = inputStream
                override fun waitFor() = 0
                override fun exitValue() = 0
                override fun destroy() {}
            }
        }
        override fun stop() {}
        suspend fun next() = withTimeout(5_000) { launches.receive() }
    }

    private suspend fun NativeKernel.phase(expected: String) = withTimeout(5_000) { state.first { it.phase == expected } }

    private suspend fun notify(bootstrap: JSONObject, port: Int, valid: Boolean = true) = withContext(Dispatchers.IO) {
        val url = URL("http://127.0.0.1:${bootstrap.getInt("callbackPort")}/ready")
        val conn = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        val encoded = JSONObject().put("port", port).put("token", "test-only")
            .put("dshVersion", "test").toString().toByteArray()
        try {
            conn.doOutput = true
            conn.connectTimeout = 3_000
            conn.readTimeout = 5_000
            conn.requestMethod = "POST"
            conn.setRequestProperty("Authorization", "Bearer " + if (valid) bootstrap.getString("callbackToken") else "bad")
            conn.setFixedLengthStreamingMode(encoded.size)
            conn.outputStream.use { it.write(encoded) }
            conn.responseCode
        } finally { conn.disconnect() }
    }

    private fun MockWebServer.accept(): CompletableDeferred<WebSocket> {
        val socket = CompletableDeferred<WebSocket>()
        enqueue(MockResponse().setResponseCode(302).setHeader("Set-Cookie","demo=only; Path=/; HttpOnly"))
        enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { socket.complete(webSocket) }
        }))
        return socket
    }

    private fun exercise(failFirst: Boolean = false, test: suspend (NativeKernel, TestLauncher, MockWebServer) -> Unit) {
        runBlocking {
            val launcher = TestLauncher(failFirst)
            val kernel = NativeKernel(context, launcher) { _, _ -> JSONObject() }
            val server = MockWebServer()
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            try { withTimeout(20_000) { test(kernel, launcher, server) } }
            finally { kernel.stopAndWait(); server.shutdown() }
        }
    }

    @Test fun launchExceptionDoesNotLatchAndRepeatedStartsShareOneAttempt() = exercise(true) { kernel, launcher, server ->
        kernel.start()
        kernel.phase("崩溃")
        coroutineScope { repeat(4) { launch(Dispatchers.Default) { kernel.start() } } }
        val second = launcher.next()
        server.accept()
        assertEquals(200, notify(second, server.port))
        kernel.phase("已连接")
        assertEquals(2, launcher.calls.get())
        assertEquals(0, kernel.fastStart.load().failures)
    }

    @Test fun aStreamErrorIsNotATransportDisconnect() = exercise { kernel, launcher, server ->
        val socket = server.accept()
        kernel.start()
        val first = launcher.next()
        assertEquals(401, notify(first, server.port, valid = false))
        assertEquals(0, server.requestCount)
        assertEquals(200, notify(first, server.port))
        kernel.phase("已连接")
        val api = kernel.client()
        assertTrue(socket.await().send("""{"type":"error","streamId":"session:stale","error":{"code":"session/not-found"}}"""))
        withTimeout(4_000) { kernel.state.first { s -> s.logs.any { it.contains("mux:session/not-found") } } }
        assertTrue(socket.await().send("bad frame"))
        withTimeout(4_000) { kernel.state.first { s -> s.logs.any { it.contains("frame:") } } }
        server.enqueue(MockResponse().setBody("""{"result":{"ok":true,"value":{"sessions":[]}}}"""))
        assertTrue(api.rpc("session/list", JSONObject(), 3).has("sessions"))
        assertSame(api, kernel.client())
        assertEquals("已连接", kernel.state.value.phase)
        assertEquals(1, launcher.calls.get())
    }

    @Test fun failureAfterReadyCallbackRetriesUntilAuthenticated() = exercise { kernel, launcher, server ->
        server.enqueue(MockResponse().setResponseCode(403))
        kernel.start()
        val first = launcher.next()
        assertEquals(500, notify(first, server.port))
        val staleExit = launcher.lastExit!!
        val second = launcher.next()
        assertNotEquals(first.getString("callbackToken"), second.getString("callbackToken"))
        assertEquals("启动中", kernel.state.value.phase)
        server.accept()
        assertEquals(200, notify(second, server.port))
        kernel.phase("已连接")
        staleExit(1)
        delay(700)
        assertEquals("已连接", kernel.state.value.phase)
        assertEquals(2, launcher.calls.get())
    }

    @Test fun aRealReconnectRestoresTheSocketWithoutStartingAnotherKernel() = exercise { kernel, launcher, server ->
        val first = server.accept()
        kernel.start()
        assertEquals(200, notify(launcher.next(), server.port))
        kernel.phase("已连接")
        val api = kernel.client()
        val next = CompletableDeferred<WebSocket>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { next.complete(webSocket) }
        }))
        first.await().close(1000, "test")
        withTimeout(5_000) { next.await() }
        withTimeout(5_000) {
            kernel.state.first { s -> s.phase == "已连接" && s.logs.any { it.contains("restored") } }
        }
        assertEquals(1, launcher.calls.get())
        assertSame(api, kernel.client())
    }

    @Test fun stopCancelsDelayedRecovery() = exercise { kernel, launcher, _ ->
        kernel.start()
        launcher.next()
        launcher.lastExit!!(1)
        kernel.stop()
        delay(800)
        assertEquals("未连接", kernel.state.value.phase)
        assertEquals(1, launcher.calls.get())
    }

    @Test fun legacyTimeoutEndsWaitAndExplicitRetryStillWorks() {
        runBlocking {
            val launcher = TestLauncher()
            val kernel = NativeKernel(context, launcher, readyTimeoutMs = 200) { _, _ -> JSONObject() }
            kernel.fastStart.save(FastStartState(enabled = false))
            try {
                kernel.start()
                launcher.next()
                kernel.phase("崩溃")
                assertEquals(KernelStartLevel.Legacy, kernel.state.value.level)
                assertEquals("failed", kernel.startupReport()?.getJSONObject("last")?.getString("outcome"))
                val failure = runCatching { withTimeout(1_000) { kernel.client() } }.exceptionOrNull()
                assertTrue(failure is IllegalStateException && failure !is CancellationException)
                delay(650)
                assertEquals(1, launcher.calls.get())
                kernel.start()
                launcher.next()
                assertEquals(2, launcher.calls.get())
            } finally { kernel.stopAndWait() }
        }
    }

    @Test fun repeatedLaunchFailuresAreBoundedAndCanBeRetriedManually() = exercise { kernel, launcher, server ->
        kernel.start()
        repeat(4) {
            launcher.next()
            launcher.lastExit!!(1)
        }
        kernel.phase("崩溃")
        assertTrue(kernel.state.value.logs.any { it.contains("已停止自动重试") })
        assertEquals(4, launcher.calls.get())
        server.accept()
        kernel.start()
        assertEquals(200, notify(launcher.next(), server.port))
        kernel.phase("已连接")
        assertEquals(KernelStartLevel.Legacy, kernel.state.value.level)
        assertEquals(5, launcher.calls.get())
    }

    @Test fun failedHealthFileWriteCannotStrandLiveSocket() = exercise { kernel, launcher, server ->
        val health = File(context.filesDir, "m2-runtime-health.json")
        check(health.mkdir())
        server.accept()
        kernel.start()
        assertEquals(200, notify(launcher.next(), server.port))
        kernel.phase("已连接")
        assertEquals(1, launcher.calls.get())
    }
}
