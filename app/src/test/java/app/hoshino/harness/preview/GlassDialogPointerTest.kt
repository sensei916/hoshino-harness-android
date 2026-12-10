package app.hoshino.harness.preview

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.dp
import app.hoshino.harness.appearance.GlassAim
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HDialog
import app.hoshino.harness.ui.components.GlassDialogExit
import app.hoshino.harness.ui.components.GlassMenuFlightHost
import app.hoshino.harness.ui.components.LocalGlassDialogExit
import app.hoshino.harness.ui.components.HSheet
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import app.hoshino.harness.ui.theme.rememberGlassLightReceiver
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-420dpi")
class GlassDialogPointerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun plainNativeDialogAcceptsTouchWithoutOptics() = checkPane(false)
    @Test fun plainNativeSheetAcceptsTouchWithoutOptics() = checkPane(true)

    @Test fun dismissalReleasesTheWindowAndLeavesNoOpticalLayer() {
        val open = mutableStateOf(false)
        var host: GlassDialogExit? = null
        var otherTaps = 0
        compose.setContent {
            HoshinoTheme(mode = ThemeMode.Light, style = ThemeStyle.Glass, motion = MotionLevel.Standard) {
                GlassMenuFlightHost {
                    val dismiss = LocalGlassDialogExit.current
                    SideEffect { host = dismiss }
                    androidx.compose.foundation.layout.Column {
                        HButton("打开选项", { open.value = true })
                        HButton("其他动作", { otherTaps++ }, modifier = Modifier.testTag("below"))
                        if (open.value) HDialog("选项", { open.value = false }, onConfirm = { open.value = false }) {
                            androidx.compose.material3.Text("仅属于对话框")
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("打开选项").performClick()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        fun frames(n: Int) = repeat(n) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
        try {
            compose.onNodeWithText("取消").performClick()
            frames(2)
            compose.onNodeWithText("仅属于对话框").assertDoesNotExist()
            compose.runOnIdle { assertNull(host) }
            // Real touch, not a semantics click: the ordinary window must release its input.
            compose.onNodeWithTag("below").performTouchInput { click(center) }
            compose.runOnIdle { assertEquals(1, otherTaps) }
            compose.onNodeWithText("打开选项").performClick()
            frames(2)
            compose.runOnIdle { assertNull(host) }
        } finally { compose.mainClock.autoAdvance = true }
    }

    private fun checkPane(sheet: Boolean) {
        val show = mutableStateOf(true)
        var dialogView: View? = null
        var read: (() -> GlassAim)? = null
        var taps = 0
        compose.setContent {
            HoshinoTheme(mode = if (sheet) ThemeMode.Dark else ThemeMode.Light,
                style = ThemeStyle.Glass, motion = MotionLevel.Standard) {
                Box(Modifier.fillMaxSize()) {
                    val body: @androidx.compose.runtime.Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
                        val view = LocalView.current
                        val aim = rememberGlassLightReceiver()
                        SideEffect { dialogView = view; read = { aim.aimAt(0f, 0f) } }
                        HButton("预览", { taps++ }, modifier = Modifier.size(120.dp, 48.dp)
                            .then(aim.modifier).testTag("dialog-button"))
                    }
                    if (show.value) {
                        if (sheet) HSheet(onDismiss = { show.value = false }, title = "玻璃面板", content = body)
                        else HDialog(title = "玻璃选项", onDismiss = { show.value = false }, onConfirm = {}, content = body)
                    }
                }
            }
        }
        val button = compose.onNodeWithTag("dialog-button")
        val rect = button.fetchSemanticsNode().boundsInWindow
        val x = rect.left + .38f * rect.width
        val y = rect.center.y
        compose.mainClock.autoAdvance = false
        try {
            val down = SystemClock.uptimeMillis()
            fun send(action: Int) = compose.runOnIdle {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { dialogView!!.rootView.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            compose.runOnIdle { assertNotSame(compose.activity.window.decorView, dialogView!!.rootView) }
            send(MotionEvent.ACTION_DOWN)
            repeat(20) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
            compose.runOnIdle { assertEquals("reading panels have no optical light receiver", GlassAim.Rest, read!!()) }
            send(MotionEvent.ACTION_UP)
            repeat(70) { compose.mainClock.advanceTimeBy(16); compose.waitForIdle() }
            compose.runOnIdle { assertEquals(1, taps); assertEquals(GlassAim.Rest, read!!()) }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }
}
