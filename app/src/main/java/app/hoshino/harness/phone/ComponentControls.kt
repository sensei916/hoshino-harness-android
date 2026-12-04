package app.hoshino.harness.phone

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import android.os.Process
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Snapshot and read-back for installed third-party components. */
internal object ComponentControls {
    private data class Component(val name: ComponentName, val type: String, val exported: Boolean, val manifestEnabled: Boolean)
    private val gate = Mutex()
    private val commands = mapOf(0 to "default-state", 1 to "enable", 2 to "disable")
    private val types = listOf("activity", "service", "receiver", "provider")
    private val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
        PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS or PackageManager.MATCH_DISABLED_COMPONENTS
    private fun prefs(context: Context) = context.getSharedPreferences("component_changes", Context.MODE_PRIVATE)

    @Suppress("DEPRECATION")
    private fun packageInfo(context: Context, pkg: String) =
        context.packageManager.getPackageInfo(pkg, flags)

    private fun components(context: Context, pkg: String): List<Component> {
        val pkgInfo = packageInfo(context, pkg)
        return listOf(pkgInfo.activities, pkgInfo.services, pkgInfo.receivers, pkgInfo.providers).zip(types)
            .flatMap { (rows, type) ->
                rows?.map { info: ComponentInfo ->
                    Component(ComponentName(pkg, info.name), type, info.exported, info.enabled)
                }.orEmpty()
            }.distinctBy { it.name }
    }

    private fun permitted(context: Context, pkg: String): Boolean {
        val pm = context.packageManager
        val launcher = pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        val ime = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
        val manager = context.getSystemService(android.app.admin.DevicePolicyManager::class.java)
        val hasAdmin = runCatching { manager.activeAdmins.orEmpty().any { it.packageName == pkg } }.getOrDefault(true)
        val info = packageInfo(context, pkg).applicationInfo ?: return false
        val system = info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        return !hasAdmin && !system && AppTweaks.check(AppTweaks.Action.Freeze, pkg, context.packageName, false, launcher, ime) is AppTweaks.Verdict.Ok
    }

    suspend fun call(context: Context, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        try {
            val op = body.optString("action")
            if (op == "restore") return@withContext restore(context)
            val pkg = body.optString("package")
            require(AppTweaks.validPackage(pkg)) { "请输入应用包名" }
            val list = components(context, pkg)
            val pm = context.packageManager
            if (op == "list") {
                val rows = list.drop(body.optInt("offset", 0).coerceAtLeast(0)).take(120).map { component ->
                    JSONObject().put("name", component.name.className).put("type", component.type)
                        .put("exported", component.exported).put("manifest_enabled", component.manifestEnabled)
                        .put("state", pm.getComponentEnabledSetting(component.name))
                }
                return@withContext JSONObject().put("ok", true).put("components", JSONArray(rows))
                    .put("total", list.size).put("can_change", permitted(context, pkg))
            }
            if (op == "inspect") return@withContext inspect(context, pkg, list)
            val newState = when (op) {
                "enable" -> 1
                "disable" -> 2
                "default" -> 0
                else -> error("不支持这个组件操作")
            }
            val target = list.firstOrNull { it.name.className == body.optString("component") } ?: error("应用没有这个组件")
            gate.withLock {
                require(Process.myUid() / 100_000 == 0 && permitted(context, pkg)) { "该应用受到系统保护，不能修改其组件" }
                val old = pm.getComponentEnabledSetting(target.name)
                if (old == newState) return@withLock JSONObject().put("ok", true).put("state", old)
                val snapshots = snapshots(context)
                val id = target.name.flattenToString()
                if (!snapshots.has(id)) snapshots.put(id, old)
                require(snapshots.length() <= 100 && prefs(context).edit().putString("snapshot", snapshots.toString()).commit()) { "保存还原点失败" }
                val verified = change(context, target.name, newState)
                JSONObject().put("ok", verified).put("state", pm.getComponentEnabledSetting(target.name))
                    .apply { if (!verified) put("error", "系统没有采用请求的组件状态。已保留还原点。") }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: IllegalArgumentException) { JSONObject().put("ok", false).put("error", error.message ?: "参数有误") }
        catch (_: Exception) { JSONObject().put("ok", false).put("error", "找不到应用，或系统不提供这项状态") }
    }

    private fun inspect(context: Context, pkg: String, components: List<Component>): JSONObject {
        val info = packageInfo(context, pkg)
        val requested = info.requestedPermissions.orEmpty()
        val flags = info.requestedPermissionsFlags ?: intArrayOf()
        val sensitive = setOf("SYSTEM_ALERT_WINDOW", "REQUEST_INSTALL_PACKAGES", "READ_SMS", "READ_CONTACTS",
            "ACCESS_BACKGROUND_LOCATION", "RECORD_AUDIO", "CAMERA", "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS")
        val access = requested.mapIndexedNotNull { index, permission ->
            val label = permission.substringAfterLast('.')
            if (label !in sensitive) null else JSONObject().put("permission", label)
                .put("granted", (flags.getOrNull(index) ?: 0) and android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED != 0)
        }
        return JSONObject().put("ok", true).put("package", pkg).put("sensitive_permissions", JSONArray(access))
            .put("exported_components", components.count { it.exported })
            .put("overlay_declared", "android.permission.SYSTEM_ALERT_WINDOW" in requested)
            .put("installer_declared", "android.permission.REQUEST_INSTALL_PACKAGES" in requested)
    }

    private fun snapshots(context: Context) = JSONObject(prefs(context).getString("snapshot", null) ?: "{}")

    private suspend fun restore(context: Context): JSONObject = gate.withLock {
        require(Process.myUid() / 100_000 == 0) { "当前用户不能修改这些组件" }
        val rows = snapshots(context)
        val ids = rows.keys().asSequence().toList()
        require(ids.isNotEmpty()) { "没有可还原的组件" }
        for (id in ids) {
            val component = ComponentName.unflattenFromString(id) ?: continue
            val old = rows.optInt(id, -1)
            if (runCatching { permitted(context, component.packageName) }.getOrDefault(false) &&
                old in commands && change(context, component, old)) rows.remove(id)
        }
        val saved = prefs(context).edit().putString("snapshot", rows.toString()).commit()
        JSONObject().put("ok", saved && rows.length() == 0).put("restored", ids.size - rows.length())
            .put("remaining", rows.length())
    }

    private suspend fun change(context: Context, component: ComponentName, state: Int): Boolean {
        if (!AppTweaks.validPackage(component.packageName) || !component.className.matches(Regex("[A-Za-z_][A-Za-z0-9_.$]{0,255}"))) return false
        val command = commands[state] ?: return false
        val ran = TweaksRunner.run(context, "pm $command --user 0 '${component.flattenToString()}'")
        if (!ran.ok) return false
        repeat(4) {
            if (runCatching { context.packageManager.getComponentEnabledSetting(component) }.getOrNull() == state) return true
            delay(125)
        }
        return false
    }
}
