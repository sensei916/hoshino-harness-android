package app.hoshino.harness.ui.chat

import java.io.IOException
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Test

class OfflinePreviewDocumentTest {
    @Test fun recognizesOnlyWebDeliverablesWithoutCaseSensitivity() {
        assertTrue(OfflinePreviewDocument.supports("Ride.HTML"))
        assertTrue(OfflinePreviewDocument.supports("ride.htm"))
        assertTrue(OfflinePreviewDocument.supports("bike.svg"))
        assertFalse(OfflinePreviewDocument.supports("bike.html.zip"))
        assertFalse(OfflinePreviewDocument.supports(".js"))
    }

    @Test fun documentIsOpaqueAndCannotChangeTheOuterSandbox() {
        val file = """<p>鹈鹕 & 自行车</p></iframe><iframe sandbox="allow-same-origin"><script>document.body.dataset.playing="yes"</script>"""
        val wrapper = OfflinePreviewDocument.wrap("ride.html", file.toByteArray())
        assertEquals(1, Regex("<iframe ").findAll(wrapper).count())
        assertTrue(wrapper.contains("""sandbox="allow-scripts" srcdoc=""""))
        assertFalse(wrapper.contains("""sandbox="allow-same-origin""""))
        assertFalse(wrapper.contains("<script>"))
        assertTrue(wrapper.contains("&lt;script&gt;document.body.dataset.playing=&quot;yes&quot;&lt;/script&gt;"))
        assertTrue(wrapper.contains("鹈鹕 &amp; 自行车"))
        assertTrue(wrapper.indexOf("Content-Security-Policy") < wrapper.indexOf("鹈鹕"))
        for (directive in listOf("default-src", "connect-src", "worker-src", "frame-src", "form-action", "base-uri")) {
            assertTrue(wrapper.contains("$directive 'none'"))
        }
    }

    @Test fun standaloneSvgIsOnlyAnImageInsideTheSandbox() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg"><script>marker()</script></svg>"""
        val wrapper = OfflinePreviewDocument.wrap("ride.svg", svg.toByteArray())
        val encoded = java.util.Base64.getEncoder().encodeToString(svg.toByteArray())
        assertTrue(wrapper.contains("data:image/svg+xml;base64,$encoded"))
        assertFalse(wrapper.contains("marker()"))
    }

    @Test fun emptyAndOversizedDeliveriesAreRejectedBeforeRendering() {
        val file = kotlin.io.path.createTempFile(suffix = ".html").toFile()
        try {
            assertThrows(IOException::class.java) { OfflinePreviewDocument.read(file) }
            RandomAccessFile(file, "rw").use { it.setLength(2 * 1024 * 1024 + 1L) }
            assertThrows(IOException::class.java) { OfflinePreviewDocument.read(file) }
            file.writeText("<p>可以打开</p>")
            assertTrue(OfflinePreviewDocument.read(file).contains("可以打开"))
        } finally {
            file.delete()
        }
    }
}
