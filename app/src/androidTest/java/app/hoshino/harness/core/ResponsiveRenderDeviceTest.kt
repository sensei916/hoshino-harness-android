package app.hoshino.harness.core

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Actual system WebView, rather than a mocked WebView or a filesystem-only check. */
@RunWith(AndroidJUnit4::class)
class ResponsiveRenderDeviceTest {
    @Test fun onlyThePhoneViewportReportsHorizontalOverflowAndPageScriptStaysDisabled() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val html = File.createTempFile("responsive-test-", ".html", context.cacheDir)
        try {
            html.writeText(
                """
                <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
                <style>body{margin:0} main{width:520px}</style>
                <main>Responsive test</main><script>document.querySelector('main').style.width='10px';</script>
                """.trimIndent()
            )
            val views = OfflineRender.inspect(context, html, JSONObject().put("responsive", true).put("screenshot", false)).getJSONObject("views")
            val phone = views.getJSONObject("phone")
            val desktop = views.getJSONObject("desktop")
            assertEquals(390, phone.getInt("cssWidth"))
            assertEquals(844, phone.getInt("cssHeight"))
            assertEquals(1280, desktop.getInt("cssWidth"))
            assertEquals(800, desktop.getInt("cssHeight"))
            assertTrue(phone.getJSONArray("findings").toString(), phone.getJSONArray("findings").toString().contains("HTML_HORIZONTAL_OVERFLOW"))
            assertFalse(desktop.getJSONArray("findings").toString(), desktop.getJSONArray("findings").toString().contains("HTML_HORIZONTAL_OVERFLOW"))
            assertFalse(phone.has("screenshot"))
            assertFalse(desktop.has("screenshot"))
        } finally {
            html.delete()
        }
    }
}
