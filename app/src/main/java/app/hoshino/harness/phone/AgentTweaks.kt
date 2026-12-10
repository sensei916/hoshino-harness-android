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
        "app_configure_preview", "device_security_audit" -> inspectOnly(ctx, body)
        "apps" -> apps(ctx, body)
        "status" -> status(ctx)
        "app" -> app(ctx, body, destructive = false)
        "app_destructive" -> app(ctx, body, destructive = true)
        "setting" -> setting(ctx, body)
        "firewall" -> withContext(Dispatchers.IO) { LocalFirewall.review(ctx, body) }
        "tuning_profile" -> SceneTuning.call(ctx, body)
        "component_control" -> ComponentControls.call(ctx, body)
        "package_control" -> packageControl(ctx, body)
        else -> JSONObject().put("error", "unknown op")
    }

    private suspend fun inspectOnly(ctx: Context, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        fun deny(code: String, message: String) = JSONObject().put("ok", false).put("error", code).put("message", message)
        val op = body.opt("op") as? String
        val base = setOf("op", "sessionId")
        val allowed = if (op == "app_configure_preview") base + setOf("packageName", "profile") else base + "scope"
        if (body.keys().asSequence().toSet() != allowed || body.opt("sessionId") !is String)
            return@withContext deny("invalid_arguments", "参数不符合只读接口")
        if (op == "device_security_audit") {
            if (body.opt("scope") != "patch_status") return@withContext deny("invalid_scope", "仅支持补丁日期")
            return@withContext DeviceSecurityAudit.readPatch().json().put("ok", true)
        }
        val pkg = body.opt("packageName") as? String ?: return@withContext deny("invalid_package", "请输入确切包名")
        val profile = (body.opt("profile") as? String)?.let(DevicePermissionStatus.Profile::from)
        if (!DevicePermissionStatus.validPackage(pkg) || profile == null)
            return@withContext deny("invalid_arguments", "包名或预设无效")
        if (!DevicePermissionStatus.unlocked(ctx) || !DevicePermissionStatus.selection.matches(pkg, profile))
            return@withContext deny("selection_required", "请在玩机工具箱的本机体检中选择该应用和预设，允许只读预览")
        val result = DevicePermissionStatus.read(ctx, pkg, profile)
        // Close the in-flight race with a user revocation/lock during a package lookup.
        if (!DevicePermissionStatus.unlocked(ctx) || !DevicePermissionStatus.selection.matches(pkg, profile))
            return@withContext deny("selection_expired", "只读预览已到期、已撤销或设备已锁定")
        result.json().put("ok", result.available)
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
        val requested = ACTIONS[actionName]
        val batch = if (requested != null && PackageBatch.isReversible(requested) && targets.size + missing.size > 1) {
            if (missing.isNotEmpty()) return JSONObject().put("ok", false).put("results", results).put("error", "有目标应用未找到，未执行批量更改")
            val byPackage = targets.associateBy { it.pkg }
            PackageBatch.run(ctx, requested, targets.map { it.pkg }) { pkg ->
                val target = byPackage.getValue(pkg)
                AppTweaks.check(AppTweaks.Action.Freeze, pkg, ctx.packageName, target.system, launcher, ime) !is AppTweaks.Verdict.Refused
            }.toMap()
        } else emptyMap()
        for (a in targets) {
            val r = JSONObject().put("app", a.label).put("package", a.pkg)
            val outcome: TweaksRunner.Result = batch[a.pkg] ?: when (actionName) {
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

    private suspend fun packageControl(ctx: Context, body: JSONObject): JSONObject {
        val pkg = body.optString("package")
        val op = body.optString("action")
        val launcher = ctx.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        val ime = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
        fun permits(id: String) = AppTweaks.check(AppTweaks.Action.Freeze, id, ctx.packageName, false, launcher, ime) !is AppTweaks.Verdict.Refused
        val result = when (op) {
            "restore" -> PackageBatch.restore(ctx, ::permits)
            "app_op", "doze" -> {
                val value = body.optString("value").takeIf { it.isNotBlank() }
                if (!AppTweaks.validPackage(pkg) || value != null && !permits(pkg)) return JSONObject().put("ok", false).put("error", "包名无效或属于系统关键组件")
                if (android.os.Process.myUid() / 100_000 != 0) return JSONObject().put("ok", false).put("error", "系统工具仅支持设备初始用户")
                if (op == "app_op") PackageAccess.appOp(ctx, pkg, body.optString("access"), value)
                else when (value) {
                    null -> PackageAccess.doze(ctx, pkg, null)
                    "allow" -> PackageAccess.doze(ctx, pkg, true)
                    "default" -> PackageAccess.doze(ctx, pkg, false)
                    else -> TweaksRunner.Result(false, "电池优化使用 allow 或 default")
                }
            }
            "backup" -> {
                val file = withContext(Dispatchers.IO) {
                    val files = PackageBackup.files(ctx, pkg)
                    val root = java.io.File(ctx.cacheDir, "share").apply { mkdirs() }
                    root.listFiles()?.filter {
                        it.name.startsWith("package-backup-") && System.currentTimeMillis() - it.lastModified() > 86_400_000L
                    }?.forEach { it.deleteRecursively() }
                    val directory = java.nio.file.Files.createTempDirectory(root.toPath(), "package-backup-").toFile()
                    try {
                        java.io.File(directory, PackageBackup.name(pkg, files.size > 1)).also { output ->
                            output.outputStream().use { PackageBackup.write(files, it) }
                        }
                    } catch (error: Exception) { directory.deleteRecursively(); throw error }
                }
                withContext(Dispatchers.Main) { app.hoshino.harness.core.AppMedia(ctx).shareFile(file) }
                TweaksRunner.Result(true, "已打开系统分享面板，请选择保存位置")
            }
            else -> TweaksRunner.Result(false, "不支持这项应用操作")
        }
        return JSONObject().put("ok", result.ok).put(if (result.ok) "state" else "error", result.output)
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
        val display = DisplaySetting.entries.firstOrNull { it.command == setting }
        if (display != null) {
            val value = body.optString("value").trim().lowercase().ifEmpty { "reset" }
            val result = DisplayTrial.start(ctx, display, value)
            return JSONObject().put("ok", result.ok).put("setting", setting)
                .put(if (result.ok) "note" else "error", result.output)
        }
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
                val value = body.optString("value").removeSuffix("hz").lowercase()
                val rate = value.toFloatOrNull() ?: 1000f
                val readback = if (setting == "refresh_rate" && r.ok) {
                    val keys = listOf("min_refresh_rate", "peak_refresh_rate")
                    keys.all { key ->
                        val current = Settings.System.getString(ctx.contentResolver, key)
                        if (value in setOf("reset", "auto", "default")) current == null else current?.toFloatOrNull() == rate
                    }
                } else r.ok
                JSONObject().put("ok", readback).put("setting", setting).apply {
                    if (!readback) put("error", if (r.ok) "系统回读与请求的刷新率策略不同" else r.output.take(300))
                }.put("status_now", status(ctx))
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
        val rom = RomFamily.current()
        val version = if (rom.versionProperties.isNotEmpty() && PhoneServices.of(ctx).channel.value.name != "None") rom.version(ctx) else null
        val power = ctx.getSystemService(android.os.PowerManager::class.java)
        val display = ctx.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)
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
            .put("android", Build.VERSION.RELEASE).put("android_sdk", Build.VERSION.SDK_INT)
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}").put("rom", rom.label).put("rom_version", version)
            .put("thermal_status", power.currentThermalStatus).put("display_refresh_hz", display?.mode?.refreshRate)
            .put("display_supported_hz", JSONArray(display?.supportedModes?.map { it.refreshRate }?.distinct()?.sorted().orEmpty()))
            .put("battery_optimization_ignored", power.isIgnoringBatteryOptimizations(ctx.packageName))
            .put("system_channel", if (RootShell.enabled(ctx) && RootShell.available()) "root" else PhoneServices.of(ctx).channel.value.name.lowercase())
            .put("auto_freeze_apps", AutoFreeze.of(ctx).list.value.size)
    }
}
