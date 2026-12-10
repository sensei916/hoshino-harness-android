package app.hoshino.harness.core

import android.app.admin.DevicePolicyManager
import android.content.Context

/** Reports Android provisioning; it must never become a privileged execution route. */
internal object ManagedPolicyStatus {
    private const val DHIZUKU = "com.rosan.dhizuku"

    enum class Role(val label: String) {
        DeviceOwner("设备所有者"),
        ProfileOwner("工作资料所有者"),
        NotOwner("不是设备或工作资料所有者"),
        Unknown("系统未提供可核对的状态"),
    }

    data class Snapshot(val hoshino: Role, val dhizuku: Role)
    val unknown = Snapshot(Role.Unknown, Role.Unknown)

    internal fun inspect(app: String, isDeviceOwner: (String) -> Boolean?, isProfileOwner: (String) -> Boolean?): Snapshot {
        fun role(pkg: String): Role {
            val device = isDeviceOwner(pkg)
            if (device == true) return Role.DeviceOwner
            val profile = isProfileOwner(pkg)
            return when {
                profile == true -> Role.ProfileOwner
                device == false && profile == false -> Role.NotOwner
                else -> Role.Unknown
            }
        }
        return Snapshot(role(app), role(DHIZUKU))
    }

    fun read(context: Context): Snapshot {
        val policy = runCatching { context.getSystemService(DevicePolicyManager::class.java) }.getOrNull() ?: return unknown
        return inspect(context.packageName,
            { runCatching { policy.isDeviceOwnerApp(it) }.getOrNull() },
            { runCatching { policy.isProfileOwnerApp(it) }.getOrNull() })
    }
}
