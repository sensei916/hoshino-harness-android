package app.hoshino.harness.phone

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * The setup wizard records only choices explicitly made by the user.
 * Hoshino no longer changes the wireless debugging switch; old stored consent cannot turn it back on.
 */
data class PhoneConsentState(
    /** The user went through the consent page at least once (items below are meaningful only then). */
    val confirmed: Boolean = false,
    /** Helper writes enabled_accessibility_services to add Hoshino's service (skips the restricted-settings dance). */
    val enableAccessibility: Boolean = false,
    /** Opt-in for the existing accessibility service recovery. */
    val writeSecureSettings: Boolean = false,
    /** cmd deviceidle whitelist +pkg: long tasks are not cut by Doze. */
    val batteryExemption: Boolean = false,
    /** Obsolete; kept false for compatibility with existing settings exports. */
    val autoWirelessDebugging: Boolean = false,
    /** Mute apps while they run on the agent display (PLAY_AUDIO app-op, restored afterwards). */
    val muteAgentApps: Boolean = false,
    /** AP7: let the agent operate Hoshino itself. Off: every phone action on Hoshino is refused. */
    val allowSelf: Boolean = false,
    /** Show the capsule even when no task runs (double-tap sends the current screen: CU5). Not a system change. */
    val capsuleAlways: Boolean = false,
    /** Free virtual-screen operation is enabled by default (286); kept for persisted settings compatibility. */
    val visibleControl: Boolean = true,
)

class PhoneConsent private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("phone_consent", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<PhoneConsentState> = _state.asStateFlow()

    val muteAgentApps get() = _state.value.confirmed && _state.value.muteAgentApps
    val allowSelf get() = _state.value.allowSelf
    fun allowsAccessibility() = _state.value.confirmed && _state.value.enableAccessibility
    fun allowsWriteSecureSettings() = _state.value.confirmed && _state.value.writeSecureSettings
    fun allowsBatteryExemption() = _state.value.confirmed && _state.value.batteryExemption

    private fun load() = PhoneConsentState(
        visibleControl = prefs.getBoolean("visibleControl", true),
        confirmed = prefs.getBoolean("confirmed", false),
        enableAccessibility = prefs.getBoolean("enableAccessibility", false),
        writeSecureSettings = prefs.getBoolean("writeSecureSettings", false),
        batteryExemption = prefs.getBoolean("batteryExemption", false),
        muteAgentApps = prefs.getBoolean("muteAgentApps", false),
        allowSelf = prefs.getBoolean("allowSelf", false),
        capsuleAlways = prefs.getBoolean("capsuleAlways", false),
    )

    @Synchronized
    fun save(s: PhoneConsentState) {
        val v = s.copy(autoWirelessDebugging = false)
        prefs.edit().putBoolean("visibleControl", v.visibleControl).putBoolean("confirmed", v.confirmed).putBoolean("enableAccessibility", v.enableAccessibility)
            .putBoolean("writeSecureSettings", v.writeSecureSettings).putBoolean("batteryExemption", v.batteryExemption)
            .remove("autoWirelessDebugging").putBoolean("muteAgentApps", v.muteAgentApps)
            .putBoolean("allowSelf", v.allowSelf).putBoolean("capsuleAlways", v.capsuleAlways).commit()
        _state.value = v
        audit("consent " + listOf("a11y" to v.enableAccessibility, "wss" to v.writeSecureSettings, "battery" to v.batteryExemption, "autoWifiDebug" to v.autoWirelessDebugging, "mute" to v.muteAgentApps, "self" to v.allowSelf).joinToString(",") { "${it.first}=${if (it.second) 1 else 0}" })
    }

    /** Local, append-only audit of automatic system changes (no content, no network). Capped at 64 KB. */
    fun audit(event: String) { appendAudit(event) }

    @Synchronized fun appendAudit(event: String): Boolean =
        runCatching {
            val f = File(context.filesDir, "phone-audit.log")
            if (f.length() > 64 * 1024) f.writeText(f.readLines().takeLast(200).joinToString("\n") + "\n")
            f.appendText("${System.currentTimeMillis()} ${event.replace('\n', ' ').take(200)}\n")
        }.isSuccess

    fun auditLines(max: Int = 50): List<String> = runCatching { File(context.filesDir, "phone-audit.log").readLines().takeLast(max) }.getOrDefault(emptyList())

    companion object {
        @Volatile private var instance: PhoneConsent? = null
        fun of(context: Context): PhoneConsent = instance ?: synchronized(this) { instance ?: PhoneConsent(context.applicationContext).also { instance = it } }
    }
}
