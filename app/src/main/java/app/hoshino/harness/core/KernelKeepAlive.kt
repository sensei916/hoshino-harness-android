package app.hoshino.harness.core

import android.content.Context
import dev.hoshino.bridge.NativeKernel
import org.json.JSONObject

/**
 * m2.22 后台保活：App 退到后台后内核再留多久。默认「一直」（与以前相同：前台服务在，内核就在；重进直接复用，0 等待）。
 * 选了时长则后台空闲（没有会话在跑、没有排队消息）满这么久后停掉内核与前台服务，省电；下次打开走一次加速冷启动。
 */
object KernelKeepAlive {
    enum class Option(val key: String, val label: String, val idleMs: Long?) {
        Always("always", "一直", null),
        TwoHours("2h", "2 小时", 2 * 60 * 60_000L),
        HalfHour("30m", "30 分钟", 30 * 60_000L),
        TenMinutes("10m", "10 分钟", 10 * 60_000L),
        OnExit("exit", "退出即停", 15_000L);
        companion object { fun of(key: String?) = entries.firstOrNull { it.key == key } ?: Always }
    }
    private fun prefs(context: Context) = context.getSharedPreferences("hoshino-startup", Context.MODE_PRIVATE)
    fun option(context: Context) = Option.of(prefs(context).getString("keep-alive", null))
    fun set(context: Context, option: Option) { prefs(context).edit().putString("keep-alive", option.key).apply() }

    /** 纯判断：后台空闲是否已满时长。前台、忙碌或「一直」永不停。 */
    fun shouldStop(option: Option, backgroundSince: Long?, now: Long, busy: Boolean): Boolean {
        val limit = option.idleMs ?: return false
        if (busy || backgroundSince == null) return false
        return now - backgroundSince >= limit
    }

    /** 用户在通知里点了「停止」：之后进程再被拉起也不自动预热，直到用户自己打开 App。 */
    fun userStopped(context: Context) = prefs(context).getBoolean("user-stopped", false)
    fun setUserStopped(context: Context, value: Boolean) { prefs(context).edit().putBoolean("user-stopped", value).apply() }

    /** Application.onCreate 是否立刻在后台拉起内核（不等 Activity / 前台服务）。 */
    fun prewarmOnProcessStart(prewarm: Boolean, userStopped: Boolean, option: Option, safeMode: Boolean): Boolean =
        prewarm && !userStopped && option != Option.OnExit && !safeMode
}

/** 给设置页与 AI（self_inspect 的 kernelStartup）看的内核启动信息。 */
object KernelStartupInfo {
    fun forAgent(context: Context, runtime: NativeKernel): JSONObject {
        val fast = runtime.fastStart.load()
        val report = runtime.startupReport()
        return JSONObject()
            .put("phase", runtime.state.value.phase)
            .put("level", runtime.state.value.level.key)
            .put("levelLabel", runtime.state.value.level.label)
            .put("accelerationEnabled", fast.enabled)
            .put("nextLevel", fast.level.key)
            .put("failuresAtLevel", fast.failures)
            .put("keepAlive", KernelKeepAlive.option(context).key)
            .put("prewarm", KernelPrewarm.enabled(context))
            .put("summary", report?.optString("summary") ?: "")
            .put("last", report?.optJSONObject("last") ?: JSONObject())
            .put("history", report?.optJSONArray("history") ?: org.json.JSONArray())
            .put("reportPath", "/root/.hoshino/runtime/startup.json")
            .put("note", "Stages: rootfs check, old-process cleanup, proot spawn, node load, Node init, dsh plugins, loopback handshake, session sync. Acceleration: proot seccomp + Node compile cache; auto-falls back after 2 failed starts.")
    }
}
