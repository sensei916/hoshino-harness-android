package app.hoshino.harness.ui

import app.hoshino.harness.core.ApprovalPolicy
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeMode
import app.hoshino.harness.ui.theme.ThemeStyle
import org.junit.Assert.assertEquals
import org.junit.Test

class UiPrefsStorageTest {
    @Test
    fun existingPreferencesKeepTheirModeAndTypographyButStartInOriginalStyle() {
        val prefs = UiPrefsStorage.decode(
            mapOf(
                "theme" to "Oled",
                "bodyScale" to 1.14f,
                "codeScale" to 0.87f,
                "language" to "English",
                "tier" to "ReadOnly",
                "approval" to "Dangerous",
                "motion" to "off",
            ),
        )

        assertEquals(ThemeStyle.Original, prefs.themeStyle)
        assertEquals(ThemeMode.Oled, prefs.themeMode)
        assertEquals(1.14f, prefs.bodyScale, 0f)
        assertEquals(0.87f, prefs.codeScale, 0f)
        assertEquals("English", prefs.language)
        assertEquals(PermissionTier.ReadOnly, prefs.defaultTier)
        assertEquals(ApprovalPolicy.Dangerous, prefs.approvalPolicy)
        assertEquals(MotionLevel.Off, prefs.motion)
    }

    @Test
    fun styleChangesPersistIndependentlyOfEveryBrightnessMode() {
        for (mode in ThemeMode.entries) {
            val before = UiPrefs(themeMode = mode, bodyScale = 1.2f, motion = MotionLevel.Subtle)
            val enabled = UiPrefsStorage.decode(UiPrefsStorage.encode(before.copy(themeStyle = ThemeStyle.Glass)))
            assertEquals(before.copy(themeStyle = ThemeStyle.Glass), enabled)
            val disabled = UiPrefsStorage.decode(UiPrefsStorage.encode(enabled.copy(themeStyle = ThemeStyle.Original)))
            assertEquals(before, disabled)
        }
    }

    @Test
    fun unknownOrMistypedStyleDoesNotResetOtherSettings() {
        val saved = UiPrefsStorage.encode(UiPrefs(themeMode = ThemeMode.Dark, bodyScale = 1.2f, codeScale = 1.3f))
        for (corruption in listOf("unsupported", true, 21)) {
            val decoded = UiPrefsStorage.decode(saved + ("themeStyle" to corruption))
            assertEquals(ThemeStyle.Original, decoded.themeStyle)
            assertEquals(ThemeMode.Dark, decoded.themeMode)
            assertEquals(1.2f, decoded.bodyScale, 0f)
            assertEquals(1.3f, decoded.codeScale, 0f)
        }
    }
}
