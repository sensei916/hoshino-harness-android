package app.hoshino.harness.phone

import android.content.Context
import android.os.PowerManager

internal object PackageAccess {
    val operations = mapOf(
        "clipboard_read" to "READ_CLIPBOARD",
        "location_background" to "ACCESS_BACKGROUND_LOCATION",
        "notifications" to "POST_NOTIFICATION",
        "activity_recognition" to "ACTIVITY_RECOGNITION",
        "body_sensors" to "BODY_SENSORS",
        "run_background" to "RUN_ANY_IN_BACKGROUND",
    )
    val modes = setOf("allow", "ignore", "deny", "foreground", "default")
    private val modePattern = Regex(": ([a-z]+)(?:;|$)")

    suspend fun appOp(context: Context, pkg: String, key: String, mode: String?): TweaksRunner.Result {
        val op = operations[key] ?: return TweaksRunner.Result(false, "不支持这项应用权限")
        if (!AppTweaks.validPackage(pkg) || mode != null && mode !in modes) return TweaksRunner.Result(false, "参数无效")
        if (mode != null) {
            val set = TweaksRunner.run(context, "cmd appops set --user 0 $pkg $op $mode")
            if (!set.ok) return TweaksRunner.Result(false, "系统拒绝更改此权限")
        }
        val read = TweaksRunner.run(context, "cmd appops get --user 0 $pkg $op")
        if (!read.ok) return TweaksRunner.Result(false, "系统不提供这项权限的状态")
        val current = if (read.output.contains("No operations.")) "default" else
            read.output.lineSequence().firstNotNullOfOrNull { line ->
                line.takeIf { it.startsWith("$op:") }?.let { modePattern.find(it)?.groupValues?.get(1) }
            }
        return when {
            current == null -> TweaksRunner.Result(false, "无法读取这项权限的当前状态")
            mode != null && mode != current -> TweaksRunner.Result(false, "系统回读与请求不一致：$current")
            else -> TweaksRunner.Result(true, current)
        }
    }

    suspend fun doze(context: Context, pkg: String, allow: Boolean?): TweaksRunner.Result {
        if (!AppTweaks.validPackage(pkg)) return TweaksRunner.Result(false, "包名无效")
        val manager = context.getSystemService(PowerManager::class.java)
        if (allow != null && manager.isIgnoringBatteryOptimizations(pkg) != allow) {
            val prefix = if (allow) "+" else "-"
            val result = TweaksRunner.run(context, "cmd deviceidle whitelist $prefix$pkg")
            if (!result.ok) return TweaksRunner.Result(false, "系统拒绝更改电池优化白名单")
        }
        val now = manager.isIgnoringBatteryOptimizations(pkg)
        return if (allow == null || now == allow) TweaksRunner.Result(true, if (now) "已豁免电池优化" else "启用电池优化")
        else TweaksRunner.Result(false, "设备未采用请求的电池优化状态")
    }
}
