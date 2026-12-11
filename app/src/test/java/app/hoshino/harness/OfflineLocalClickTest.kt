package app.hoshino.harness

import app.hoshino.harness.core.OfflineRender
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [36])
class OfflineLocalClickTest {
    @Test fun arbitraryScriptsAndSelectorsAreNotInputs() {
        assertThrows(IllegalArgumentException::class.java) {
            OfflineRender.LocalClick("#send,.another","收到")
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineRender.LocalClick("send"," ".repeat(10))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OfflineRender.LocalClick("send","字".repeat(161))
        }
    }
    @Test fun probeRequiresAChangeAndQuotesTextAsData() {
        val click = OfflineRender.LocalClick("local-button","true\"); test()")
        assertTrue(click.script().contains("document.getElementById"))
        assertTrue(click.script().contains("return 'already'"))
        assertTrue(click.script().contains("e.click()"))
        assertTrue(click.assertion().contains("innerText.includes"))
        assertTrue(click.assertion().contains("\\\""))
    }
}
