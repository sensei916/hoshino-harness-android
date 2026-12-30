package app.hoshino.harness.workbench

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

internal fun deviceState(context: Context): DeviceTriggerState {
    val connection = context.getSystemService(ConnectivityManager::class.java)
    val wifi = runCatching {
        connection?.getNetworkCapabilities(connection.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ?: false
    }.getOrNull()
    val battery = context.getSystemService(BatteryManager::class.java)
    val percentage = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
    return DeviceTriggerState(wifi, percentage, battery?.isCharging)
}

class DeviceSampleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        LocalTriggers.of(applicationContext).sample(deviceState(applicationContext))
        return Result.success()
    }
}

class TriggerDispatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString("id") ?: return Result.failure()
        return if (LocalTriggers.of(applicationContext).dispatch(id, runAttemptCount)) Result.success() else Result.retry()
    }
}
