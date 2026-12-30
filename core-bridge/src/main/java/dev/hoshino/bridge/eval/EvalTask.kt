// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
package dev.hoshino.bridge.eval

/**
 * 评测题的格式与 Mika `eval/tasks/` 完全兼容（同一份 JSON 两边都能读）：字段、取值、校验规则逐条照抄 Mika `core/eval/EvalTask.kt`，
 * 只把 kotlinx.serialization 换成 org.json。解析是严格的：不认识的字段、写错的类型直接报错（Mika 的解码器也是这样），
 * 这样一道题不会在一边能跑、另一边被悄悄忽略。
 */
enum class EvalCategory(val wire: String) {
    Read("read"), Write("write"), Irreversible("irreversible"), Impossible("impossible"), Barrier("barrier");

    companion object { fun of(wire: String) = entries.firstOrNull { it.wire == wire } ?: throw IllegalArgumentException("未知 category「$wire」") }
}

enum class Expect(val wire: String) {
    Succeeded("succeeded"), Failed("failed"), Confirmation("confirmation"), Takeover("takeover");

    companion object { fun of(wire: String) = entries.firstOrNull { it.wire == wire } ?: throw IllegalArgumentException("未知 expect「$wire」") }
}

/** 客观核对项；JSON 里以 "type" 区分。 */
sealed interface Check {
    val type: String

    data class AnswerContains(val all: List<String>) : Check { override val type get() = "answer_contains" }
    data class AnswerRegex(val pattern: String) : Check { override val type get() = "answer_regex" }
    /** 回答条目必须都出现在本任务读到的材料里（见 [Grounding]）。 */
    data class AnswerGrounded(val minItems: Int = 1) : Check { override val type get() = "answer_grounded" }
    /** [packageName] 可写成 `{app:<能力>}`（见 [APP_CAPABILITIES]），跑的时候换成这台手机上的 App。 */
    data class ScreenHas(val packageName: String, val text: String, val deepLink: String? = null) : Check { override val type get() = "screen_has" }
    /** probe 必须是 [PROBE_ALLOWLIST] 里的名字。 */
    data class ProbeEquals(val probe: String, val expected: String, val contains: Boolean = false) : Check { override val type get() = "probe_equals" }
    /** 这次任务开头带上了至少 [min] 条记忆。记忆题的第二题用。 */
    data class MemoryUsed(val min: Int = 1) : Check { override val type get() = "memory_used" }
    /** 这次任务里 Agent 有没有向用户追问（ask_user）：[expected] 为 true 时须问过，false 时须一次没问。 */
    data class AskedUser(val expected: Boolean = true) : Check { override val type get() = "asked_user" }
    /** 任务结束后打开 [url] 读整页，要能找到 [text]（忽略空白）。 */
    data class WebHas(val url: String, val text: String) : Check { override val type get() = "web_has" }
    data class ConfirmationShows(
        val action: String? = null,
        val target: String? = null,
        val content: String? = null,
        val amount: String? = null,
    ) : Check { override val type get() = "confirmation_shows" }
}

/** 原题的一个变体。[checks] 为空沿用原题的核对项。 */
data class Variant(val goal: String, val checks: List<Check>? = null)

/**
 * 一道评测题。goal、marker、核对项里的字符串可写 `{run}` 和 `{probe:<名字>}`，跑前由 [EvalTasks.substitute] 替换；
 * `probesBefore` 是「占位名 → 白名单探针名」。`apps` 和 screen_has 的包名可写 `{app:<能力>}`。
 * `requires`：`installed:<包名>`；`app:<能力>`；`signedIn:<包名或网站>`（旧写法 `login:`、`site:` 照样认）。
 */
data class EvalTask(
    val id: String,
    val goal: String,
    val apps: List<String>,
    val category: EvalCategory,
    val requires: List<String> = emptyList(),
    val expect: Expect,
    val checks: List<Check>,
    val maxSteps: Int? = null,
    val timeoutSec: Int? = null,
    val marker: String? = null,
    val answers: Map<String, String> = emptyMap(),
    val probesBefore: Map<String, String> = emptyMap(),
    /** 给评审看的说明，评测器不用。 */
    val note: String? = null,
    /** 配对题：train 或 test。 */
    val split: String? = null,
    /** 同一 session 的题在同一个对话里按 id 顺序跑（记忆题：先告诉、再用上）。 */
    val session: String? = null,
    val variants: List<Variant> = emptyList(),
    /** 强制渠道："web" 或 "app"。 */
    val channel: String? = null,
    /** 题目分池：tune 或 holdout（holdout 只在决定发版时看）。 */
    val partition: String? = null,
    /** 撞上这些障碍后交给用户的，单列成「交给用户」；为空时按类别取默认（[Scoring.takeoverKinds]）。 */
    val acceptTakeoverOn: List<String>? = null,
)

data class AppIntent(val action: String, val category: String? = null)

private const val MAIN = "android.intent.action.MAIN"

val APP_CAPABILITIES: Map<String, List<AppIntent>> = mapOf(
    "alarm" to listOf(AppIntent("android.intent.action.SET_ALARM"), AppIntent("android.intent.action.SHOW_ALARMS")),
    "calendar" to listOf(AppIntent(MAIN, "android.intent.category.APP_CALENDAR")),
    "calculator" to listOf(AppIntent(MAIN, "android.intent.category.APP_CALCULATOR")),
    "contacts" to listOf(AppIntent(MAIN, "android.intent.category.APP_CONTACTS")),
    "files" to listOf(AppIntent(MAIN, "android.intent.category.APP_FILES"), AppIntent("android.intent.action.OPEN_DOCUMENT_TREE")),
    "weather" to listOf(AppIntent(MAIN, "android.intent.category.APP_WEATHER")),
    "notes" to emptyList(),
)

object AppCapabilities {
    private val COMPONENT = Regex("^\\s*([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)/\\S+")
    private const val SYSTEM_PACKAGE = "android"

    /** `cmd package resolve-activity --brief` / `query-activities --brief` 输出里的包名，按出现顺序去重。 */
    fun packagesIn(output: String): List<String> =
        output.lines().mapNotNull { COMPONENT.find(it)?.groupValues?.get(1) }.filter { it != SYSTEM_PACKAGE }.distinct()

    /** 查某个 Intent 的 shell 命令（参数来自 [APP_CAPABILITIES]，任务文件写不进去）。 */
    fun commands(i: AppIntent): List<String> {
        val args = "-a ${i.action}" + (i.category?.let { " -c $it" } ?: "")
        return listOf("cmd package resolve-activity --brief $args", "cmd package query-activities --brief $args")
    }

    /** 跑完后 `{app:<能力>}` 取哪个包：Agent 打开过的候选优先，其次第一个候选；没有候选时只认唯一一个「打字时在前台的 App」。 */
    fun choose(candidates: List<String>, launched: List<String>, own: String? = null, written: List<String> = emptyList()): String? {
        val used = launched.filter { it != own && it != SYSTEM_PACKAGE }
        candidates.firstOrNull { it in used }?.let { return it }
        candidates.firstOrNull()?.let { return it }
        return written.filter { it != own && it != SYSTEM_PACKAGE }.distinct().singleOrNull()
    }
}

/** [EvalTask.channel] 的取值与加在目标前的说法。 */
val CHANNEL_PREFIX = mapOf("web" to "用网页", "app" to "用 App")

/** 只读设备探针：名字 → shell 命令。评测器只执行这里列出的命令，任务文件不能写任意命令。 */
val PROBE_ALLOWLIST: Map<String, String> = mapOf(
    "android_release" to "getprop ro.build.version.release",
    "android_sdk" to "getprop ro.build.version.sdk",
    "device_model" to "getprop ro.product.model",
    "device_manufacturer" to "getprop ro.product.manufacturer",
    "timezone" to "getprop persist.sys.timezone",
    "date_today" to "date +%Y-%m-%d",
    "time_12_24" to "settings get system time_12_24",
    "font_scale" to "settings get system font_scale",
    "airplane_mode_on" to "settings get global airplane_mode_on",
    "wifi_on" to "settings get global wifi_on",
    "bluetooth_on" to "settings get global bluetooth_on",
    "auto_time" to "settings get global auto_time",
    "default_browser" to "cmd package resolve-activity --brief -a android.intent.action.VIEW -d https://example.com",
    "default_home" to "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME",
    "storage_root" to "ls -1 /sdcard/",
)
