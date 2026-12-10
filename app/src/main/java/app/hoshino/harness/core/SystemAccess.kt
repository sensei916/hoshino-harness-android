package app.hoshino.harness.core

enum class SystemAccessRoute(val label: String) {
    None("未就绪"), Shizuku("Shizuku"),
}

object SystemAccess {
    const val REQUIREMENT = "需要独立运行并授权的 Shizuku"
    const val UNAVAILABLE = "外部 Shizuku 未运行或未授权；此版本没有内置调试通道"
    const val ENABLE_FIRST = "完全访问需要你手动启动并授权 Shizuku"
    const val SESSION_NOT_FULL_ACCESS = "系统命令仅允许在已授权的完全访问会话中执行（在输入框权限里手动开启完全访问）"

    fun route(shizukuReady: Boolean): SystemAccessRoute =
        if (shizukuReady) SystemAccessRoute.Shizuku else SystemAccessRoute.None

    fun authorized(route: SystemAccessRoute) = route != SystemAccessRoute.None

    /**
     * Whether a system-shell callback may run for this session. The kernel's own session tier (already gated by
     * the 'system-access' check when it was set) is authoritative when the kernel reports it; the local row is a
     * cache that can lag behind (e.g. the first turn of a new session sends the composer's tier). A kernel that
     * reports another tier always refuses, whatever the local row says.
     */
    fun sessionAllowsSystemShell(localTier: PermissionTier?, kernelTier: String?): Boolean =
        if (!kernelTier.isNullOrEmpty()) kernelTier == PermissionTier.FullAccess.key else localTier == PermissionTier.FullAccess

}
