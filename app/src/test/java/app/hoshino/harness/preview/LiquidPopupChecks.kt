package app.hoshino.harness.preview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.extensions.PluginsScreen
import app.hoshino.harness.ui.components.GlassMenuFlight
import app.hoshino.harness.ui.components.GlassMenuFlightHost
import app.hoshino.harness.ui.components.GlassFlightDropdown
import app.hoshino.harness.ui.components.GlassFlightStaticLabel
import app.hoshino.harness.ui.components.LocalGlassMenuFlight
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HDropdownMenuItem
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import java.io.File

internal fun LiquidControlPreviewScreenshots.scenarioPlainNativeSortMenuReleasesTheNextTap() {
    val open = mutableStateOf(false)
    var otherTaps = 0
    var flight: GlassMenuFlight? = null
    val output = System.getProperty("hoshino.previewOut") != null
    render(ThemeMode.Dark, MotionLevel.Standard) {
        GlassMenuFlightHost {
            val host = LocalGlassMenuFlight.current
            SideEffect { flight = host }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 46.dp),
                    verticalArrangement = Arrangement.spacedBy(125.dp)) {
                    GlassFlightDropdown(open.value, { open.value = false },
                        anchor = { HButton("排序与筛选", { open.value = true }) }) {
                        HDropdownMenuItem(text = {
                            GlassFlightStaticLabel("按标题", HoshinoTheme.type.body, HoshinoTheme.colors.text)
                        }, onClick = { open.value = false })
                        HDropdownMenuItem(text = {
                            GlassFlightStaticLabel("按更新时间", HoshinoTheme.type.body, HoshinoTheme.colors.text)
                        }, onClick = { open.value = false })
                    }
                    HButton("下一次操作", { otherTaps++ })
                }
            }
        }
    }
    val trigger = compose.onNodeWithText("排序与筛选")
    val item = compose.onNodeWithText("按标题")
    val next = compose.onNodeWithText("下一次操作")
    compose.mainClock.autoAdvance = false
    fun frame(n: Int) {
        compose.mainClock.advanceTimeBy(16)
        compose.waitForIdle() // Let Android measure the separate popup window before the next virtual frame.
        if (output) captureScreenRoboImage(File(out, "menu-ink-%02d.png".format(n)).path)
    }
    try {
        trigger.performClick()
        for (i in 0..24) frame(i)
        item.assertIsDisplayed()
        compose.runOnIdle { assertEquals(null, flight?.pose) }
        item.performClick()
        for (i in 25..36) frame(i)
        item.assertDoesNotExist()
        compose.runOnIdle { assertEquals(null, flight?.pose) }
        next.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(1, otherTaps) }
        for (i in 37..50) frame(i)
        trigger.performClick()
        compose.mainClock.advanceTimeBy(520)
        item.assertIsDisplayed()
    } finally { compose.mainClock.autoAdvance = true }
}

internal fun LiquidControlPreviewScreenshots.checkPluginInstallMenu(mode: ThemeMode, name: String) {
    val vm = ConfigViewModel()
    var flight: GlassMenuFlight? = null
    val output = System.getProperty("hoshino.previewOut") != null
    render(mode, MotionLevel.Standard) {
        GlassMenuFlightHost {
            val host = LocalGlassMenuFlight.current
            SideEffect { flight = host }
            PluginsScreen(vm, onBack = {})
        }
    }
    val plus = compose.onNodeWithContentDescription("安装插件")
    val local = compose.onNodeWithText("本地链接")
    val importZip = compose.onNodeWithText("从本地 ZIP 导入")
    compose.mainClock.autoAdvance = false
    fun frame(n: Int) {
        compose.mainClock.advanceTimeBy(16)
        compose.waitForIdle() // Let Android measure the separate popup window before the next virtual frame.
        if (output) captureScreenRoboImage(File(out, "plugin-flight-$name-%02d.png".format(n)).path)
    }
    fun closeNativeMenu() {
        // Host tests have no system hit-testing between windows. Give the real popup
        // its Android window-level outside event instead of changing app state.
        compose.runOnIdle {
            val popup = android.view.inspector.WindowInspector.getGlobalWindowViews()
                .single { it.javaClass.simpleName == "PopupLayout" }
            val now = android.os.SystemClock.uptimeMillis()
            val event = android.view.MotionEvent.obtain(
                now, now, android.view.MotionEvent.ACTION_OUTSIDE, -1f, -1f, 0,
            )
            try { popup.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }
    try {
        plus.assertIsDisplayed().performClick()
        for (i in 0..26) frame(i)
        compose.runOnIdle { assertEquals(null, flight?.pose) }
        importZip.assertIsDisplayed()
        closeNativeMenu()
        for (i in 27..39) frame(i)
        importZip.assertDoesNotExist()
        plus.performClick()
        repeat(44) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
        local.assertIsDisplayed().assertIsEnabled()
        importZip.assertIsDisplayed().assertIsEnabled()
        closeNativeMenu()
        repeat(15) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
        importZip.assertDoesNotExist()
    } finally { compose.mainClock.autoAdvance = true }
}
