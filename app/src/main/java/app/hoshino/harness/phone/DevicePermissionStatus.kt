package app.hoshino.harness.phone

import android.app.AppOpsManager
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import org.json.JSONArray
import org.json.JSONObject

/** Exact target, public APIs, no elevated helpers. Declaration, observed state and unreadable data are separate. */
internal object DevicePermissionStatus {
    private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    fun validPackage(value: String) = value.length <= 255 && packagePattern.matches(value)

    enum class Status(val label: String) { ALLOWED("已允许"), DENIED("未允许"), UNKNOWN("不可读取"), UNSUPPORTED("当前系统不支持") }
    enum class Item(val label: String, val permission: String?, val settings: String, val scoped: Boolean) {
        FILES("所有文件访问", "android.permission.MANAGE_EXTERNAL_STORAGE", Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, true),
        INSTALL("安装未知应用", "android.permission.REQUEST_INSTALL_PACKAGES", Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, true),
        OVERLAY("悬浮窗", "android.permission.SYSTEM_ALERT_WINDOW", Settings.ACTION_MANAGE_OVERLAY_PERMISSION, true),
        WRITE("修改系统设置", "android.permission.WRITE_SETTINGS", Settings.ACTION_MANAGE_WRITE_SETTINGS, true),
        USAGE("使用情况访问", "android.permission.PACKAGE_USAGE_STATS", Settings.ACTION_USAGE_ACCESS_SETTINGS, false),
        BATTERY("电池优化豁免", null, Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, false),
        NOTIFICATION("通知运行时权限", "android.permission.POST_NOTIFICATIONS", Settings.ACTION_APPLICATION_DETAILS_SETTINGS, true),
        ACCESSIBILITY("无障碍服务", null, Settings.ACTION_ACCESSIBILITY_SETTINGS, false),
    }
    enum class Profile(val id: String, val label: String, val items: List<Item>) {
        MT("mt_workspace", "MT 管理器", listOf(Item.FILES, Item.INSTALL, Item.OVERLAY)),
        DEV("developer_tools", "开发工具", listOf(Item.FILES, Item.INSTALL, Item.WRITE, Item.USAGE, Item.NOTIFICATION, Item.BATTERY)),
        A11Y("accessibility_helper", "无障碍助手", listOf(Item.ACCESSIBILITY, Item.OVERLAY, Item.NOTIFICATION, Item.BATTERY));
        companion object { fun from(id: String) = entries.firstOrNull { it.id == id } }
    }
    data class Row(val item: Item, val declared: Boolean?, val status: Status) {
        fun json() = JSONObject().put("item", item.name.lowercase()).put("label", item.label)
            .put("declared", declared ?: JSONObject.NULL).put("state", status.name.lowercase())
    }
    data class Preview(val pkg: String, val profile: Profile, val available: Boolean, val rows: List<Row>, val metadata: DeviceSecurityAudit.Metadata?) {
        fun json() = JSONObject().put("packageName", pkg).put("profile", profile.id)
            .put("target_state", if (available) "visible" else "unavailable_or_not_visible")
            .put("rows", JSONArray().also { a -> rows.forEach { a.put(it.json()) } })
            .put("metadata", metadata?.json() ?: JSONObject.NULL)
            .put("scope", "current_user_selected_package_only").put("changed", false)
    }
    private fun status(result: Boolean?) = when (result) { true -> Status.ALLOWED; false -> Status.DENIED; null -> Status.UNKNOWN }

    fun read(context: Context, pkg: String, profile: Profile): Preview {
        require(validPackage(pkg))
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val info = try {
            pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or
                PackageManager.GET_RECEIVERS or PackageManager.GET_SERVICES or PackageManager.GET_PROVIDERS)
        } catch (_: PackageManager.NameNotFoundException) { null } catch (_: SecurityException) { null } catch (_: RuntimeException) { null }
        if (info == null || info.packageName != pkg || info.applicationInfo == null) {
            return Preview(pkg, profile, false, emptyList(), null)
        }
        val declared = info.requestedPermissions.orEmpty()
        val self = context.packageName == pkg
        val rows = profile.items.map { item ->
            val decl = item.permission?.let { it in declared }
            val result = when {
                item == Item.FILES && Build.VERSION.SDK_INT < 30 -> Status.UNSUPPORTED
                item == Item.NOTIFICATION && Build.VERSION.SDK_INT < 33 -> Status.UNSUPPORTED
                item == Item.NOTIFICATION -> {
                    val index = declared.indexOf(item.permission)
                    // A missing declaration is different from a grant we cannot inspect.
                    if (index < 0) Status.DENIED else status(info.requestedPermissionsFlags?.getOrNull(index)?.let { it and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0 })
                }
                item == Item.BATTERY -> status(probe { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(pkg) })
                !self -> Status.UNKNOWN
                else -> status(probe { when (item) {
                    Item.FILES -> Environment.isExternalStorageManager()
                    Item.INSTALL -> pm.canRequestPackageInstalls()
                    Item.OVERLAY -> Settings.canDrawOverlays(context)
                    Item.WRITE -> Settings.System.canWrite(context)
                    Item.USAGE -> when (context.getSystemService(AppOpsManager::class.java)
                        .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), pkg)) {
                        AppOpsManager.MODE_ALLOWED -> true
                        AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_ERRORED -> false
                        else -> null // MODE_DEFAULT or foreground-only is not an unconditional grant.
                    }
                    Item.ACCESSIBILITY -> context.getSystemService(AccessibilityManager::class.java)
                        .getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                        .any { it.resolveInfo?.serviceInfo?.packageName == pkg }
                    else -> null
                } })
            }
            Row(item, decl, result)
        }
        return Preview(pkg, profile, true, rows, DeviceSecurityAudit.metadata(info))
    }

    private inline fun probe(f: () -> Boolean?): Boolean? = try { f() } catch (_: RuntimeException) { null }

    /** UI-only, on a human tap. Lock explicit intents to a resolved system Settings handler (never a third-party intercept). */
    fun openSettings(context: Context, pkg: String, item: Item?): Boolean {
        if (!validPackage(pkg)) return false
        val pm = context.packageManager
        val uri = Uri.fromParts("package", pkg, null)
        val choices = buildList {
            if (item != null && !(item == Item.FILES && Build.VERSION.SDK_INT < 30)) {
                add(if (item.scoped) Intent(item.settings, uri) else Intent(item.settings))
                if (item == Item.FILES && Build.VERSION.SDK_INT >= 30) add(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                if (item == Item.OVERLAY) add(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            }
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri))
        }
        for (intent in choices) {
            val ok = try {
                val sys = PackageManager.MATCH_SYSTEM_ONLY or PackageManager.MATCH_DEFAULT_ONLY
                @Suppress("DEPRECATION")
                val handler = pm.resolveActivity(intent, sys)?.activityInfo ?: continue
                if (!handler.exported || handler.applicationInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) continue
                intent.component = ComponentName(handler.packageName, handler.name)
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (_: RuntimeException) { false }
            if (ok) return true
        }
        return false
    }

    /** A short-lived exact package and profile chosen on the phone. No preference writes; process death revokes it. */
    internal class Selection(private val now: () -> Long) {
        private var active: Triple<String, Profile, Long>? = null
        @Synchronized fun allow(pkg: String, profile: Profile) {
            require(validPackage(pkg))
            active = Triple(pkg, profile, now() + 600_000L)
        }
        @Synchronized fun matches(pkg: String, profile: Profile): Boolean {
            val selected = active ?: return false
            if (now() >= selected.third) { active = null; return false }
            return selected.first == pkg && selected.second == profile
        }
        @Synchronized fun clear() { active = null }
    }
    val selection = Selection(SystemClock::elapsedRealtime)
    fun unlocked(ctx: Context): Boolean = try {
        val keyguard = ctx.getSystemService(KeyguardManager::class.java)
        keyguard != null && !keyguard.isDeviceLocked && !keyguard.isKeyguardLocked
    } catch (_: RuntimeException) { false }
}
