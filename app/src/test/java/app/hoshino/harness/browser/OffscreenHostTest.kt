package app.hoshino.harness.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OffscreenHostTest {
    @Test fun originsUseExactLoopbackAndPort() {
        assertEquals("http://127.0.0.1:8090", OffscreenCdpHost.origin("http://127.0.0.1:8090/foo?fixture=yes"))
        assertEquals("http://localhost:3210", OffscreenCdpHost.origin("http://localhost:3210/"))
        for (s in listOf("https://example.org/", "http://localhost.invalid:3210", "file:///foo", "http://x@localhost:3210", "http://127.0.0.1:98765/"))
            assertTrue(runCatching { OffscreenCdpHost.origin(s) }.isFailure)
    }
}
