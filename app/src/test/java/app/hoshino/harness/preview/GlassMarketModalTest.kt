package app.hoshino.harness.preview

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.hoshino.harness.ui.components.GlassDialogExit
import app.hoshino.harness.ui.components.GlassMenuFlightHost
import app.hoshino.harness.ui.components.LocalGlassDialogExit
import app.hoshino.harness.ui.extensions.MarketCard
import app.hoshino.harness.ui.extensions.MarketDiscoverContent
import app.hoshino.harness.ui.extensions.MarketInstallDialog
import app.hoshino.harness.ui.extensions.MarketSource
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-420dpi")
class GlassMarketModalTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun installConfirmationLight() = verifyAndCapture(false)
    @Test fun installConfirmationDark() = verifyAndCapture(true)

    private fun verifyAndCapture(dark: Boolean) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        System.setProperty("roborazzi.test.record", "true")
        val out = System.getProperty("hoshino.previewOut")?.let { File(it).also(File::mkdirs) }
        val displayMode = if (dark) "dark" else "light"
        val open = mutableStateOf<MarketCard?>(null)
        val source = MarketSource("https://catalog.invalid/index.json", "示例插件源", 3, null, true)
        val cards = listOf(
            MarketCard("demo-kanban", "看板", "用卡片整理工作流、标记当前任务。", "", "Demo Studio",
                "workflow", "1.2.0", true, "available", null),
            MarketCard("demo-notes", "随手记", "把常用笔记放在工作台。", "", "Demo Studio",
                "tools", "1.1.0", true, "installed", "1.1.0"),
            MarketCard("demo-terms", "术语词典", "为工作区维护一份术语表。", "", "Demo Studio",
                "tools", "1.0.0", true, "installed", "1.0.0"),
        )
        var host: GlassDialogExit? = null
        var installed = 0
        var dismissed = 0
        compose.setContent {
            HoshinoTheme(mode = if (dark) ThemeMode.Dark else ThemeMode.Light,
                style = ThemeStyle.Glass, motion = MotionLevel.Standard) {
                GlassMenuFlightHost {
                    val controller = LocalGlassDialogExit.current
                    SideEffect { host = controller }
                    Column(Modifier.fillMaxSize().hoshinoBackdrop().statusBarsPadding()) {
                        MarketDiscoverContent(listOf(source), source.url, "", "", "popular", null,
                            cards, false, null, emptyMap(), false, onAction = { open.value = it })
                    }
                    open.value?.let { card ->
                        MarketInstallDialog(card, onDismiss = { dismissed++; open.value = null },
                            onConfirm = { installed++; open.value = null })
                    }
                }
            }
        }
        val get = compose.onNodeWithContentDescription("获取 看板")
        val dialog = compose.onNodeWithText("安装「看板」？")
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        fun record(i: Int) {
            compose.mainClock.advanceTimeBy(16)
            compose.waitForIdle()
            if (out != null) captureScreenRoboImage(File(out, "market-modal-$displayMode-%02d.png".format(i)).path)
        }
        try {
            record(0)
            get.assertIsDisplayed().performClick()
            (1..44).forEach(::record)
            dialog.assertIsDisplayed()
            compose.onNodeWithText("取消").performClick()
            var sampledExit = false
            (45..64).forEach {
                record(it)
                if (compose.runOnIdle { (host?.frame()?.alpha ?: 0f) in .001f..0.99f }) sampledExit = true
            }
            dialog.assertDoesNotExist()
            get.assertIsDisplayed()
            compose.runOnIdle {
                assertFalse("a reading modal does not acquire an optical exit layer", sampledExit)
                assertEquals(1, dismissed)
                assertEquals(0, installed)
                assertNull(host?.frame())
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }
}
