package app.hoshino.harness.appearance

import android.content.SharedPreferences

/** Storage contract shared by Compose and app-owned native View surfaces. */
internal object AppearancePreferences {
    const val STORE = "hoshino-ui"
    const val STYLE_KEY = "themeStyle"
    const val BRIGHTNESS_KEY = "theme"
    const val GLASS = "glass"
    fun isGlass(prefs: SharedPreferences): Boolean = prefs.all[STYLE_KEY] == GLASS
}

/** The theme preference is not permission to render window-wide optics. */
enum class LiquidSurface {
    AmbientChrome,
    ComposerShell, SquadControls, ThemeSelection, SettingsThumb, ReasoningThumb,
    ComposerAttachmentMenu, ChatSheetChrome, VoiceHoldChrome,
    MarketSearch, MarketTabs, MarketSourceMenu, MarketAction, VirtualControlChrome, FloatingCapsule,
}

internal fun allowsLiquidSurface(selected: Boolean, surface: LiquidSurface): Boolean =
    selected && when (surface) {
        LiquidSurface.ComposerShell, LiquidSurface.SquadControls, LiquidSurface.ThemeSelection, LiquidSurface.SettingsThumb, LiquidSurface.ReasoningThumb,
        LiquidSurface.ComposerAttachmentMenu, LiquidSurface.ChatSheetChrome, LiquidSurface.VoiceHoldChrome,
        LiquidSurface.MarketSearch, LiquidSurface.MarketTabs, LiquidSurface.MarketSourceMenu, LiquidSurface.MarketAction,
        LiquidSurface.VirtualControlChrome, LiquidSurface.FloatingCapsule -> true
        LiquidSurface.AmbientChrome -> false
    }
