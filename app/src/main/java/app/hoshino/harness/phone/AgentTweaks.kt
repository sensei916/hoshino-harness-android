package app.hoshino.harness.phone

import android.app.ActivityManager
import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import dev.hoshino.bridge.phone.shell.PhoneServices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** One installed (or kept-after-uninstall) app. */
data class InstalledApp(val pkg: String, val label: String, val system: Boolean, val frozen: Boolean, val suspended: Boolean, val installed: Boolean)

object InstalledApps {
    fun load(ctx: Context): List<InstalledApp> {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val list = runCatching { pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES) }.getOrDefault(emptyList())
        return list.map { ai ->
            InstalledApp(
                pkg = ai.packageName,
                label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(ai.packageName),
                system = ai.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                frozen = !ai.enabled,
                suspended = ai.flags and ApplicationInfo.FLAG_SUSPENDED != 0,
                installed = ai.flags and ApplicationInfo.FLAG_INSTALLED != 0,
            )
        }.sortedWith(compareBy({ !it.frozen }, { it.label.lowercase() }))
    }
}

/**
 * m2.15 Agent 侧玩机工具的 Android 实现（kernel 插件 android-tweaks → androidBridge 'tweaks'）：
 * apps（列表/搜索）、status（设备状态）、app（应用操作，含批量与名字解析）、setting（系统开关）。
 * 全部复用玩机工具箱的同一套命令与保护规则（[AppTweaks] / [SystemTweaks]），执行走 [TweaksRunner]。
 */
object AgentTweaks {
    suspend fun handle(ctx: Context, body: JSONObject): JSONObject = when (body.optString("op")) {
        "apps" -> apps(ctx, body)
        "status" -> status(ctx)
        "app" -> app(ctx, body, destructive = false)
        "app_destructive" -> app(ctx, body, destructive = true)
        "setting" -> setting(ctx, body)
        else -> JSONObject().put("error", "unknown op")
    }

    private suspend fun apps(ctx: Context, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val q = body.optString("query").trim()
        val filter = body.optString("filter", "all")
        val limit = body.optInt("limit", 60).coerceIn(1, 400)
        val auto = AutoFreeze.of(ctx).list.value.toSet()
        val all = InstalledApps.load(ctx)
        val rows = all.filter { a ->
            (q.isEmpty() || a.label.contains(q, true) || a.pkg.contains(q, true) || AppNameMatch.key(a.label).contains(AppNameMatch.key(q))) && when (filter) {
                "user" -> a.installed && !a.system; "system" -> a.installed && a.system; "frozen" -> a.frozen; "suspended" -> a.suspended
                "removed" -> !a.installed; "auto_freeze" -> a.pkg in auto; else -> true
            }
        }
        val arr = JSONArray()
        rows.take(limit).forEach { a ->
            arr.put(JSONObject().put("label", a.label).put("package", a.pkg).put("system", a.system)
                .put("state", JSONArray(SystemTweaks.stateSuffix(a.frozen, a.suspended, a.installed) + if (a.pkg in auto) listOf("auto_freeze") else emptyList())))
        }
        JSONObject().put("total", rows.size).put("shown", arr.length()).put("apps", arr)
    }

    /** Resolves what the model passed (labels as the user says them, or package names) to installed packages. */
    private fun resolve(ctx: Context, names: List<String>, all: List<InstalledApp>): Pair<List<InstalledApp>, List<String>> {
        val byPkg = all.associateBy { it.pkg }
        val match = all.map { AppNameMatch.App(it.label, it.pkg) }
        val found = mutableListOf<InstalledApp>(); val missing = mutableListOf<String>()
        for (n in names.map { it.trim() }.filter { it.isNotEmpty() }) {
            val hit = byPkg[n] ?: AppNameMatch.resolve(match, n, ctx.packageName)?.let { byPkg[it] }
                ?: all.firstOrNull { it.label.equals(n, true) }
            if (hit != null) found += hit else missing += n
        }
        return found.distinctBy { it.pkg } to missing
    }

    private suspend fun app(ctx: Context, body: JSONObject, destructive: Boolean): JSONObject {
        val actionName = body.optString("action")
        if ((actionName in DESTRUCTIVE) != destructive) return JSONObject().put("error", if (destructive) "phone_tweak_destructive 只做 clear_data / uninstall" else "清数据、卸载要用 phone_tweak_destructive（会单独问用户）")
        val names = body.optJSONArray("apps")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val auto = AutoFreeze.of(ctx)
        if (actionName == "freeze_auto_list") {
            val (ok, bad) = auto.freezeAll()
            return JSONObject().put("frozen", ok).put("failed", bad).put("list", JSONArray(auto.list.value))
        }
        val all = withContext(Dispatchers.IO) { InstalledApps.load(ctx) }
        val (targets, missing) = resolve(ctx, names, all)
        val results = JSONArray()
        missing.forEach { results.put(JSONObject().put("app", it).put("ok", false).put("error", "没找到这个应用（用 phone_apps 搜索确切名称）")) }
        if (targets.isEmpty()) return JSONObject().put("results", results).put("error", if (names.isEmpty()) "apps 为空" else "一个应用都没找到")
        val launcher = ctx.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        val ime = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
        for (a in targets) {
            val r = JSONObject().put("app", a.label).put("package", a.pkg)
            val outcome: TweaksRunner.Result = when (actionName) {
                "auto_freeze_add" -> { auto.toggle(a.pkg, true); TweaksRunner.Result(true, "") }
                "auto_freeze_remove" -> { auto.toggle(a.pkg, false); TweaksRunner.Result(true, "") }
                "launch" -> AppTweaks.launchCommand(a.pkg)?.let { TweaksRunner.run(ctx, it) } ?: TweaksRunner.Result(false, "包名无效")
                "grant_permission", "revoke_permission" -> {
                    val perm = body.optString("permission")
                    val grant = actionName == "grant_permission"
                    if (!grant && a.pkg == ctx.packageName) TweaksRunner.Result(false, "不能撤销 Hoshino 自己的权限")
                    else SystemTweaks.permissionCommand(a.pkg, perm, grant)?.let { TweaksRunner.run(ctx, it) } ?: TweaksRunner.Result(false, "permission 无效：$perm")
                }
                else -> {
                    val action = ACTIONS[actionName] ?: return JSONObject().put("error", "不支持的 action：$actionName")
                    when (val v = AppTweaks.check(action, a.pkg, ctx.packageName, a.system, launcher, ime)) {
                        is AppTweaks.Verdict.Refused -> TweaksRunner.Result(false, "已拒绝：" + v.reason)
                        else -> TweaksRunner.act(ctx, action, a.pkg)
                    }
                }
            }
            r.put("ok", outcome.ok)
            if (outcome.ok && outcome.output.startsWith("已")) r.put("note", outcome.output)
            if (!outcome.ok) r.put("error", outcome.output.lines().lastOrNull { it.isNotBlank() }?.take(200) ?: "失败")
            results.put(r)
        }
        // Read back the real state so the model can confirm instead of trusting the exit code.
        val after = withContext(Dispatchers.IO) { InstalledApps.load(ctx) }.associateBy { it.pkg }
        for (i in 0 until results.length()) {
            val r = results.getJSONObject(i); val p = r.optString("package").ifEmpty { null } ?: continue
            after[p]?.let { a -> r.put("state_now", JSONArray(SystemTweaks.stateSuffix(a.frozen, a.suspended, a.installed).ifEmpty { listOf("normal") })) }
        }
        return JSONObject().put("action", actionName).put("results", results)
    }

    private val DESTRUCTIVE = setOf("clear_data", "uninstall")
    private val ACTIONS = mapOf(
        "freeze" to AppTweaks.Action.Freeze, "unfreeze" to AppTweaks.Action.Unfreeze, "suspend" to AppTweaks.Action.Suspend,
        "unsuspend" to AppTweaks.Action.Unsuspend, "force_stop" to AppTweaks.Action.ForceStop, "restrict_background" to AppTweaks.Action.RestrictBackground,
        "allow_background" to AppTweaks.Action.AllowBackground, "revoke_notifications" to AppTweaks.Action.RevokeNotifications,
        "clear_cache" to AppTweaks.Action.ClearCache, "reinstall" to AppTweaks.Action.Reinstall,
        "clear_data" to AppTweaks.Action.ClearData, "uninstall" to AppTweaks.Action.UninstallKeep,
    )

    private suspend fun setting(ctx: Context, body: JSONObject): JSONObject {
        val setting = body.optString("setting")
        return when (val p = SystemTweaks.plan(setting, body.optString("value").ifEmpty { null })) {
            is SystemTweaks.Plan.Invalid -> JSONObject().put("ok", false).put("error", p.reason)
            is SystemTweaks.Plan.Volume -> withContext(Dispatchers.Main) {
                runCatching {
                    val am = ctx.getSystemService(AudioManager::class.java)
                    val max = am.getStreamMaxVolume(p.stream)
                    am.setStreamVolume(p.stream, (p.percent * max + 50) / 100, 0)
                    JSONObject().put("ok", true).put("setting", setting).put("now", "${am.getStreamVolume(p.stream)}/$max")
                }.getOrElse { JSONObject().put("ok", false).put("error", it.message ?: "音量设置失败（勿扰模式下可能被系统拒绝）") }
            }
            is SystemTweaks.Plan.Shell -> {
                val r = TweaksRunner.run(ctx, p.command)
                JSONObject().put("ok", r.ok).put("setting", setting).apply { if (!r.ok) put("error", r.output.take(300)) }.put("status_now", status(ctx))
            }
        }
    }

    suspend fun status(ctx: Context): JSONObject = withContext(Dispatchers.IO) {
        val cr = ctx.contentResolver
        fun g(k: String) = runCatching { Settings.Global.getString(cr, k) }.getOrNull()
        fun s(k: String) = runCatching { Settings.System.getString(cr, k) }.getOrNull()
        fun sec(k: String) = runCatching { Settings.Secure.getString(cr, k) }.getOrNull()
        val battery = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val stat = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
        val mem = ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val am = ctx.getSystemService(AudioManager::class.java)
        val ui = ctx.getSystemService(UiModeManager::class.java)
        val gb = 1024.0 * 1024 * 1024
        JSONObject()
            .put("battery_percent", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("charging", bm.isCharging)
            .put("battery_temp_c", (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0)
            .put("storage_free_gb", stat?.let { "%.1f".format(it.availableBytes / gb) })
            .put("storage_total_gb", stat?.let { "%.1f".format(it.totalBytes / gb) })
            .put("memory_free_gb", "%.1f".format(mem.availMem / gb)).put("memory_total_gb", "%.1f".format(mem.totalMem / gb))
            .put("wifi_on", g("wifi_on") != "0").put("bluetooth_on", g("bluetooth_on") == "1").put("airplane_on", g("airplane_mode_on") == "1")
            .put("mobile_data_on", g("mobile_data")?.let { it == "1" }).put("location_on", sec("location_mode")?.let { it != "0" })
            .put("dnd", when (g("zen_mode")) { "0" -> "off"; "1" -> "priority"; "2" -> "silence"; "3" -> "alarms"; else -> "unknown" })
            .put("dark_mode", when (ui.nightMode) { UiModeManager.MODE_NIGHT_YES -> "on"; UiModeManager.MODE_NIGHT_NO -> "off"; UiModeManager.MODE_NIGHT_AUTO -> "auto"; else -> "unknown" })
            .put("brightness", s("screen_brightness")).put("auto_brightness", s("screen_brightness_mode") == "1")
            .put("auto_rotate", s("accelerometer_rotation") == "1").put("screen_timeout_s", s("screen_off_timeout")?.toLongOrNull()?.div(1000))
            .put("volume_media", "${am.getStreamVolume(AudioManager.STREAM_MUSIC)}/${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}")
            .put("volume_ring", "${am.getStreamVolume(AudioManager.STREAM_RING)}/${am.getStreamMaxVolume(AudioManager.STREAM_RING)}")
            .put("battery_saver", g("low_power") == "1").put("dpi", ctx.resources.displayMetrics.densityDpi)
            .put("android", Build.VERSION.RELEASE).put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("system_channel", if (RootShell.enabled(ctx) && RootShell.available()) "root" else PhoneServices.of(ctx).channel.value.name.lowercase())
            .put("auto_freeze_apps", AutoFreeze.of(ctx).list.value.size)
    }
}
