package dev.hoshino.bridge

import android.content.Context

/** Host-owned preferences; plugin tools cannot turn their own privileges on. */
class OfficialPluginStore(context: Context) {
    private val preferences = context.getSharedPreferences("official-plugins", Context.MODE_PRIVATE)
    fun tuningEnabled(): Boolean = preferences.getBoolean("tuning-master", true)
    fun setTuningEnabled(enabled: Boolean): Boolean = preferences.edit().putBoolean("tuning-master", enabled)
        .also { if (!enabled) it.remove("tuning-master-ai") }.commit()
    fun aiTuningAllowed(): Boolean = tuningEnabled() && preferences.getBoolean("tuning-master-ai", false)
    fun setAiTuningAllowed(allowed: Boolean): Boolean {
        require(!allowed || tuningEnabled()) { "请先启用调音大师" }
        return preferences.edit().putBoolean("tuning-master-ai", allowed).commit()
    }
}
