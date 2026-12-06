package dev.hoshino.bridge

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * m2.22「秒连接」：内核冷启动的加速档位、启动计时与报告。纯逻辑（无 Android 依赖），由 [ProotKernelLauncher] 与
 * [NativeKernel] 使用，单测见 KernelStartupTest。
 *
 * 根因（docs/m2.22-instant-kernel.md）：proot 以前一直带 PROOT_NO_SECCOMP=1 启动，关掉了 proot 的 seccomp 加速，
 * 于是 node 的每一个系统调用（futex/mmap/read/close…，一次冷启动约 7 万次）都要经过 ptrace 停两次；
 * 另外每次都要重新解析编译约 1700 个 JS 模块。
 */
enum class KernelStartLevel(val key: String, val label: String) {
    /** seccomp 加速（proot 只拦路径类调用）+ Node 编译缓存 + 计时预加载。 */
    Fast("fast", "加速"),
    /** 与以前一样关闭 seccomp，但保留编译缓存与计时预加载。 */
    NoSeccomp("no-seccomp", "兼容（关 seccomp）"),
    /** 与 m2.21 完全相同的启动参数，最后的保底。 */
    Legacy("legacy", "旧版参数");
    companion object { fun of(key: String?) = entries.firstOrNull { it.key == key } ?: Fast }
}

/** 加速档位的持久状态：某档在就绪前连续失败 [FastStartPolicy.MAX_FAILURES] 次就降一档；换版本或用户点「重新尝试」回到加速档。 */
data class FastStartState(val level: KernelStartLevel = KernelStartLevel.Fast, val failures: Int = 0, val versionCode: Long = 0, val enabled: Boolean = true)

object FastStartPolicy {
    const val MAX_FAILURES = 2
    /** 本次启动用哪一档。用户关闭加速 → 旧版参数；APK 换了版本 → 重新从加速档试。 */
    fun choose(state: FastStartState, versionCode: Long): FastStartState = when {
        !state.enabled -> state.copy(level = KernelStartLevel.Legacy)
        state.versionCode != versionCode -> state.copy(level = KernelStartLevel.Fast, failures = 0, versionCode = versionCode)
        else -> state
    }
    /** 内核就绪：这一档可用，清零失败计数。 */
    fun onReady(state: FastStartState): FastStartState = state.copy(failures = 0)
    /** 就绪前退出 / 超时：计一次失败，连续够数降一档（旧版参数不再降）。 */
    fun onEarlyFailure(state: FastStartState, level: KernelStartLevel): FastStartState {
        if (!state.enabled || level != state.level) return state
        val failures = state.failures + 1
        if (failures < MAX_FAILURES || level == KernelStartLevel.Legacy) return state.copy(failures = failures)
        return state.copy(level = KernelStartLevel.entries[level.ordinal + 1], failures = 0)
    }
    fun reset(state: FastStartState) = state.copy(level = KernelStartLevel.Fast, failures = 0, enabled = true)
}

/** 每一档的 proot 环境变量与 node 参数。 */
object KernelLaunchPlan {
    const val GUEST_RUNTIME = "/root/.hoshino/runtime"
    const val GUEST_PRELOAD = "$GUEST_RUNTIME/hoshino-preload.mjs"
    const val GUEST_COMPILE_CACHE = "/root/.hoshino/cache/node-compile"
    /** proot 进程本身的环境：只有加速档去掉 PROOT_NO_SECCOMP（proot 源码：变量存在即关闭 seccomp，值是什么都一样）。 */
    fun prootEnvironment(level: KernelStartLevel): Map<String, String> =
        if (level == KernelStartLevel.Fast) emptyMap() else mapOf("PROOT_NO_SECCOMP" to "1")
    /** 传给 /usr/bin/env 的 guest 环境（追加在原有变量后）。 */
    fun guestEnvironment(level: KernelStartLevel, cacheKey: String? = null): List<String> =
        if (level == KernelStartLevel.Legacy) emptyList() else listOf("NODE_COMPILE_CACHE=$GUEST_COMPILE_CACHE" + (cacheKey?.let { "/$it" } ?: ""))
    /**
     * M3.5：编译缓存按「App 版本 / ABI / 内核指纹」分目录，换任何一个都用新目录，旧目录在启动时清掉；
     * 永远不会把上一版内核或另一种 ABI 编出来的字节码喂给这一版。
     */
    fun compileCacheKey(appVersion: Long, abi: String, kernelFingerprint: String): String {
        val safeAbi = abi.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "abi" }
        val print = kernelFingerprint.filter { it.isLetterOrDigit() }.take(16).ifEmpty { "none" }
        return "v$appVersion-$safeAbi-$print"
    }
    /** node 自身参数（放在入口脚本之前）。 */
    fun nodeArguments(level: KernelStartLevel, preloadAvailable: Boolean): List<String> =
        if (level == KernelStartLevel.Legacy || !preloadAvailable) emptyList() else listOf("--import", GUEST_PRELOAD)

    /**
     * 计时预加载（不属于 dsh，也不改 dsh）：记下 node 进程起点与预加载执行时刻，并定时把编译缓存刷到磁盘——
     * 内核通常随 App 进程被 SIGKILL 结束，Node 只在正常退出时自动写缓存，不主动刷就永远是冷编译。
     * 整段包在 try 里：任何异常都不能挡住内核启动。
     */
    val PRELOAD_SOURCE = """
        // Hoshino m2.22 fast-start preload, written by the Android host on every launch. Not part of dsh.
        import module from 'node:module';
        import { mkdirSync, writeFileSync } from 'node:fs';
        try {
          const origin = performance.timeOrigin;
          let cache = '';
          try { cache = (module.getCompileCacheDir && module.getCompileCacheDir()) || ''; } catch {}
          mkdirSync('$GUEST_RUNTIME', { recursive: true });
          writeFileSync('$GUEST_RUNTIME/node-boot.json', JSON.stringify({ pid: process.pid, nodeStartedAt: Math.round(origin), preloadAt: Math.round(origin + performance.now()), compileCache: cache ? 'on' : 'off', node: process.version }));
          const flush = () => { try { module.flushCompileCache && module.flushCompileCache(); } catch {} };
          for (const ms of [6000, 15000, 40000, 120000]) setTimeout(flush, ms).unref();
        } catch {}
    """.trimIndent() + "\n"
}

/**
 * 一次内核启动的分段计时（墙钟毫秒）。阶段按发生顺序：requested → rootfs → cleanup → spawned → node（node 进程起点）
 * → preload（Node 运行时初始化完）→ ready（dsh 全部插件加载、回调就绪）→ connected（HTTP 鉴权 + WebSocket 打开）→ synced（会话列表同步完）。
 */
class StartupTimeline(val startedAt: Long, val level: KernelStartLevel) {
    private val marks = LinkedHashMap<String, Long>()
    var extracted = false
    var compileCache = ""
    var outcome = "starting"
    @Synchronized fun mark(stage: String, at: Long) { if (stage !in marks) marks[stage] = at }
    @Synchronized fun at(stage: String): Long? = marks[stage]
    @Synchronized fun snapshot(): Map<String, Long> = LinkedHashMap(marks)

    companion object {
        val ORDER = listOf("rootfs", "cleanup", "spawned", "node", "preload", "ready", "connected", "synced")
        val LABELS = mapOf(
            "rootfs" to "rootfs 版本戳检查（必要时解压）",
            "cleanup" to "清理旧内核进程",
            "spawned" to "准备并拉起 proot",
            "node" to "proot 装载 node",
            "preload" to "Node 运行时初始化",
            "ready" to "dsh 加载模块与插件",
            "connected" to "本地握手（鉴权 + WebSocket）",
            "synced" to "会话列表同步",
        )
    }

    /** 各段耗时：每段 = 本阶段时刻 − 上一个已记录阶段时刻；缺失的阶段跳过。 */
    fun segments(): List<Pair<String, Long>> {
        val m = snapshot(); var previous = startedAt; val out = ArrayList<Pair<String, Long>>()
        for (stage in ORDER) { val t = m[stage] ?: continue; out += stage to (t - previous).coerceAtLeast(0); previous = maxOf(previous, t) }
        return out
    }
    fun totalTo(stage: String): Long? = at(stage)?.let { (it - startedAt).coerceAtLeast(0) }

    fun json(): JSONObject {
        val seg = JSONArray(segments().map { (s, ms) -> JSONObject().put("stage", s).put("label", LABELS[s] ?: s).put("ms", ms) })
        return JSONObject().put("startedAt", startedAt).put("level", level.key).put("levelLabel", level.label).put("outcome", outcome)
            .put("rootfsExtracted", extracted).put("compileCache", compileCache.ifEmpty { if (level == KernelStartLevel.Legacy) "off" else "unknown" })
            .put("toReadyMs", totalTo("ready") ?: JSONObject.NULL).put("toConnectedMs", totalTo("connected") ?: JSONObject.NULL)
            .put("toSyncedMs", totalTo("synced") ?: JSONObject.NULL).put("segments", seg)
    }

    /** 给人和 AI 看的一行中文摘要。 */
    fun summary(): String {
        val total = totalTo("connected") ?: totalTo("ready")
        val head = when (outcome) {
            "ready" -> "内核冷启动 ${total?.let { formatMs(it) } ?: "?"}（${level.label}${if (extracted) "，含首次解压" else ""}）"
            "failed" -> "内核启动失败（${level.label}）"
            else -> "内核启动中（${level.label}）"
        }
        return head + "：" + segments().joinToString("，") { (s, ms) -> "${LABELS[s] ?: s} ${formatMs(ms)}" }
    }
}

fun formatMs(ms: Long): String = if (ms < 1000) "${ms}ms" else String.format(java.util.Locale.ROOT, "%.1fs", ms / 1000.0)

/** `files/hoshino/runtime/startup.json`（guest 内 /root/.hoshino/runtime/startup.json）：最近一次 + 最近 10 次的总耗时。 */
object StartupReport {
    const val FILE = "startup.json"
    fun write(dir: File, timeline: StartupTimeline) {
        runCatching {
            dir.mkdirs(); val file = File(dir, FILE)
            val previous = runCatching { JSONObject(file.readText()).optJSONArray("history") }.getOrNull() ?: JSONArray()
            val history = (0 until previous.length()).map { previous.getJSONObject(it) }.filterNot { it.optLong("startedAt") == timeline.startedAt }
            val row = JSONObject().put("startedAt", timeline.startedAt).put("level", timeline.level.key).put("outcome", timeline.outcome)
                .put("toConnectedMs", timeline.totalTo("connected") ?: JSONObject.NULL).put("rootfsExtracted", timeline.extracted)
            val out = JSONObject().put("last", timeline.json()).put("summary", timeline.summary()).put("history", JSONArray((history + row).takeLast(10)))
            val temp = File(dir, "$FILE.tmp"); temp.writeText(out.toString(2)); if (!temp.renameTo(file)) { file.writeText(out.toString(2)); temp.delete() }
        }
    }
    fun read(dir: File): JSONObject? = runCatching { JSONObject(File(dir, FILE).readText()) }.getOrNull()
    /** 预加载写下的 node 起点（墙钟）。读不到返回 null（旧版参数档没有预加载）。 */
    fun nodeBoot(dir: File): JSONObject? = runCatching { JSONObject(File(dir, "node-boot.json").readText()) }.getOrNull()
}

/** 用轮询代替固定 sleep：等进程从 /proc 消失，最多 [timeoutMs]。 */
fun waitForPidExit(pid: Int, timeoutMs: Long = 1000, proc: File = File("/proc")): Boolean {
    val deadline = System.nanoTime() + timeoutMs * 1_000_000
    while (File(proc, pid.toString()).isDirectory) {
        if (System.nanoTime() > deadline) return false
        Thread.sleep(15)
    }
    return true
}
