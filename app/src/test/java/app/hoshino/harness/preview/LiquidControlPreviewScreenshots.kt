package app.hoshino.harness.preview

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.hoshino.harness.ui.theme.HoshinoTheme
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import app.hoshino.harness.ui.theme.hoshinoBackdrop
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-420dpi")
class LiquidControlPreviewScreenshots {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    internal val out = File(System.getProperty("hoshino.previewOut") ?: "build/outputs/ui-previews").apply { mkdirs() }

    @Before fun enableCapture() { System.setProperty("roborazzi.test.record", "true") }

    @Test fun buttonsAndFieldsWhite() = buttons(ThemeMode.Light, "white")
    @Test fun buttonsAndFieldsBlack() = buttons(ThemeMode.Dark, "black")
    @Test fun selectorsWhite() = selectors(ThemeMode.Light, "white")
    @Test fun selectorsBlack() = selectors(ThemeMode.Dark, "black")

    internal fun render(mode: ThemeMode, motion: MotionLevel = MotionLevel.Off, style: ThemeStyle = ThemeStyle.Glass, content: @Composable () -> Unit) {
        compose.setContent {
            HoshinoTheme(mode = mode, style = style, motion = motion) {
                Box(Modifier.fillMaxSize().hoshinoBackdrop(), contentAlignment = Alignment.Center) {
                    content()
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun tabSpringFrames() = scenarioTabSpringFrames()

    @Test fun verticalPointerCancellationDoesNotSwitchTabs() = scenarioVerticalPointerCancellationDoesNotSwitchTabs()

    @Test fun switchTapAndHorizontalFlickDoNotDoubleToggle() = scenarioSwitchTapAndHorizontalFlickDoNotDoubleToggle()

    @Test fun sliderRetainsBothEndpointsAndNativeSteps() = scenarioSliderRetainsBothEndpointsAndNativeSteps()

    @Test fun rtlDirectionsAndDisabledControlKeepNativeMeaning() = scenarioRtlDirectionsAndDisabledControlKeepNativeMeaning()

    @Test fun settingsCardUsesItsOwnOriginAndReturnsOnBackAndClose() = scenarioSettingsCardUsesItsOwnOriginAndReturnsOnBackAndClose()

    @Test fun plainNativeSortMenuReleasesTheNextTap() = scenarioPlainNativeSortMenuReleasesTheNextTap()

    @Test fun pluginInstallMenuDarkHasNoOpticalHost() {
        checkPluginInstallMenu(ThemeMode.Dark, "night")
    }

    @Test fun pluginInstallMenuLightUsesTheSameNativeRoute() {
        checkPluginInstallMenu(ThemeMode.Light, "day")
    }

    @Test fun composerGlassAttachmentFollowsPlusOnBlack() = checkComposerAttachment(ThemeMode.Dark)
    @Test fun composerGlassAttachmentFollowsPlusOnWhite() = checkComposerAttachment(ThemeMode.Light)

    @Test fun composerMenuRemeasuresAcrossASyntheticKeyboardInset() =
        checkComposerAttachment(ThemeMode.Light, reflow = true)

    @Test fun reduceMotionAndRtlKeepTheNativeMenuOpenAndUsable() = scenarioReduceMotionAndRtlKeepTheNativeMenuOpenAndUsable()

    @Test fun originalStyleKeepsTheStockPopupRoute() = scenarioOriginalStyleKeepsTheStockPopupRoute()

    @Test fun sliderAndSwitchMotionPreview() = scenarioSliderAndSwitchMotionPreview()
}
