package app.hoshino.harness.preview

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assert
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.ui.settings.KernelScreen
import app.hoshino.harness.ui.settings.SettingsHomeScreen
import app.hoshino.harness.ui.ConfigViewModel
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import androidx.compose.runtime.mutableStateOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import com.github.takahirom.roborazzi.captureScreenRoboImage
import app.hoshino.harness.core.ModelInfo
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.Provider
import app.hoshino.harness.core.ProviderProtocol
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.ui.chat.ModelPickerSheet
import app.hoshino.harness.ui.chat.ReasoningSlider
import dev.hoshino.bridge.KernelStartLevel
import dev.hoshino.bridge.StartupReport
import dev.hoshino.bridge.StartupTimeline
import java.io.File

internal fun UiPreviewScreenshots.kernel(dark: Boolean) {
    theme(dark)
    val start = System.currentTimeMillis() - 60_000
    val tl = StartupTimeline(start, KernelStartLevel.Fast).apply {
        var t = start
        for ((stage, ms) in listOf("rootfs" to 38L, "cleanup" to 12L, "spawned" to 64L, "node" to 210L, "preload" to 180L, "ready" to 520L, "connected" to 46L, "synced" to 90L)) { t += ms; mark(stage, t) }
        compileCache = "on"; outcome = "ready"
    }
    StartupReport.write(File(app.filesDir, "hoshino/runtime"), tl)
    val previous = Hoshino.client
    Hoshino.client = DshHarnessClient(app)
    try {
        val vm = compose.runOnUiThread { androidx.lifecycle.ViewModelProvider(compose.activity)[ConfigViewModel::class.java] }
        page(dark) { KernelScreen(vm, {}) }
        shot("05-kernel-startup", dark)
    } finally { Hoshino.client = previous }
}

internal fun UiPreviewScreenshots.modelPicker(dark: Boolean, lens: Boolean = false) {
    theme(dark)
    fun m(id: String, name: String, ctx: Int, reasoning: Boolean = true) = ModelInfo(id, name, ctx, 32_000, vision = true, reasoning = reasoning, defaultEffort = ReasoningEffort.Medium)
    val providers = listOf(
        Provider("anthropic", "Anthropic", "anthropic", ProviderProtocol.Anthropic, "https://api.anthropic.com", "sk-***", emptyList(), true,
            listOf(m("claude-sonnet-4-5", "Claude Sonnet 4.5", 200_000), m("claude-haiku-4-5", "Claude Haiku 4.5", 200_000))),
        Provider("deepseek", "DeepSeek", "deepseek", ProviderProtocol.OpenAICompatible, "https://api.deepseek.com", "sk-***", emptyList(), true,
            listOf(m("deepseek-chat", "DeepSeek V3.2", 128_000, reasoning = false), m("deepseek-reasoner", "DeepSeek R1", 128_000))),
    )
    val effort = mutableStateOf(ReasoningEffort.Medium)
    page(dark) {
        ModelPickerSheet(providers, ModelRef("anthropic", "claude-sonnet-4-5"), effort.value,
            {}, { effort.value = it }, {}, {})
    }
    settle(500)
    val palette = if(dark) "dark" else "light"
    if (!lens) {
        captureScreenRoboImage(File(out, "07-model-picker-$palette.png").path)
        return
    }
    val snapshots = System.getProperty("hoshino.previewOut") != null
    val control = compose.onNodeWithContentDescription("推理等级")
    val bounds = control.fetchSemanticsNode().boundsInRoot
    fun render(n: Int, label: String) {
        if (snapshots) captureScreenRoboImage(File(out, "reasoning-$palette-%02d-$label.png".format(n)).path)
    }
    compose.mainClock.autoAdvance = false
    try {
        render(0, "rest")
        control.performTouchInput { down(Offset(width * .337f, height * .47f)) }
        for (i in 1..4) {
            compose.mainClock.advanceTimeBy(48)
            compose.waitForIdle()
            render(i, if (i==4) "pressed" else "expanding")
        }
        for ((j,x) in listOf(.401f,.471f,.537f,.619f).withIndex()) {
            control.performTouchInput { moveTo(Offset(width*x, height*.47f), delayMillis = 48) }
            compose.mainClock.advanceTimeBy(64)
            compose.waitForIdle()
            render(5+j, "drag")
        }
        control.performTouchInput { up() }
        for ((j,ms) in listOf(40L,48L,80L,430L).withIndex()) {
            compose.mainClock.advanceTimeBy(ms)
            compose.waitForIdle()
            render(9+j, if (j==3) "released" else "retracting")
        }
        compose.mainClock.advanceTimeBy(320)
        compose.waitForIdle()
        render(13, "idle")
        compose.runOnIdle { assertEquals(ReasoningEffort.XHigh, effort.value) }
        // The same slider remains the semantically exposed control after release.
        assertEquals(bounds.width, control.fetchSemanticsNode().boundsInRoot.width, .01f)
    } finally { compose.mainClock.autoAdvance = true }
}

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
internal fun UiPreviewScreenshots.scenarioOriginalReasoningRetainsKeyboardAndDisabledSemantics() {
    val value = mutableStateOf(ReasoningEffort.Medium)
    val enabled = mutableStateOf(true)
    compose.setContent {
        HoshinoTheme(mode = ThemeMode.Light, style = ThemeStyle.Original) {
            Box(Modifier.fillMaxSize()) {
                ReasoningSlider(value.value, { value.value = it }, enabled = enabled.value)
            }
        }
    }
    compose.waitForIdle()
    val track = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus), useUnmergedTree = true).onFirst()
    track.performSemanticsAction(SemanticsActions.RequestFocus)
    track.performKeyInput { pressKey(Key.DirectionRight) }
    compose.runOnIdle { assertEquals(ReasoningEffort.High, value.value) }
    track.performKeyInput { pressKey(Key.DirectionLeft) }
    compose.runOnIdle { assertEquals(ReasoningEffort.Medium, value.value); enabled.value = false }
    val passive = compose.onNodeWithContentDescription("推理等级")
    passive.assertIsNotEnabled()
    passive.assert(SemanticsMatcher.keyNotDefined(SemanticsActions.SetProgress))
    passive.performTouchInput { down(Offset(width*.76f, height*.46f)); up() }
    compose.runOnIdle { assertEquals(ReasoningEffort.Medium, value.value) }
}

internal fun UiPreviewScreenshots.settingsSwitchLens(dark: Boolean) {
    theme(dark)
    val vm = ConfigViewModel()
    // This gesture is specific to the actual Glass switch; do not use the default preview skin.
    page(dark, style=ThemeStyle.Glass) { SettingsHomeScreen(vm, {}, {}) }
    val node = compose.onNodeWithContentDescription("开机与更新后预热", useUnmergedTree = true)
    node.performScrollTo()
    compose.waitForIdle()
    val before = node.fetchSemanticsNode().config[SemanticsProperties.ToggleableState]
    val photos = System.getProperty("hoshino.previewOut") != null
    fun frame(n: Int, label: String) {
        if (photos) shot("settings-switch-%02d-$label".format(n),dark)
    }
    compose.mainClock.autoAdvance = false
    try {
        frame(0,"rest-glass")
        node.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(272)
        compose.waitForIdle()
        frame(1,"held")
        val toRight = before == ToggleableState.Off
        node.performTouchInput {
            // A real drag has an initial slop-crossing move and subsequent drag samples.
            val end = width * (if (toRight) .91f else .09f)
            for (step in 1..8) moveTo(Offset(centerX + (end - centerX) * step / 8f, centerY), delayMillis = 20L)
        }
        compose.mainClock.advanceTimeBy(168)
        compose.waitForIdle()
        frame(2,"drag")
        node.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(620)
        compose.waitForIdle()
        frame(3,"settled")
        assertTrue("The actual switch toggled once after the optical effect.", node.fetchSemanticsNode().config[SemanticsProperties.ToggleableState] != before)
    } finally { compose.mainClock.autoAdvance = true }
}
