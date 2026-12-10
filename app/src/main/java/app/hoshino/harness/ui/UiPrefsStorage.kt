package app.hoshino.harness.ui

import android.content.SharedPreferences
import app.hoshino.harness.appearance.AppearancePreferences
import app.hoshino.harness.ui.theme.MotionLevel
import app.hoshino.harness.ui.theme.ThemeStyle

/**
 * Keep the established hoshino-ui keys. A missing or unrecognized new style key
 * falls back independently to Original, never losing other saved preferences.
 */
internal object UiPrefsStorage {
    const val NAME = AppearancePreferences.STORE
    private const val STYLE = AppearancePreferences.STYLE_KEY

    fun decode(values: Map<String, *>): UiPrefs {
        val defaults = UiPrefs()
        return defaults.copy(
            themeMode = storedEnum(values[AppearancePreferences.BRIGHTNESS_KEY], defaults.themeMode),
            themeStyle = ThemeStyle.parse(values[STYLE] as? String),
            bodyScale = storedScale(values["bodyScale"], defaults.bodyScale),
            codeScale = storedScale(values["codeScale"], defaults.codeScale),
            language = (values["language"] as? String) ?: defaults.language,
            defaultTier = storedEnum(values["tier"], defaults.defaultTier),
            approvalPolicy = storedEnum(values["approval"], defaults.approvalPolicy),
            motion = MotionLevel.parse(values["motion"] as? String) ?: defaults.motion,
        )
    }

    fun encode(prefs: UiPrefs): Map<String, Any> = mapOf(
        AppearancePreferences.BRIGHTNESS_KEY to prefs.themeMode.name,
        STYLE to prefs.themeStyle.storageKey,
        "bodyScale" to prefs.bodyScale,
        "codeScale" to prefs.codeScale,
        "language" to prefs.language,
        "tier" to prefs.defaultTier.name,
        "approval" to prefs.approvalPolicy.name,
        "motion" to prefs.motion.key,
    )

    fun save(prefs: UiPrefs, disk: SharedPreferences) {
        val editor = disk.edit()
        for ((key, value) in encode(prefs)) {
            when (value) {
                is String -> editor.putString(key, value)
                is Float -> editor.putFloat(key, value)
            }
        }
        editor.apply()
    }

    private inline fun <reified T : Enum<T>> storedEnum(value: Any?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == value } ?: fallback

    private fun storedScale(value: Any?, fallback: Float): Float =
        (value as? Float)?.takeIf { it.isFinite() && it > 0f } ?: fallback
}
