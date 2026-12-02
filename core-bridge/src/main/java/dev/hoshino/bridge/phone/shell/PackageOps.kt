package dev.hoshino.bridge.phone.shell

import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.VersionedPackage
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * m2.17 一次性进程：以 shell uid（Shizuku / 内置无线调试助手执行 `app_process`）调用系统安装器接口，冻结澎湃 OS 的系统应用。
 *
 * 澎湃 OS（HyperOS 2–4）里：
 *  - `pm disable-user` 对 uid 2000 + 系统应用一律抛 `Cannot disable system packages`（PackageManagerServiceImpl.canBeDisabled）；
 *  - `pm uninstall -k --user 0` 的「only root can delete system app for a particular user」只写在 PackageManagerShellCommand 里；
 *  - 同一件事走 `IPackageInstaller.uninstall()`（Canta、黑阈新版的做法）不经过那道检查，HyperOS 4.0 实测可用，
 *    `cmd package install-existing` 一键恢复。我们带 DELETE_KEEP_DATA，只对当前用户隐藏、保留数据。
 *
 * 用法：`CLASSPATH=<apk> app_process /system/bin dev.hoshino.bridge.phone.shell.PackageOps uninstall-keep <pkg> [user]`
 * 输出一行 `status=<PackageInstaller.STATUS_*> message=<…>`；0 = 成功。
 */
object PackageOps {
    const val MAIN = "dev.hoshino.bridge.phone.shell.PackageOps"
    private const val DELETE_KEEP_DATA = 0x00000001

    fun command(apkPath: String, pkg: String, user: Int = 0): String =
        "CLASSPATH=${HelperHandoff.quote(apkPath)} app_process /system/bin $MAIN uninstall-keep ${HelperHandoff.quote(pkg)} $user 2>&1"

    /** Parses the one result line; null when the line is missing. */
    fun parse(output: String): Pair<Int, String>? {
        val line = output.lineSequence().lastOrNull { it.startsWith("status=") } ?: return null
        val code = line.substringAfter("status=").substringBefore(' ').toIntOrNull() ?: return null
        return code to line.substringAfter("message=", "").trim()
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val result = runCatching {
            require(args.size >= 2 && args[0] == "uninstall-keep") { "usage: uninstall-keep <pkg> [user]" }
            uninstallKeepData(args[1], args.getOrNull(2)?.toIntOrNull() ?: 0)
        }.getOrElse { -100 to (it.javaClass.simpleName + ": " + (it.message ?: "")) }
        println("status=${result.first} message=${result.second.replace('\n', ' ')}")
        System.exit(if (result.first == PackageInstaller.STATUS_SUCCESS) 0 else 1)
    }

    private fun uninstallKeepData(pkg: String, user: Int): Pair<Int, String> {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "package") as IBinder
        val pm = Class.forName("android.content.pm.IPackageManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
        val installer = pm.javaClass.getMethod("getPackageInstaller").invoke(pm)!!
        val receiver = StatusReceiver()
        val sender = IntentSender::class.java.getDeclaredConstructor(IBinder::class.java).apply { isAccessible = true }.newInstance(receiver)
        val uninstall = installer.javaClass.methods.first { it.name == "uninstall" && it.parameterTypes.size == 5 && it.parameterTypes[0] == VersionedPackage::class.java }
        uninstall.invoke(installer, VersionedPackage(pkg, PackageManager.VERSION_CODE_HIGHEST), "com.android.shell", DELETE_KEEP_DATA, sender, user)
        if (!receiver.done.await(20, TimeUnit.SECONDS)) return -101 to "timeout"
        return receiver.status to receiver.message
    }

    /** Minimal IIntentSender: the installer reports the result through send(); we only read the status extras. */
    private class StatusReceiver : Binder() {
        val done = CountDownLatch(1)
        @Volatile var status = -102
        @Volatile var message = ""

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == INTERFACE_TRANSACTION) { reply?.writeString(DESCRIPTOR); return true }
            runCatching {
                data.enforceInterface(DESCRIPTOR)
                data.readInt() // result code
                val intent = if (data.readInt() != 0) Intent.CREATOR.createFromParcel(data) else null
                status = intent?.getIntExtra(PackageInstaller.EXTRA_STATUS, -103) ?: -104
                message = intent?.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
            }
            done.countDown()
            return true
        }

        companion object { const val DESCRIPTOR = "android.content.IIntentSender" }
    }
}
