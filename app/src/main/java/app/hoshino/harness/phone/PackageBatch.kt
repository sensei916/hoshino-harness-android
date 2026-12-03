package app.hoshino.harness.phone

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** The most recent reversible batch is committed to disk before any package changes. */
internal object PackageBatch {
    private val mutex = Mutex()
    private val commands = mapOf(
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT to "default-state",
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED to "enable",
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED to "disable",
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER to "disable-user",
        PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED to "disable-until-used",
    )
    private val opModes = setOf("default", "allow", "ignore", "deny", "foreground")
    private val buckets = setOf(5, 10, 20, 30, 40, 45, 50)
    private val actions = setOf(
        AppTweaks.Action.Freeze, AppTweaks.Action.Unfreeze, AppTweaks.Action.Suspend, AppTweaks.Action.Unsuspend,
        AppTweaks.Action.RestrictBackground, AppTweaks.Action.AllowBackground,
    )

    private data class Snapshot(
        val pkg: String, val enabled: Int, val suspended: Boolean, val mode: String?, val bucket: Int?,
    )

    private fun prefs(context: Context) = context.getSharedPreferences("tweak-batches", Context.MODE_PRIVATE)
    fun hasSnapshot(context: Context) = prefs(context).contains("snapshot")

    private suspend fun capture(context: Context, pkg: String, background: Boolean): Snapshot? {
        if (!AppTweaks.validPackage(pkg)) return null
        val state = TweaksRunner.state(context, pkg)?.takeIf { it.installed } ?: return null
        val enabled = runCatching { context.packageManager.getApplicationEnabledSetting(pkg) }.getOrNull()
            ?.takeIf { it in commands } ?: return null
        if (!background) return Snapshot(pkg, enabled, state.suspended, null, null)
        val op = TweaksRunner.run(context, "cmd appops get --user 0 $pkg RUN_ANY_IN_BACKGROUND")
        val bucket = TweaksRunner.run(context, "am get-standby-bucket --user 0 $pkg")
        if (!op.ok || !bucket.ok) return null
        val mode = if (op.output == "No operations.") "default" else {
            Regex("^RUN_ANY_IN_BACKGROUND: ([a-z]+)(?:;|$)", RegexOption.MULTILINE)
                .find(op.output)?.groupValues?.get(1)
        }
        return Snapshot(pkg, enabled, state.suspended, mode?.takeIf { it in opModes } ?: return null,
            bucket.output.toIntOrNull()?.takeIf { it in buckets } ?: return null)
    }

    fun isReversible(action: AppTweaks.Action) = action in actions

    suspend fun run(
        context: Context, action: AppTweaks.Action, packages: List<String>,
        permitted: (String) -> Boolean,
    ): List<Pair<String, TweaksRunner.Result>> = mutex.withLock {
        withContext(Dispatchers.IO) {
            val targets = packages.distinct()
            if (!isReversible(action) || Process.myUid() / 100_000 != 0) {
                return@withContext targets.map { it to TweaksRunner.Result(false, "当前用户或批量操作无法生成可恢复快照") }
            }
            val background = action in setOf(AppTweaks.Action.RestrictBackground, AppTweaks.Action.AllowBackground)
            val snapshots = targets.mapNotNull { if (permitted(it)) capture(context, it, background) else null }
            if (snapshots.size != targets.size) {
                return@withContext targets.map { it to TweaksRunner.Result(false, "有应用受保护或读不到原状态，已取消整批操作") }
            }
            val rows = JSONArray()
            snapshots.forEach { saved ->
                rows.put(JSONObject().put("pkg", saved.pkg).put("enabled", saved.enabled)
                    .put("suspended", saved.suspended).put("mode", saved.mode).put("bucket", saved.bucket))
            }
            if (!prefs(context).edit().putString("snapshot", rows.toString()).commit()) {
                return@withContext targets.map { it to TweaksRunner.Result(false, "保存还原点失败，已取消整批操作") }
            }
            PhoneConsent.of(context).audit("tweak batch ${action.name} packages=${targets.size}")
            targets.map { pkg -> pkg to TweaksRunner.act(context, action, pkg) }
        }
    }

    suspend fun restore(context: Context, permitted: (String) -> Boolean): TweaksRunner.Result = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (Process.myUid() / 100_000 != 0) return@withContext TweaksRunner.Result(false, "仅初始用户可恢复")
            val rows = prefs(context).getString("snapshot", null)?.let { runCatching { JSONArray(it) }.getOrNull() }
                ?: return@withContext TweaksRunner.Result(false, "找不到可读取的还原点")
            val failed = mutableListOf<String>()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val pkg = row.getString("pkg")
                val enabled = row.getInt("enabled")
                val suspended = row.getBoolean("suspended")
                val mode = if (row.has("mode")) row.getString("mode") else null
                val bucket = if (row.has("bucket")) row.getInt("bucket") else null
                val command = commands[enabled]
                if (!AppTweaks.validPackage(pkg) || !permitted(pkg) || command == null ||
                    (mode != null && (mode !in opModes || bucket !in buckets))) {
                    failed += pkg
                    continue
                }
                if (mode != null) {
                    TweaksRunner.run(context, "cmd appops set --user 0 $pkg RUN_ANY_IN_BACKGROUND $mode")
                    TweaksRunner.run(context, "am set-standby-bucket --user 0 $pkg $bucket")
                } else {
                    if (TweaksRunner.state(context, pkg)?.installed != true) {
                        TweaksRunner.run(context, "cmd package install-existing --user 0 $pkg")
                    }
                    TweaksRunner.run(context, "pm $command --user 0 $pkg")
                    val suspension = if (suspended) "suspend" else "unsuspend"
                    TweaksRunner.run(context, "pm $suspension --user 0 $pkg")
                }
                val actual = capture(context, pkg, mode != null)
                if (actual != Snapshot(pkg, enabled, suspended, mode, bucket)) failed += pkg
            }
            PhoneConsent.of(context).audit("tweak batch restore packages=${rows.length()} failed=${failed.size}")
            if (failed.isNotEmpty()) return@withContext TweaksRunner.Result(false, "恢复失败 ${failed.size} 项，可重试\n${failed.take(5).joinToString("\n")}")
            if (!prefs(context).edit().remove("snapshot").commit()) {
                return@withContext TweaksRunner.Result(false, "已恢复应用状态，未能删除本地还原点")
            }
            TweaksRunner.Result(true, "已恢复 ${rows.length()} 个应用并核对状态")
        }
    }
}
