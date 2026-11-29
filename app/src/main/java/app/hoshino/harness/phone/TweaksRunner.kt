package app.hoshino.harness.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import dev.hoshino.bridge.phone.shell.PhoneServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * m2.14 玩机工具箱执行器：命令经 [PhoneServices]（Shizuku 优先，其次内置无线调试助手，均为 shell uid）执行；
 * 每次系统改动写进本机审计日志（PhoneConsent.audit，不含输出）。
 */
object TweaksRunner {
    data class Result(val ok: Boolean, val output: String)

    suspend fun run(ctx: Context, command: String): Result = withContext(Dispatchers.IO) {
        // m2.15: rooted phones can opt in to run every tweak as root (higher than shell: e.g. protected settings, other users).
        if (RootShell.enabled(ctx) && RootShell.available()) {
            val r = RootShell.exec(command)
            PhoneConsent.of(ctx).audit("tweak(root) exit=${r.first} " + command.take(120))
            if (r.first != -2) return@withContext Result(r.first == 0 && !r.second.contains("Exception") && !r.second.contains("Failure"), r.second.trim())
        }
        val shell = runCatching { PhoneServices.of(ctx).ensure() }.getOrNull()
            ?: return@withContext Result(false, "系统通道未就绪：到 设置 → 设置手机操作 配对内置无线调试助手，或启动并授权 Shizuku")
        val b = runCatching { shell.runCommand(command) }.getOrNull() ?: return@withContext Result(false, "执行失败（通道断开）")
        val code = b.getInt("exitCode", -1)
        val out = b.getString("output").orEmpty().trim()
        PhoneConsent.of(ctx).audit("tweak exit=$code " + command.take(120))
        val failed = code != 0 || out.contains("Exception") || out.contains("Error:") || out.contains("Failure")
        Result(!failed, out)
    }

    suspend fun act(ctx: Context, action: AppTweaks.Action, pkg: String): Result {
        val cmd = AppTweaks.command(action, pkg) ?: return Result(false, "包名无效")
        return run(ctx, cmd)
    }

    suspend fun disabledPackages(ctx: Context): Set<String> = run(ctx, "pm list packages -d").let { if (it.ok) AppTweaks.parsePackageList(it.output) else emptySet() }
}

/**
 * 「自动冻结」列表：一键冻结全部、锁屏后自动冻结（Hail / 冰箱类玩法）。列表存在本机 prefs，可导出导入（每行一个包名）。
 */
class AutoFreeze private constructor(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("tweaks", Context.MODE_PRIVATE)
    private val _list = MutableStateFlow(prefs.getStringSet("autoFreeze", emptySet()).orEmpty().toSortedSet().toList())
    val list: StateFlow<List<String>> = _list.asStateFlow()
    private val _onScreenOff = MutableStateFlow(prefs.getBoolean("freezeOnScreenOff", false))
    val onScreenOff: StateFlow<Boolean> = _onScreenOff.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun toggle(pkg: String, on: Boolean) = save(if (on) _list.value + pkg else _list.value - pkg)
    fun replace(pkgs: Collection<String>) = save(pkgs.filter(AppTweaks::validPackage))
    private fun save(v: Collection<String>) { val s = v.toSortedSet(); prefs.edit().putStringSet("autoFreeze", s).apply(); _list.value = s.toList() }
    fun setOnScreenOff(on: Boolean) { prefs.edit().putBoolean("freezeOnScreenOff", on).apply(); _onScreenOff.value = on }
    fun export(): String = _list.value.joinToString("\n")

    /** Freezes every listed app that is not frozen yet. Returns (frozen, failed). */
    suspend fun freezeAll(): Pair<Int, Int> {
        val already = TweaksRunner.disabledPackages(ctx)
        var ok = 0; var bad = 0
        for (p in _list.value) {
            if (p in already) continue
            if (AppTweaks.check(AppTweaks.Action.Freeze, p, ctx.packageName, isSystem = false) is AppTweaks.Verdict.Refused) { bad++; continue }
            if (TweaksRunner.act(ctx, AppTweaks.Action.Freeze, p).ok) ok++ else bad++
        }
        return ok to bad
    }

    private var installed = false
    /** Registered once from the application: SCREEN_OFF → freeze the list (only when the user turned it on). */
    @Synchronized fun install() {
        if (installed) return
        installed = true
        runCatching {
            ctx.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    if (!_onScreenOff.value || _list.value.isEmpty()) return
                    val pending = goAsync()
                    scope.launch { try { freezeAll() } finally { pending.finish() } }
                }
            }, IntentFilter(Intent.ACTION_SCREEN_OFF))
        }
    }

    companion object {
        @Volatile private var instance: AutoFreeze? = null
        fun of(context: Context): AutoFreeze = instance ?: synchronized(this) { instance ?: AutoFreeze(context.applicationContext).also { instance = it } }
    }
}


/** m2.15 可选 root 通道：设备已 root（Magisk/KernelSU/APatch）且用户在玩机工具箱里打开时，玩机命令以 root 执行；否则走 shell 权限。 */
object RootShell {
    private val SU = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su")
    fun available(): Boolean = SU.any { java.io.File(it).exists() }
    fun enabled(ctx: Context) = ctx.getSharedPreferences("tweaks", Context.MODE_PRIVATE).getBoolean("useRoot", false)
    fun setEnabled(ctx: Context, on: Boolean) = ctx.getSharedPreferences("tweaks", Context.MODE_PRIVATE).edit().putBoolean("useRoot", on).apply()

    /** (exitCode, output); exitCode -2 means su could not start (caller falls back to the shell channel). */
    fun exec(command: String, timeoutMs: Long = 20_000): Pair<Int, String> {
        val p = runCatching { ProcessBuilder("su", "-c", command).redirectErrorStream(true).start() }.getOrElse { return -2 to "su 不可用" }
        val out = StringBuilder()
        val reader = Thread { runCatching { p.inputStream.bufferedReader().use { r -> val buf = CharArray(4096); while (true) { val n = r.read(buf); if (n < 0) break; if (out.length < 64_000) out.append(buf, 0, n) } } } }.apply { start() }
        val done = p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        if (!done) { p.destroyForcibly(); return -1 to "超时" }
        reader.join(1000)
        return p.exitValue() to out.toString()
    }
}
