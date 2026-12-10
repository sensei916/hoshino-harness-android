package app.hoshino.harness.preview

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.dp
import app.hoshino.harness.appearance.LiquidSurface
import app.hoshino.harness.ui.chat.excludePipPicture
import app.hoshino.harness.ui.phone.VirtualChromeGroup
import app.hoshino.harness.ui.theme.HoshinoShapes
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import app.hoshino.harness.ui.theme.chromeGlass
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** No display service or permission flow exists in this fixture; the viewport is authored flat color. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-420dpi")
class VirtualChromeNativeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun sharedGlassLeavesTheViewportAndOneTapAlone() {
        val style = mutableStateOf(ThemeStyle.Original)
        var taps = 0
        compose.setContent {
            HoshinoTheme(mode = ThemeMode.Dark, style = style.value) {
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.TopCenter) {
                    Column(Modifier.fillMaxWidth().padding(24.dp)) {
                        Box(Modifier.fillMaxWidth().height(260.dp).background(Color(0xff171719))) {
                            Box(Modifier.fillMaxSize().padding(start = 4.dp, end = 4.dp, top = 44.dp, bottom = 8.dp)
                                .background(Color(0xff30435a)), contentAlignment = Alignment.Center) {
                                Text("测试画面 · 无屏幕采样", color = Color.White)
                            }
                            if (HoshinoTheme.allowsLiquid(LiquidSurface.VirtualControlChrome)) {
                                Spacer(Modifier.matchParentSize().excludePipPicture()
                                    .chromeGlass(LiquidSurface.VirtualControlChrome, HoshinoShapes.pip))
                            }
                        }
                        VirtualChromeGroup(Modifier.fillMaxWidth(), HoshinoShapes.pill, verticalInset = 4.dp) {
                            Row(Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text("返回", color = Color.White)
                                Spacer(Modifier.weight(1f))
                                Text("打开画面", Modifier.clickable { taps++ }.padding(8.dp), color = Color.White)
                            }
                        }
                    }
                }
            }
        }
        System.setProperty("roborazzi.test.record", "true")
        val out = System.getProperty("hoshino.previewOut")?.let(::File)
        fun shot(name: String) { if (out != null) compose.onRoot().captureRoboImage(File(out, "$name.png").path) }
        shot("virtual-isolated-original")
        compose.runOnIdle { style.value = ThemeStyle.Glass }
        compose.waitForIdle()
        shot("virtual-isolated-glass")
        compose.onNodeWithText("打开画面").performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, taps) }
    }
}
