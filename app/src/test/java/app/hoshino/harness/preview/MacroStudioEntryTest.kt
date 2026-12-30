package app.hoshino.harness.preview

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import app.hoshino.harness.ui.theme.*
import app.hoshino.harness.ui.workbench.MacroStudioScreen
import app.hoshino.harness.workbench.MacroStore
import com.github.takahirom.roborazzi.captureScreenRoboImage
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application=PreviewApplication::class,sdk=[36],qualifiers="w393dp-h852dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MacroStudioEntryTest {
    @get:Rule val ui=createAndroidComposeRule<ComponentActivity>()
    private fun tap(tag:String) {
        ui.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().performTouchInput { click() }
        ui.waitForIdle()
    }
    private fun enter(tag:String,value:String) {
        ui.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag))).performScrollTo().performTextReplacement(value)
        ui.waitForIdle()
    }
    private fun capture(name:String) {
        ui.waitForIdle()
        val out=System.getProperty("hoshino.previewOut")?.let { File(it,"macro").apply { mkdirs() } } ?: return
        System.setProperty("roborazzi.test.record","true")
        captureScreenRoboImage(File(out,name+".png").path)
    }
    @Test fun createAssertBranchAndSave() {
        ui.setContent { HoshinoTheme(mode=ThemeMode.Dark,motion=MotionLevel.Off){ MacroStudioScreen{} } }
        tap("macro-new")
        enter("macro-name","打开日程看工作安排")
        ui.onNodeWithText("屏 2").performScrollTo().performTouchInput { click() }
        enter("macro-action-value","日历")
        capture("01-start")
        tap("macro-add-1")
        enter("macro-condition-s2","月")
        tap("macro-add-2")
        enter("macro-condition-s3","日程")
        tap("macro-add-0")
        ui.onNodeWithTag("macro-block-s3").performScrollTo()
        capture("02-branch")
        ui.onAllNodes(hasSetTextAction() and hasAnyAncestor(hasTestTag("macro-action-value")))[1]
            .performScrollTo().performTextReplacement("日程")
        ui.onNodeWithText("开始充电").performScrollTo().performTouchInput{ click() }
        capture("03-trigger")
        tap("macro-save")
        ui.waitUntil(8000){ui.onAllNodesWithTag("macro-new").fetchSemanticsNodes().size==1}
        ui.onNodeWithText("打开日程看工作安排").performScrollTo().assertIsDisplayed()
        capture("04-saved")
        val item=MacroStore.of(ui.activity).all().single { it.definition.name=="打开日程看工作安排" }
        assertFalse(item.rule.enabled);assertEquals(2,item.definition.lane)
        assertEquals(4,item.definition.blocks.size)
        assertTrue(item.definition.blocks[2].branch)
        ui.onNodeWithText("编辑").performScrollTo().performTouchInput { click() }
        ui.onNodeWithTag("macro-condition-s3").performScrollTo().assertIsDisplayed()
    }
}
