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
            Action.Unfreeze -> "pm enable --user $user $pkg"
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

    /** 冻结后再打开：先解冻，再从启动器拉起。 */
    fun launchCommand(pkg: String, user: Int = 0): String? =
        if (!validPackage(pkg)) null else "pm enable --user $user $pkg >/dev/null; monkey -p $pkg -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; echo ok"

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
        "moe.shizuku.privileged.api",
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
