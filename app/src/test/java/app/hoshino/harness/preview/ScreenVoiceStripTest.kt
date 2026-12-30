package app.hoshino.harness.preview

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.hoshino.harness.ui.phone.ScreenVoiceStrip
import app.hoshino.harness.ui.theme.*
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.io.File
import androidx.compose.material3.Surface
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application=PreviewApplication::class,sdk=[36],qualifiers="w360dp-h740dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenVoiceStripTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    private fun inspect(name:String) {
        ui.waitForIdle()
        val out=System.getProperty("hoshino.previewOut")?.let { File(it,"voice").apply { mkdirs() } } ?: return
        System.setProperty("roborazzi.test.record","true")
        captureScreenRoboImage(File(out,name+".png").path)
    }
    @Test fun actionSwitchAndCancelAreReachable() {
        var listening by mutableStateOf(false)
        var current by mutableIntStateOf(1)
        var cancel=0
        ui.setContent {
            HoshinoTheme(mode=ThemeMode.Dark,motion=MotionLevel.Off) {
                Surface(color=HoshinoTheme.colors.bg) { Column {
                    ScreenVoiceStrip(if(listening)"正在听，停顿后执行" else "试说「向上滑动」", listening,listening,.45f,current,setOf(1,2,3),
                        { listening=!listening },{ cancel++;listening=false },{ current=it },{})
                } }
            }
        }
        ui.onNodeWithText("屏 2").assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithText("屏 2 · 本地识别").assertIsDisplayed()
        inspect("01-switch")
        ui.onNodeWithTag("offline-voice-action").assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithText("正在听，停顿后执行").assertIsDisplayed()
        ui.onNodeWithText("屏 3").assertDoesNotExist()
        inspect("02-recording")
        ui.onNodeWithTag("offline-voice-cancel").assertIsDisplayed().performTouchInput { click() }
        ui.waitForIdle()
        assertFalse(listening);assertEquals(1,cancel);assertEquals(2,current)
    }
}
