package app.hoshino.harness.preview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.AppearanceMotionPreview
import app.hoshino.harness.ui.components.BtnStyle
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HSettingsSlider
import app.hoshino.harness.ui.components.HSettingsSwitch
import app.hoshino.harness.ui.components.HTextField
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import java.io.File

internal fun LiquidControlPreviewScreenshots.scenarioTabSpringFrames() {
    val chosen = mutableStateOf("全部")
    render(ThemeMode.Dark, MotionLevel.Standard) {
        Column(Modifier.widthIn(max = 372.dp).fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("选中片 · 弹簧吸附", color = HoshinoTheme.colors.text, style = HoshinoTheme.type.headline)
            Segmented(listOf("全部", "会话", "文件"), chosen.value, { it }, { chosen.value = it }, liquidSelection = true)
        }
    }
    val hasOutput = System.getProperty("hoshino.previewOut") != null
    compose.mainClock.autoAdvance = false
    try {
        if (hasOutput) compose.onRoot().captureRoboImage(File(out, "liquid-motion-00.png").path)
        compose.runOnIdle { chosen.value = "文件" }
        val steps = if (hasOutput) List(34) { 16L } else listOf(96L, 144L, 320L)
        steps.forEachIndexed { index, ms ->
            compose.mainClock.advanceTimeBy(ms)
            compose.waitForIdle()
            if (hasOutput) {
                val frame = (index + 1).toString().padStart(2, '0')
                compose.onRoot().captureRoboImage(File(out, "liquid-motion-$frame.png").path)
            }
        }
        compose.runOnIdle { assertEquals("文件", chosen.value) }
    } finally { compose.mainClock.autoAdvance = true }
}

internal fun LiquidControlPreviewScreenshots.scenarioVerticalPointerCancellationDoesNotSwitchTabs() {
    val chosen = mutableStateOf("全部")
    val count = mutableStateOf(0)
    render(ThemeMode.Dark, MotionLevel.Standard) {
        Segmented(listOf("全部", "会话", "文件"), chosen.value, { it }, {
            chosen.value = it
            count.value++
        }, Modifier.widthIn(max = 360.dp).fillMaxWidth())
    }
    compose.onNodeWithText("会话").performTouchInput {
        down(center)
        moveBy(Offset(0f, 196f))
        up()
    }
    compose.runOnIdle {
        assertEquals("全部", chosen.value)
        assertEquals(0, count.value)
    }
    compose.onNodeWithText("文件").performClick()
    compose.runOnIdle {
        assertEquals("文件", chosen.value)
        assertEquals(1, count.value)
    }
}

internal fun LiquidControlPreviewScreenshots.buttons(mode: ThemeMode, name: String) {
    val count = mutableStateOf(0)
    render(mode) {
        val c = HoshinoTheme.colors
        val input = remember { mutableStateOf("把想法写在这里") }
        Column(Modifier.widthIn(max = 372.dp).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("按钮与输入", color = c.text, style = HoshinoTheme.type.headline)
            HTextField(value = input.value, onValueChange = { input.value = it }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HButton("继续", { count.value++ }, style = BtnStyle.Primary)
                HButton("稍后", {}, style = BtnStyle.Secondary)
                HButton("不可用", {}, enabled = false)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HButton("发送", {}, style = BtnStyle.Accent)
                HButton("停止", {}, style = BtnStyle.DangerSoft)
            }
        }
    }
    compose.onNodeWithText("继续").assertIsDisplayed()
    compose.onRoot().captureRoboImage(File(out, "liquid-01-buttons-$name.png").path)
    compose.onNode(hasSetTextAction()).performTextReplacement("保留原生输入")
    compose.onNodeWithText("保留原生输入").assertIsDisplayed()
    compose.onNodeWithText("继续").performClick()
    compose.runOnIdle { assertEquals(1, count.value) }
}

internal fun LiquidControlPreviewScreenshots.scenarioSwitchTapAndHorizontalFlickDoNotDoubleToggle() {
    val checked = mutableStateOf(false)
    var toggles = 0
    render(ThemeMode.Light, MotionLevel.Standard) {
        Box(Modifier.testTag("switch")) { HSettingsSwitch(checked.value, { checked.value = it; toggles++ }) }
    }
    val node = compose.onNodeWithTag("switch")
    node.performTouchInput { click(center) }
    compose.runOnIdle { assertEquals(true, checked.value); assertEquals(1, toggles) }
    node.performTouchInput { swipe(centerRight - Offset(20f, 0f), centerLeft + Offset(10f, 0f), 180L) }
    compose.runOnIdle { assertEquals(false, checked.value); assertEquals(2, toggles) }
    node.performTouchInput { down(center); moveBy(Offset(0f, 160f)); up() }
    compose.runOnIdle { assertEquals(false, checked.value); assertEquals(2, toggles) }
    node.performTouchInput { down(center); moveBy(Offset(125f, 0f)); cancel() }
    compose.runOnIdle { assertEquals(false, checked.value); assertEquals(2, toggles) }
}

internal fun LiquidControlPreviewScreenshots.scenarioSliderRetainsBothEndpointsAndNativeSteps() {
    val value = mutableStateOf(.5f)
    render(ThemeMode.Dark, MotionLevel.Standard) {
        Box(Modifier.widthIn(max = 342.dp).fillMaxWidth().testTag("range")) {
            HSettingsSlider(value.value, { value.value = it }, 0f..1f, 3)
        }
    }
    val node = compose.onNodeWithTag("range")
    node.performTouchInput { click(centerLeft + Offset(3f, 0f)) }
    compose.runOnIdle { assertEquals(0f, value.value, .001f) }
    node.performTouchInput { swipe(centerLeft + Offset(4f, 0f), centerRight - Offset(4f, 0f), 300L) }
    compose.runOnIdle { assertEquals(1f, value.value, .001f) }
    node.performTouchInput { click(Offset(width * .31f, centerY)) }
    compose.runOnIdle { assertEquals(.25f, value.value, .001f) }
}

internal fun LiquidControlPreviewScreenshots.scenarioRtlDirectionsAndDisabledControlKeepNativeMeaning() {
    val enabled = mutableStateOf(true)
    val checked = mutableStateOf(false)
    val value = mutableStateOf(.5f)
    var toggles = 0
    render(ThemeMode.Dark, MotionLevel.Off) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Column(Modifier.widthIn(max = 342.dp).fillMaxWidth()) {
                Box(Modifier.testTag("rtl-switch")) {
                    HSettingsSwitch(checked.value, { checked.value = it; toggles++ }, enabled.value)
                }
                Box(Modifier.testTag("rtl-range")) { HSettingsSlider(value.value, { value.value = it }, 0f..1f, 3) }
            }
        }
    }
    val toggle = compose.onNodeWithTag("rtl-switch")
    val range = compose.onNodeWithTag("rtl-range")
    range.performTouchInput { click(centerLeft + Offset(4f, 0f)) }
    compose.runOnIdle { assertEquals(1f, value.value, .001f) }
    range.performTouchInput { click(centerRight - Offset(4f, 0f)) }
    compose.runOnIdle { assertEquals(0f, value.value, .001f) }
    toggle.performTouchInput { swipe(centerRight - Offset(14f, 0f), centerLeft + Offset(10f, 0f), 180L) }
    compose.runOnIdle { assertEquals(true, checked.value); assertEquals(1, toggles); enabled.value = false }
    compose.onNode(hasAnyAncestor(hasTestTag("rtl-switch")) and isNotEnabled(), useUnmergedTree = true).assertExists()
    toggle.performTouchInput { click(center) }
    toggle.performTouchInput { swipe(centerLeft + Offset(10f, 0f), centerRight - Offset(14f, 0f), 180L) }
    compose.runOnIdle { assertEquals(true, checked.value); assertEquals(1, toggles) }
}

internal fun LiquidControlPreviewScreenshots.scenarioSettingsCardUsesItsOwnOriginAndReturnsOnBackAndClose() {
    render(ThemeMode.Dark, MotionLevel.Standard) {
        AppearanceMotionPreview(Modifier.widthIn(max = 350.dp))
    }
    val hasOutput = System.getProperty("hoshino.previewOut") != null
    val trigger = compose.onNodeWithText("回弹")
    val dismiss = compose.onNodeWithContentDescription("关闭动效预览")
    fun capture(i: Int) {
        if (hasOutput) compose.onRoot().captureRoboImage(File(out, "anchor-motion-%02d.png".format(i)).path)
    }
    compose.mainClock.autoAdvance = false
    try {
        capture(0)
        trigger.performClick()
        repeat(28) { i ->
            compose.mainClock.advanceTimeBy(16)
            compose.waitForIdle()
            capture(i + 1)
        }
        dismiss.assertIsDisplayed()
        dismiss.performClick()
        repeat(28) { i ->
            compose.mainClock.advanceTimeBy(16)
            compose.waitForIdle()
            capture(i + 29)
        }
        dismiss.assertDoesNotExist()
        trigger.assertIsDisplayed()
        trigger.performClick()
        compose.mainClock.advanceTimeBy(64)
        val dispatcher = compose.activity.onBackPressedDispatcher
        compose.runOnIdle { dispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(800)
        compose.waitForIdle()
        dismiss.assertDoesNotExist()
        trigger.performClick()
        compose.mainClock.advanceTimeBy(800)
        dismiss.assertIsDisplayed()
    } finally { compose.mainClock.autoAdvance = true }
}
