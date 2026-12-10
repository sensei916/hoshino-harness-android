package app.hoshino.harness.phone

import android.content.Context
import app.hoshino.harness.phone.setup.PhoneKeepAlive
import dev.hoshino.bridge.phone.shell.PhoneServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/** Initialize ordinary phone settings. Do not pair, bind, or repair system services at app startup. */
object PhoneBoot {
    @Volatile private var started = false

    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        // Delete just the obsolete app-owned configuration/key, not Android's system settings.
        app.deleteSharedPreferences("phone_builtin_shell")
        runCatching {
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                .deleteEntry("hoshino_adb_key_wrap")
        }
        val services = PhoneServices.of(app)
        if (!services.supported()) return
        services.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        // RT6: apps muted by a task that crashed get their sound back when the authorized external service is in use.
        scope.launch { services.shell.filterNotNull().collect { s -> PhoneLedger.restoreAll(app, s); PhoneLedger.recoverClipboard(app, s) } }
        // Retry the phone task foreground service (PhoneTaskService) if Android refused it while a task is busy.
        scope.launch {
            val controller = PhoneController.of(app)
            controller.state.map { it.status != PhoneTaskState.Status.Idle }.distinctUntilChanged()
                .collect { busy -> PhoneKeepAlive.ensure(app, busy, controller.display.value != null) }
        }
    }
}
