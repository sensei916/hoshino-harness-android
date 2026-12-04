package app.hoshino.harness.phone

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Process
import android.provider.Settings
import android.view.Display
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object SceneTuning {
    enum class Profile(val label: String, val animation: Float, val refresh: String) {
        Fast("快速响应", 0.5f, "maximum"),
        Balanced("均衡流畅", 1f, "default"),
        Battery("省电", 0.5f, "minimum"),
        Gaming("游戏稳帧", 0.5f, "fixed"),
    }

    private data class Setting(val scope: String, val name: String)
    private val animation = listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
        .map { Setting("global", it) }
    private val minimum = Setting("system", "min_refresh_rate")
    private val peak = Setting("system", "peak_refresh_rate")
    private val settings = animation + minimum + peak
    private val gate = Mutex()
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tuning_profile", Context.MODE_PRIVATE)

    private fun read(ctx: Context, setting: Setting): String? =
        if (setting.scope == "global") Settings.Global.getString(ctx.contentResolver, setting.name)
        else Settings.System.getString(ctx.contentResolver, setting.name)

    private fun allowed(value: String?): Boolean = value == null ||
        value.matches(Regex("[0-9]{1,4}(?:\\.[0-9]{1,6})?")) && value.toFloat() in 0f..1000f

    suspend fun call(ctx: Context, body: JSONObject): JSONObject = gate.withLock {
        withContext(Dispatchers.IO) {
            val action = body.optString("action")
            if (action == "compile") {
                val pkg = body.optString("package")
                val mode = body.optString("profile", "speed-profile")
                if (!AppTweaks.validPackage(pkg) || pkg == ctx.packageName || pkg in AppTweaks.CRITICAL ||
                    Process.myUid() / 100_000 != 0 || mode !in setOf("speed-profile", "everything") ||
                    TweaksRunner.state(ctx, pkg)?.installed != true) return@withContext result(false, "请选择已安装的非关键应用和编译档位。")
                val run = TweaksRunner.run(ctx, "cmd package compile -m $mode -f $pkg")
                return@withContext result(run.ok && run.output.lineSequence().any { it.trim() == "Success" },
                    if (run.ok && run.output.lineSequence().any { it.trim() == "Success" }) "系统已报告编译成功。" else "系统没有确认编译成功。")
            }
            val current = settings.associateWith { read(ctx, it) }
            if (action == "list") return@withContext JSONObject().put("ok", true)
                .put("profiles", JSONArray(Profile.entries.map { JSONObject().put("id", it.name.lowercase()).put("label", it.label) }))
                .put("has_snapshot", prefs(ctx).contains("snapshot"))
            if (Process.myUid() / 100_000 != 0 || current.values.any { !allowed(it) }) {
                return@withContext result(false, "当前用户或设置状态不能安全修改。")
            }
            when (action) {
                "restore" -> {
                    val snapshot = prefs(ctx).getString("snapshot", null)?.let(::JSONObject)
                        ?: return@withContext result(false, "还没有可恢复的调优快照。")
                    val values = settings.associateWith { field -> snapshot.optString(field.name).ifBlank { null } }
                    if (values.values.any { !allowed(it) }) return@withContext result(false, "调优快照无法读取。")
                    val restored = restore(ctx, values)
                    if (restored) prefs(ctx).edit().remove("snapshot").commit()
                    result(restored, if (restored) "已核对并恢复调优设置。" else "部分设置未恢复，快照仍可重试。")
                }
                "apply" -> {
                    val profile = Profile.entries.firstOrNull { it.name.equals(body.optString("profile"), true) }
                        ?: return@withContext result(false, "请选择调优档位。")
                    val display = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
                    val rates = display?.supportedModes.orEmpty().map { it.refreshRate.toInt() }.filter { it in 30..360 }.distinct().sorted()
                    val recommended = when (profile.refresh) {
                        "default" -> null
                        "minimum" -> rates.firstOrNull()
                        else -> rates.lastOrNull()
                    }
                    if (profile != Profile.Balanced && recommended == null) return@withContext result(false, "系统没有提供可用的刷新率。")
                    val target = animation.associateWith<Setting, String?> { profile.animation.toString() }.toMutableMap()
                    target[minimum] = recommended?.toString()?.takeIf { profile == Profile.Gaming }
                    target[peak] = recommended?.toString()
                    if (!prefs(ctx).contains("snapshot")) {
                        val previous = JSONObject().apply { current.forEach { (setting, value) -> put(setting.name, value.orEmpty()) } }
                        if (!prefs(ctx).edit().putString("snapshot", previous.toString()).commit()) {
                            return@withContext result(false, "保存调优快照失败。")
                        }
                    }
                    var applied = false
                    try { applied = restore(ctx, target) }
                    finally { if (!applied) withContext(NonCancellable) { restore(ctx, current) } }
                    result(applied, if (applied) "已应用${profile.label}并核对系统设置。" else "部分设置未生效。已尝试还原。")
                }
                else -> result(false, "不支持这项调优操作。")
            }
        }
    }

    private suspend fun restore(ctx: Context, settings: Map<Setting, String?>): Boolean {
        var ok = true
        for ((setting, value) in settings) {
            if (same(read(ctx, setting), value)) continue
            val change = if (value == null) "delete ${setting.scope} ${setting.name}" else "put ${setting.scope} ${setting.name} $value"
            if (!TweaksRunner.run(ctx, "settings $change").ok || !same(read(ctx, setting), value)) ok = false
        }
        return ok
    }

    private fun same(read: String?, target: String?): Boolean =
        read == target || read != null && target != null && read.toFloatOrNull() == target.toFloatOrNull()

    private fun result(ok: Boolean, detail: String) = JSONObject().put("ok", ok).put(if (ok) "state" else "error", detail)
}
