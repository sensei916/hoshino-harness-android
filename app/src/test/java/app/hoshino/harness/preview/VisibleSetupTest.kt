package app.hoshino.harness.preview

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.hoshino.harness.phone.PhoneConsent
import app.hoshino.harness.ui.settings.PhoneSetupScreen
import app.hoshino.harness.ui.theme.HoshinoTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = PreviewApplication::class, sdk = [36], qualifiers = "w411dp-h914dp-port-420dpi")
class VisibleSetupTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun optInAndRevokeAreIndependentOfAndroidPermissions() {
        val prefs = PhoneConsent.of(ui.activity)
        val original = prefs.state.value
        assertFalse(original.visibleControl)
        ui.setContent { HoshinoTheme { PhoneSetupScreen {} } }
        ui.onNodeWithText("允许可见虚拟屏请求").performScrollTo().performClick()
        ui.runOnIdle { assertEquals(original.copy(confirmed=true, visibleControl=true),prefs.state.value) }
        ui.onNodeWithText("撤销可见虚拟屏请求").performScrollTo().performClick()
        ui.runOnIdle { assertEquals(original.copy(confirmed=true),prefs.state.value) }
    }
}
