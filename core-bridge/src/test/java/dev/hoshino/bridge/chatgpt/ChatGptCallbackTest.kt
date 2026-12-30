// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package dev.hoshino.bridge.chatgpt

import dev.hoshino.bridge.oauth.LoopbackCallback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket

class ChatGptCallbackTest {
    // ---------- loopback ----------

    @Test fun loopbackBindsLocalhostAndHandlesOneCallback() = runBlocking {
        LoopbackCallback.open().use { cb ->
            assertTrue(cb.redirectUri.matches(Regex("""http://127\.0\.0\.1:\d+/auth/callback""")))
            val client = OkHttpClient()
            val waiting = async(Dispatchers.IO) { cb.await(10_000, { it["state"] == "s" }) { "<p>ok ${it["code"]}</p>" } }
            withContext(Dispatchers.IO) {
                val miss = client.newCall(Request.Builder().url("http://127.0.0.1:${cb.port}/favicon.ico").build()).execute()
                assertEquals(404, miss.code); miss.close()
                val stranger = client.newCall(Request.Builder().url("${cb.redirectUri}?code=x&state=other").build()).execute()
                assertEquals("a callback from another attempt is refused", 400, stranger.code); stranger.close()
                val hit = client.newCall(Request.Builder().url("${cb.redirectUri}?code=a%20b&state=s").build()).execute()
                assertEquals(200, hit.code)
                assertEquals("<p>ok a b</p>", hit.body!!.string())
            }
            assertEquals(mapOf("code" to "a b", "state" to "s"), waiting.await())
            assertTrue(InetAddress.getByName(LoopbackCallback.HOST).isLoopbackAddress)
        }
    }

    @Test fun loopbackTimesOutAndClosesThePort() = runBlocking {
        val cb = LoopbackCallback.open()
        val port = cb.port
        assertNull(cb.await(400) { "" })
        cb.close()
        assertTrue("closed port no longer accepts", runCatching { Socket("127.0.0.1", port).close() }.isFailure)
    }
}
