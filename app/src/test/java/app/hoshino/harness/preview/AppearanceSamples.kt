package app.hoshino.harness.preview

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import app.hoshino.harness.R
import app.hoshino.harness.ui.tools.TweaksScreen
import app.hoshino.harness.ui.settings.AppearanceScreen
import app.hoshino.harness.ui.AppViewModel
import app.hoshino.harness.ui.phone.VirtualScreenPage
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import androidx.compose.runtime.collectAsState
import org.junit.Assert.assertEquals

internal fun UiPreviewScreenshots.tweaks(dark: Boolean) {
    theme(dark)
    page(dark) { TweaksScreen({}, {}) }
    shot("10-tweaks-tabs", dark)
    compose.onNodeWithText("系统调节").performClick(); settle(300)
    runCatching { compose.onNodeWithText("冻结方式").performScrollTo() }
    settle(300); shot("10b-tweaks-freeze-mode", dark)
}

internal fun UiPreviewScreenshots.appearance(dark: Boolean) {
    theme(dark)
    page(dark) { AppearanceScreen(androidx.lifecycle.viewmodel.compose.viewModel<AppViewModel>(), {}) }
    shot("11-settings-appearance", dark)
    if (previewStyle != ThemeStyle.Glass) return
    // Move the thumb along the actual appearance slider, not a standalone optical demo.
    val slider = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress), useUnmergedTree = true)[0]
    compose.mainClock.autoAdvance = false
    try {
        slider.performTouchInput { down(Offset(width * .41f, centerY)); moveTo(Offset(width * .59f, centerY), delayMillis = 70L) }
        compose.mainClock.advanceTimeBy(240)
        compose.waitForIdle()
        shot("11c-settings-thumb-held", dark)
        slider.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        shot("11d-settings-thumb-released", dark)
    } finally {
        compose.mainClock.autoAdvance = true
    }
}

internal fun UiPreviewScreenshots.scenarioAppearanceStyleSwitchAndRestore() {
    theme(false)
    val prefs = app.getSharedPreferences("hoshino-ui", Context.MODE_PRIVATE)
    prefs.edit().putString("themeStyle", "original").putFloat("bodyScale", 1.12f).commit()
    lateinit var state: AppViewModel
    compose.setContent {
        state = androidx.lifecycle.viewmodel.compose.viewModel<AppViewModel>()
        val live = state.prefs.collectAsState().value
        HoshinoTheme(mode = live.themeMode, bodyScale = live.bodyScale, style = live.themeStyle, motion = live.motion) {
            AppearanceScreen(state, {})
        }
    }
    settle(200)
    compose.onNodeWithText(app.getString(R.string.appearance_style_glass)).performClick()
    settle(300)
    assertEquals(ThemeStyle.Glass, state.prefs.value.themeStyle)
    assertEquals(ThemeStyle.Glass, AppViewModel().prefs.value.themeStyle)
    assertEquals(ThemeMode.Light, state.prefs.value.themeMode)
    assertEquals(1.12f, state.prefs.value.bodyScale, .001f)
    shot("11b-selected-glass", false)
    compose.onNodeWithText(app.getString(R.string.appearance_style_original)).performClick()
    settle(300)
    assertEquals(ThemeStyle.Original, state.prefs.value.themeStyle)
    assertEquals(ThemeStyle.Original, AppViewModel().prefs.value.themeStyle)
}

internal fun UiPreviewScreenshots.virtualScreen(dark: Boolean) {
    theme(dark)
    page(dark) { VirtualScreenPage({}) }
    shot("12-virtual-screen-page", dark)
}
