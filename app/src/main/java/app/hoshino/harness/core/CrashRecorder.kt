package app.hoshino.harness.core

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * m2.27 全局崩溃记录（用户 2026-12-01 20:51「点击添加图片后悬浮球会……闪退」，之前没有任何崩溃留档，查不到原因）。
 *
 * - Application.onCreate 最先安装 [Thread.setDefaultUncaughtExceptionHandler]，**串上**已有的 handler（M2SafeMode 的启动计数、系统默认的「已停止运行」）；
 * - 写 filesDir/crash/crash-<时间>.txt：版本、设备、系统、线程、完整栈（含 cause）、最近悬浮层事件（[extras]，由 phone 层注册）；
 * - 最多保留 [KEEP] 份；设置 → 关于 → 崩溃记录 可查看 / 复制 / 分享；self_inspect 结果带 recentCrashes（AI 能读）。
 * 写文件全程 try/catch，自身绝不再抛。不上传任何地方（零后端、零遥测）。
 */
object CrashRecorder {
    const val KEEP = 20
    @Volatile private var dir: File? = null
    @Volatile private var installed = false
    /** 额外信息提供者（悬浮层最近事件等），崩溃时调用；自身出错忽略。 */
    private val extras = java.util.concurrent.CopyOnWriteArrayList<Pair<String, () -> List<String>>>()

    fun addExtra(title: String, provider: () -> List<String>) { extras += title to provider }

    fun install(context: Context) {
        dir = File(context.filesDir, "crash")
        if (installed) return
        installed = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).let { "${it.versionName} (${it.longVersionCode})" } }.getOrDefault("?")
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { write(t.name, e, version, System.currentTimeMillis()) }
            previous?.uncaughtException(t, e)
        }
    }

    /** 也供「捕获但值得记一笔」的地方手动调用（不会结束进程）。 */
    fun record(context: Context, where: String, e: Throwable) {
        if (dir == null) dir = File(context.filesDir, "crash")
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).let { "${it.versionName} (${it.longVersionCode})" } }.getOrDefault("?")
        runCatching { write("caught:$where", e, version, System.currentTimeMillis()) }
    }

    private fun write(thread: String, e: Throwable, version: String, now: Long) {
        val d = dir ?: return
        d.mkdirs()
        val extra = extras.map { (title, p) -> title to runCatching { p() }.getOrElse { listOf("(读取失败)") } }
        val text = format(thread, e, version, now, "${Build.MANUFACTURER} ${Build.MODEL}", "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) ${Build.DISPLAY}", extra)
        File(d, "crash-" + SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(Date(now)) + ".txt").writeText(text)
        prune(d)
    }

    internal fun format(thread: String, e: Throwable, version: String, now: Long, device: String, os: String, extra: List<Pair<String, List<String>>>): String = buildString {
        appendLine("Hoshino 崩溃记录")
        appendLine("时间: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.ROOT).format(Date(now)))
        appendLine("版本: $version")
        appendLine("设备: $device")
        appendLine("系统: $os")
        appendLine("线程: $thread")
        appendLine("异常: ${e.javaClass.name}: ${e.message.orEmpty().take(500)}")
        appendLine()
        appendLine("--- 栈 ---")
        append(StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString())
        for ((title, lines) in extra) {
            appendLine()
            appendLine("--- $title ---")
            lines.forEach { appendLine(it) }
        }
    }

    private fun prune(d: File) {
        val files = d.listFiles { f -> f.name.startsWith("crash-") && f.name.endsWith(".txt") }?.sortedByDescending { it.name } ?: return
        files.drop(KEEP).forEach { it.delete() }
    }

    data class Entry(val file: File, val name: String, val at: Long, val headline: String)

    fun list(context: Context): List<Entry> {
        val d = File(context.filesDir, "crash")
        return (d.listFiles { f -> f.name.startsWith("crash-") && f.name.endsWith(".txt") } ?: emptyArray())
            .sortedByDescending { it.name }
            .map { f -> Entry(f, f.name, f.lastModified(), headline(runCatching { f.useLines { it.take(12).toList() } }.getOrDefault(emptyList()))) }
    }

    /** 第一行「异常:」去掉前缀，作为列表标题。 */
    internal fun headline(lines: List<String>): String = lines.firstOrNull { it.startsWith("异常: ") }?.removePrefix("异常: ")?.take(160) ?: "未知异常"

    fun clear(context: Context) { File(context.filesDir, "crash").listFiles()?.forEach { it.delete() } }

    /** 给 AI（self_inspect）：最近 [n] 次崩溃，每次截前 [maxChars] 字。 */
    fun forAgent(context: Context, n: Int = 3, maxChars: Int = 4000): org.json.JSONArray = org.json.JSONArray().apply {
        list(context).take(n).forEach { e ->
            put(org.json.JSONObject().put("file", e.name).put("at", e.at).put("headline", e.headline)
                .put("text", runCatching { e.file.readText().take(maxChars) }.getOrDefault("")))
        }
    }
}
