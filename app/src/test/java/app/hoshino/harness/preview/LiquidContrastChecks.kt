package app.hoshino.harness.preview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.hoshino.harness.ui.components.HButton
import app.hoshino.harness.ui.components.HCheckbox
import app.hoshino.harness.ui.components.HDropdownMenu
import app.hoshino.harness.ui.components.HDropdownMenuItem
import app.hoshino.harness.ui.components.HSettingsSlider
import app.hoshino.harness.ui.components.HSettingsSwitch
import app.hoshino.harness.ui.components.HSlider
import app.hoshino.harness.ui.components.HSwitch
import app.hoshino.harness.ui.components.Segmented
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import java.io.File

internal fun LiquidControlPreviewScreenshots.scenarioSliderAndSwitchMotionPreview() {
    val checked = mutableStateOf(false)
    val value = mutableStateOf(.28f)
    render(ThemeMode.Dark, MotionLevel.Standard) {
        val c = HoshinoTheme.colors
        Column(Modifier.widthIn(max = 360.dp).fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text("玻璃开关", color = c.text, style = HoshinoTheme.type.headline)
                Box(Modifier.testTag("motion-switch")) { HSettingsSwitch(checked.value, { checked.value = it }) }
            }
            Text("玻璃滑动条", color = c.text, style = HoshinoTheme.type.headline)
            Box(Modifier.testTag("motion-range")) { HSettingsSlider(value.value, { value.value = it }, 0f..1f) }
        }
    }
    val hasOutput = System.getProperty("hoshino.previewOut") != null
    val slider = compose.onNodeWithTag("motion-range")
    val toggle = compose.onNodeWithTag("motion-switch")
    compose.mainClock.autoAdvance = false
    fun frame(i: Int) {
        compose.mainClock.advanceTimeBy(16)
        compose.waitForIdle()
        if (hasOutput) compose.onRoot().captureRoboImage(File(out, "track-motion-%02d.png".format(i)).path)
    }
    try {
        frame(0)
        toggle.performTouchInput { click(center) }
        for (i in 1..17) frame(i)
        slider.performTouchInput { down(Offset(width * .28f, centerY)) }
        for (i in 18..29) {
            slider.performTouchInput { moveTo(Offset(width * (.28f + (i - 17) * .045f), centerY), delayMillis = 16) }
            frame(i)
        }
        slider.performTouchInput { up() }
        for (i in 30..44) frame(i)
        compose.runOnIdle { assertTrue(value.value > .65f); assertTrue(checked.value) }
    } finally { compose.mainClock.autoAdvance = true }
}

internal fun LiquidControlPreviewScreenshots.selectors(mode: ThemeMode, name: String) {
    val chosen = mutableStateOf(false)
    render(mode) {
        val c = HoshinoTheme.colors
        val menu = remember { mutableStateOf(false) }
        val selected = remember { mutableStateOf("全部") }
        val checked = remember { mutableStateOf(true) }
        val value = remember { mutableStateOf(.62f) }
        Column(Modifier.widthIn(max = 372.dp).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("选择控件", color = c.text, style = HoshinoTheme.type.headline)
            Segmented(listOf("全部", "会话", "文件"), selected.value, { it }, { selected.value = it })
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                HSwitch(checked.value, { checked.value = it })
                HCheckbox(checked.value, { checked.value = it })
                Box(Modifier.size(1.dp))
            }
            HSlider(value.value, { value.value = it }, 0f..1f)
            Box {
                HButton("打开菜单", { menu.value = true })
                HDropdownMenu(menu.value, { menu.value = false }) {
                    HDropdownMenuItem(text = { Text("新建会话", color = c.text) }, onClick = { chosen.value = true; menu.value = false })
                    HDropdownMenuItem(text = { Text("查看设置", color = c.text) }, onClick = { menu.value = false })
                }
            }
        }
    }
    compose.onRoot().captureRoboImage(File(out, "liquid-02-selectors-$name.png").path)
    compose.onNodeWithText("打开菜单").performClick()
    compose.waitForIdle()
    compose.onNodeWithText("新建会话").assertIsDisplayed()
    captureScreenRoboImage(File(out, "liquid-02-open-menu-$name.png").path)
    compose.onNodeWithText("新建会话").performClick()
    compose.runOnIdle { assertEquals(true, chosen.value) }
}
