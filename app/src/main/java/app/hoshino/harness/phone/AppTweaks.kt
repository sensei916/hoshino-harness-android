package app.hoshino.harness.phone

/**
 * m2.14 玩机工具箱的纯逻辑（无 Android 类型，单测 AppTweaksTest）：每个操作对应一条 shell 命令（以 shell uid 2000 在
 * Shizuku 或内置无线调试助手里执行，不需要 root），以及「哪些包绝不能动」的保护规则。
 *
 * 冻结 = `pm disable-user`（桌面图标消失、不能运行、不能收推送，数据保留，随时解冻）；
 * 挂起 = `pm suspend`（图标变灰仍在桌面，点开提示已暂停，适合「先别用」）。
 */
object AppTweaks {
    private val PKG = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    fun validPackage(pkg: String) = pkg.length <= 255 && PKG.matches(pkg)

    enum class Action(val label: String, val done: String, val confirm: String? = null, val danger: Boolean = false) {
        Freeze("冻结", "已冻结"),
        Unfreeze("解冻", "已解冻"),
        Suspend("挂起（图标变灰）", "已挂起"),
        Unsuspend("取消挂起", "已取消挂起"),
        ForceStop("强制停止", "已停止"),
        RestrictBackground("禁止后台运行", "已禁止后台运行"),
        AllowBackground("允许后台运行", "已允许后台运行"),
        ClearCache("清除缓存", "已清除缓存"),
        ClearData("清除全部数据", "数据已清除", confirm = "会删除这个应用的全部数据（登录、聊天记录、设置），无法恢复。", danger = true),
        UninstallKeep("卸载（当前用户，可恢复）", "已卸载", confirm = "从当前用户卸载。系统应用可以在「已卸载」里一键恢复；普通应用的安装包也会保留，可恢复。", danger = true),
        Reinstall("恢复已卸载的应用", "已恢复"),
        RevokeNotifications("关闭通知权限", "已关闭通知"),
    }

    /** The shell command for [action] on [pkg]; null for an invalid package name (never interpolate unchecked input). */
    fun command(action: Action, pkg: String, user: Int = 0): String? {
        if (!validPackage(pkg)) return null
        return when (action) {
            Action.Freeze -> "pm disable-user --user $user $pkg"
            Action.Unfreeze -> unfreezeCommand(pkg, user)
            Action.Suspend -> "pm suspend --user $user $pkg"
            Action.Unsuspend -> "pm unsuspend --user $user $pkg"
            Action.ForceStop -> "am force-stop --user $user $pkg"
            Action.RestrictBackground -> "cmd appops set --user $user $pkg RUN_ANY_IN_BACKGROUND ignore && am set-standby-bucket --user $user $pkg restricted"
            Action.AllowBackground -> "cmd appops set --user $user $pkg RUN_ANY_IN_BACKGROUND allow && am set-standby-bucket --user $user $pkg active"
            Action.ClearCache -> "rm -rf /sdcard/Android/data/$pkg/cache/* ; echo ok"
            Action.ClearData -> "pm clear --user $user $pkg"
            Action.UninstallKeep -> "pm uninstall -k --user $user $pkg"
            Action.Reinstall -> "cmd package install-existing --user $user $pkg"
            Action.RevokeNotifications -> "pm revoke $pkg android.permission.POST_NOTIFICATIONS ; cmd appops set --user $user $pkg POST_NOTIFICATION ignore"
        }
    }

    /** 冻结后再打开：先按任意方式解冻（禁用 / 挂起 / 隐藏都撤销），再从启动器拉起。 */
    fun launchCommand(pkg: String, user: Int = 0): String? =
        if (!validPackage(pkg)) null else unfreezeCommand(pkg, user) + " >/dev/null; monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; echo ok"

    /**
     * m2.17 冻结方式。小米澎湃 OS（HyperOS 3/4）会拦截 shell 的 `pm disable-user`：有时报 SecurityException，有时
     * 什么都不报但状态没变。所以冻结一律「执行 → 回读真实状态 → 没生效换下一种」。
     */
    enum class FreezeMode(val label: String, val hint: String) {
        Auto("自动（推荐）", "普通应用用「禁用」；澎湃 OS 的系统应用走系统安装器接口「隐藏」（免 root，数据保留，解冻即恢复）；都不行才挂起"),
        Disable("禁用", "图标消失、最彻底；澎湃 OS 不允许免 root 禁用系统应用"),
        Suspend("挂起", "图标变灰、点开提示已暂停、不能后台运行"),
        Hide("隐藏（保留数据）", "经系统安装器接口对当前用户卸载、保留数据，桌面和应用列表都消失，解冻即恢复；澎湃 OS 系统应用免 root 可用"),
    }

    /** One way to freeze, and how to tell it worked from the package state read back afterwards. */
    data class FreezeStep(val mode: FreezeMode, val command: String)

    /**
     * [installerHide] is the command that hides through the PackageInstaller API (see core-bridge PackageOps): HyperOS
     * refuses `pm disable-user` on system apps for shell and blocks `pm uninstall --user` for them in the CLI only.
     */
    fun freezeSteps(mode: FreezeMode, pkg: String, system: Boolean = false, installerHide: String? = null, user: Int = 0): List<FreezeStep> {
        if (!validPackage(pkg)) return emptyList()
        val disable = FreezeStep(FreezeMode.Disable, "pm disable-user --user $user $pkg")
        val suspend = FreezeStep(FreezeMode.Suspend, "pm suspend --user $user $pkg && am force-stop --user $user $pkg")
        val hideApi = installerHide?.let { FreezeStep(FreezeMode.Hide, "am force-stop --user $user $pkg ; $it") }
        val hideCli = FreezeStep(FreezeMode.Hide, "am force-stop --user $user $pkg ; pm uninstall -k --user $user $pkg")
        return when (mode) {
            FreezeMode.Auto -> if (system) listOfNotNull(disable, hideApi, suspend) else listOf(disable, suspend)
            FreezeMode.Disable -> listOf(disable)
            FreezeMode.Suspend -> listOf(suspend)
            FreezeMode.Hide -> listOfNotNull(hideApi, hideCli)
        }
    }

    /** Undoes every freeze mode; each part is harmless when that mode was not used. */
    fun unfreezeCommand(pkg: String, user: Int = 0): String =
        "pm enable --user $user $pkg 2>/dev/null ; pm unsuspend --user $user $pkg 2>/dev/null ; cmd package install-existing --user $user $pkg 2>/dev/null ; echo done"

    /** Whether the package state read back shows [mode] took effect. */
    fun took(mode: FreezeMode, enabled: Boolean, suspended: Boolean, installed: Boolean): Boolean = when (mode) {
        FreezeMode.Disable -> !enabled
        FreezeMode.Suspend -> suspended
        FreezeMode.Hide -> !installed
        FreezeMode.Auto -> !enabled || suspended || !installed
    }

    /** A plain-language reason for a refused command, with the Xiaomi-specific fix when it is that. */
    fun explain(output: String): String? = when {
        output.contains("SecurityException") || output.contains("Permission Denial") || output.contains("not allowed") ->
            "系统拒绝了（小米/澎湃 OS 常见）：开发者选项里打开「USB 调试（安全设置）」可放开，或在玩机 → 系统调节里把冻结方式改成「挂起」"
        output.contains("Unknown package") || output.contains("not found") -> "找不到这个应用"
        else -> null
    }

    /**
     * Packages that would brick the phone or cut off Hoshino itself. Freezing / uninstalling / clearing them is refused;
     * force-stop and background limits on them are still refused for the first group (system UI, launcher, settings).
     */
    val CRITICAL = setOf(
        "android", "com.android.systemui", "com.android.settings", "com.android.phone", "com.android.shell",
        "com.android.providers.settings", "com.android.providers.telephony", "com.android.providers.media",
        "com.android.providers.media.module", "com.google.android.providers.media.module", "com.android.packageinstaller",
        "com.google.android.packageinstaller", "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.inputmethod.latin", "com.miui.home", "com.mi.android.globallauncher", "com.android.launcher3",
        "com.miui.securitycenter", "com.lbe.security.miui", "com.android.nfc", "com.android.bluetooth",
        "com.android.networkstack", "com.google.android.networkstack", "com.android.keychain", "com.xiaomi.xmsf",
        "com.android.externalstorage", "com.android.documentsui", "com.android.server.telecom", "com.android.se",
        // HyperOS MIUI_CORE_APPS: the system itself refuses these, and hiding them can lock the phone.
        "com.android.updater", "com.xiaomi.market", "com.xiaomi.finddevice", "com.xiaomi.account", "com.miui.guardprovider",
        "moe.shizuku.privileged.api",
        "com.sec.android.app.launcher", "com.samsung.android.honeyboard", "com.samsung.android.knox.containercore",
        "com.oplus.launcher", "com.oplus.safecenter", "com.coloros.safecenter", "com.oppo.launcher",
        "com.bbk.launcher2", "com.vivo.permissionmanager", "com.iqoo.secure",
        "com.huawei.android.launcher", "com.hihonor.android.launcher", "com.huawei.systemmanager", "com.hihonor.systemmanager",
        "com.google.android.apps.nexuslauncher", "com.google.android.inputmethod.latin",
    )

    sealed class Verdict {
        data object Ok : Verdict()
        data class Refused(val reason: String) : Verdict()
        data class Warn(val reason: String) : Verdict()
    }

    fun check(action: Action, pkg: String, ownPackage: String, isSystem: Boolean, defaultLauncher: String? = null, defaultIme: String? = null): Verdict {
        if (!validPackage(pkg)) return Verdict.Refused("包名无效")
        val harmless = action in setOf(Action.Unfreeze, Action.Unsuspend, Action.AllowBackground, Action.Reinstall)
        if (harmless) return Verdict.Ok
        if (pkg == ownPackage) return Verdict.Refused("不能对 Hoshino 自己这么做")
        if (pkg in CRITICAL || pkg == defaultLauncher || pkg == defaultIme) return Verdict.Refused("这是系统关键组件（桌面、系统界面、设置、输入法等），动了可能无法开机或无法操作手机")
        if (isSystem && action in setOf(Action.Freeze, Action.Suspend, Action.UninstallKeep, Action.ClearData))
            return Verdict.Warn("这是系统应用。冻结或卸载后相关功能可能失效；出问题可以在「已冻结 / 已卸载」里恢复。")
        return Verdict.Ok
    }

    /** One line per package from `pm list packages -d` / `-u`. */
    fun parsePackageList(output: String): Set<String> =
        output.lineSequence().map { it.trim() }.filter { it.startsWith("package:") }.map { it.removePrefix("package:").substringBefore(' ').trim() }.filter(::validPackage).toSet()

    /** 动画缩放 0 / 0.5 / 1 / 1.5。 */
    fun animationScale(scale: Float): String {
        val s = scale.coerceIn(0f, 10f).toString()
        return "settings put global window_animation_scale $s; settings put global transition_animation_scale $s; settings put global animator_duration_scale $s"
    }

    fun density(dpi: Int?): String = if (dpi == null) "wm density reset" else "wm density ${dpi.coerceIn(120, 800)}"

    fun showTouches(on: Boolean) = "settings put system show_touches ${if (on) 1 else 0}"

    fun stayAwakeCharging(on: Boolean) = "settings put global stay_on_while_plugged_in ${if (on) 7 else 0}"
}

/** m2.15 Agent 可调用的系统开关与权限（纯函数，单测 AppTweaksTest）。 */
object SystemTweaks {
    val PERMISSIONS: Map<String, List<String>> = mapOf(
        "camera" to listOf("android.permission.CAMERA"),
        "microphone" to listOf("android.permission.RECORD_AUDIO"),
        "location" to listOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION", "android.permission.ACCESS_BACKGROUND_LOCATION"),
        "contacts" to listOf("android.permission.READ_CONTACTS", "android.permission.WRITE_CONTACTS", "android.permission.GET_ACCOUNTS"),
        "sms" to listOf("android.permission.READ_SMS", "android.permission.SEND_SMS", "android.permission.RECEIVE_SMS"),
        "phone" to listOf("android.permission.READ_PHONE_STATE", "android.permission.CALL_PHONE", "android.permission.READ_CALL_LOG", "android.permission.WRITE_CALL_LOG"),
        "storage" to listOf("android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE", "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO", "android.permission.READ_MEDIA_AUDIO"),
        "notifications" to listOf("android.permission.POST_NOTIFICATIONS"),
        "calendar" to listOf("android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR"),
        "body_sensors" to listOf("android.permission.BODY_SENSORS", "android.permission.ACTIVITY_RECOGNITION"),
        "nearby_devices" to listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT", "android.permission.NEARBY_WIFI_DEVICES"),
    )
    /** Special access granted through app-ops rather than runtime permissions. */
    val APPOPS = mapOf("overlay" to "SYSTEM_ALERT_WINDOW", "install_apps" to "REQUEST_INSTALL_PACKAGES")

    fun permissionCommand(pkg: String, permission: String, grant: Boolean, user: Int = 0): String? {
        if (!AppTweaks.validPackage(pkg)) return null
        APPOPS[permission]?.let { op -> return "cmd appops set --user $user $pkg $op ${if (grant) "allow" else "ignore"}" }
        val perms = PERMISSIONS[permission] ?: return null
        val verb = if (grant) "grant" else "revoke"
        // Undeclared permissions make pm fail: run each separately and ignore those; app-ops follow the runtime state.
        return perms.joinToString(" ; ") { "pm $verb --user $user $pkg $it 2>/dev/null" } + " ; echo done"
    }

    private fun onOff(v: String?): Boolean? = when (v?.trim()?.lowercase()) {
        "on", "true", "1", "yes", "enable", "enabled", "开", "打开", "开启" -> true
        "off", "false", "0", "no", "disable", "disabled", "关", "关闭" -> false
        else -> null
    }

    sealed class Plan {
        data class Shell(val command: String) : Plan()
        /** Volume is set through AudioManager in the app (stream, percent). */
        data class Volume(val stream: Int, val percent: Int) : Plan()
        data class Invalid(val reason: String) : Plan()
    }

    fun plan(setting: String, value: String?): Plan {
        val b = onOff(value)
        fun need() = Plan.Invalid("「$setting」需要 value：on 或 off")
        return when (setting) {
            "wifi" -> b?.let { Plan.Shell("cmd wifi set-wifi-enabled ${if (it) "enabled" else "disabled"} || svc wifi ${if (it) "enable" else "disable"}") } ?: need()
            "bluetooth" -> b?.let { Plan.Shell("cmd bluetooth_manager ${if (it) "enable" else "disable"} || svc bluetooth ${if (it) "enable" else "disable"}") } ?: need()
            "mobile_data" -> b?.let { Plan.Shell("svc data ${if (it) "enable" else "disable"}") } ?: need()
            "airplane" -> b?.let { Plan.Shell("cmd connectivity airplane-mode ${if (it) "enable" else "disable"}") } ?: need()
            "location" -> b?.let { Plan.Shell("cmd location set-location-enabled $it") } ?: need()
            "nfc" -> b?.let { Plan.Shell("svc nfc ${if (it) "enable" else "disable"}") } ?: need()
            "battery_saver" -> b?.let { Plan.Shell("cmd power set-mode ${if (it) 1 else 0}") } ?: need()
            "auto_brightness" -> b?.let { Plan.Shell("settings put system screen_brightness_mode ${if (it) 1 else 0}") } ?: need()
            "rotation" -> b?.let { Plan.Shell("settings put system accelerometer_rotation ${if (it) 1 else 0}") } ?: need()
            "show_touches" -> b?.let { Plan.Shell(AppTweaks.showTouches(it)) } ?: need()
            "stay_awake_charging" -> b?.let { Plan.Shell(AppTweaks.stayAwakeCharging(it)) } ?: need()
            "dnd" -> when (value?.trim()?.lowercase()) {
                "off", "关", "关闭", "false" -> Plan.Shell("cmd notification set_dnd off")
                "priority", "on", "开", "true" -> Plan.Shell("cmd notification set_dnd priority")
                "alarms" -> Plan.Shell("cmd notification set_dnd alarms")
                "silence", "none", "total" -> Plan.Shell("cmd notification set_dnd none")
                else -> Plan.Invalid("dnd 的 value：off / priority / alarms / silence")
            }
            "dark_mode" -> when (value?.trim()?.lowercase()) {
                "auto" -> Plan.Shell("cmd uimode night auto")
                else -> b?.let { Plan.Shell("cmd uimode night ${if (it) "yes" else "no"}") } ?: Plan.Invalid("dark_mode 的 value：on / off / auto")
            }
            "brightness" -> value?.trim()?.removeSuffix("%")?.toIntOrNull()?.coerceIn(0, 100)?.let { p ->
                Plan.Shell("settings put system screen_brightness_mode 0 ; settings put system screen_brightness ${(p * 255 + 50) / 100}")
            } ?: Plan.Invalid("brightness 的 value：0-100")
            "volume_media", "volume_ring", "volume_alarm" -> value?.trim()?.removeSuffix("%")?.toIntOrNull()?.coerceIn(0, 100)?.let { p ->
                Plan.Volume(when (setting) { "volume_ring" -> 2; "volume_alarm" -> 4; else -> 3 }, p)
            } ?: Plan.Invalid("$setting 的 value：0-100")
            "screen_timeout" -> value?.trim()?.toIntOrNull()?.coerceIn(10, 24 * 3600)?.let { Plan.Shell("settings put system screen_off_timeout ${it * 1000}") } ?: Plan.Invalid("screen_timeout 的 value：秒数")
            "density" -> when (val v = value?.trim()?.lowercase()) {
                null, "", "reset", "default", "默认" -> Plan.Shell(AppTweaks.density(null))
                else -> v.toIntOrNull()?.let { Plan.Shell(AppTweaks.density(it)) } ?: Plan.Invalid("density 的 value：dpi 数字或 reset")
            }
            "animation" -> value?.trim()?.removeSuffix("x")?.toFloatOrNull()?.let { Plan.Shell(AppTweaks.animationScale(it)) } ?: Plan.Invalid("animation 的 value：0 / 0.5 / 1 / 1.5")
            "refresh_rate" -> when (val v = value?.trim()?.lowercase()) {
                "reset", "default", "auto" -> Plan.Shell("settings delete system peak_refresh_rate ; settings delete system min_refresh_rate ; echo ok")
                "max" -> Plan.Shell("settings put system peak_refresh_rate 1000 ; settings put system min_refresh_rate 1000")
                else -> v?.removeSuffix("hz")?.toIntOrNull()?.takeIf { it in 30..240 }?.let { Plan.Shell("settings put system peak_refresh_rate $it ; settings put system min_refresh_rate $it") }
                    ?: Plan.Invalid("refresh_rate 的 value：60 / 90 / 120 / max / reset")
            }
            "lock_screen" -> Plan.Shell("input keyevent 223")
            else -> Plan.Invalid("不支持的设置：$setting")
        }
    }

    fun stateSuffix(frozen: Boolean, suspended: Boolean, installed: Boolean): List<String> = buildList {
        if (!installed) add("uninstalled(restorable)")
        if (frozen) add("frozen")
        if (suspended) add("suspended")
    }
}
