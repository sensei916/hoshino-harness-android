package app.hoshino.harness.core

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * m2.32 推理等级统一映射层（与内核 plugins/hoshino-reasoning/core.ts 同一套规则，文档 docs/m2.32-reasoning-slider-ultra.md §4）。
 *
 * - 原生支持推理参数的模型（模型设置里「推理」开着）：发该模型声明档位里「不高于所选档」的最高一档（Claude Code 的回退规则：
 *   xhigh 在只有 high 的模型上按 high 跑）；Max / Ultra 发该模型的最高档。没声明档位的按档名原样发，由内核 routes.ts 再映射。
 * - 不支持推理参数的模型：不发任何推理参数（dsh 对非推理模型连 "off" 都会拒），改由内核注入「深度思考」提示词分档生效。
 * - Ultra：线上 = 最高档；另外内核开放 subagent_batch 并注入编排策略，子代理推理等级保底「高」（设置里可改 Max）。
 */
object ReasoningMap {
    /** 滑块上的档位（所有模型都可选全部 7 档）。 */
    val stops: List<ReasoningEffort> get() = ReasoningEffort.entries
    private val wireOrder = listOf("minimal", "low", "medium", "high", "xhigh", "max")
    private fun rank(e: String): Int = wireOrder.indexOf(e.lowercase()).let { if (it < 0) -1 else it }

    /** 原生推理模型上发出去的 effort；null = 不发。[levels] 是模型声明的档位（ChatGPT 模型表的 reasoningLevels），空 = 未声明。 */
    fun wireEffort(level: ReasoningEffort, native: Boolean, levels: List<String> = emptyList()): String? {
        if (!native || level == ReasoningEffort.Off) return null
        val want = if (level == ReasoningEffort.Ultra) "max" else level.key
        val offered = levels.map { it.lowercase() }.filter { it != "off" && it != "none" && rank(it) >= 0 }.sortedBy(::rank)
        if (offered.isEmpty()) return want
        return offered.lastOrNull { rank(it) <= rank(want) } ?: offered.first()
    }

    /** 这一档在这个模型上靠什么生效（给滑块下方的一句说明与 AI 工具用）。 */
    fun effect(level: ReasoningEffort, native: Boolean, protocol: ProviderProtocol?, levels: List<String> = emptyList()): String {
        if (level == ReasoningEffort.Off && native && protocol == ProviderProtocol.GeminiNative) return "按该模型允许的最低思考设置运行"
        if (level == ReasoningEffort.Off) return if (native) "不发推理参数，直接作答" else "直接作答"
        val wire = wireEffort(level, native, levels)
        val asked = if (level == ReasoningEffort.Ultra) "max" else level.key
        val limit = if (wire != null && wire != asked) " · 当前接口档位映射到 $wire" else ""
        val base = when {
            !native -> "此模型无推理参数：用「深度思考」提示词分档生效"
            protocol == ProviderProtocol.Anthropic -> "Anthropic 思考：effort=$wire（自适应思考）或对应思考预算"
            protocol == ProviderProtocol.GeminiNative -> "Gemini 原生思考：按模型转换等级或预算"
            else -> "reasoning_effort=$wire"
        }
        return if (level == ReasoningEffort.Ultra) "$base$limit · 另派子代理并行" else base + limit
    }

    /** 每档一句话说明（参考 Claude Code「Choose an effort level」表，改成手机场景）。 */
    fun describe(level: ReasoningEffort): String = when (level) {
        ReasoningEffort.Off -> "不思考，最快，适合闲聊和一步就能做完的事"
        ReasoningEffort.Low -> "少量思考，快速给出初稿，你逐步把关"
        ReasoningEffort.Medium -> "日常默认：范围清楚的任务"
        ReasoningEffort.High -> "更重视验证与边界情况，适合改 bug、查问题"
        ReasoningEffort.XHigh -> "更深的推理，更多 token"
        ReasoningEffort.Max -> "最高推理档：难题放手让它做，可能想过头"
        ReasoningEffort.Ultra -> "Max 推理 + 自动拆分任务、并行派子代理再汇总"
    }

    val isSpecial: (ReasoningEffort) -> Boolean = { it == ReasoningEffort.Max || it == ReasoningEffort.Ultra }
}

/** 子代理保底等级（设置 → 推理 → Ultra）。 */
enum class SubagentFloor(val label: String, val key: String) { High("高", "high"), Max("Max", "max") }

/** Ultra 设置：并发上限（1–5，默认 3）与子代理保底等级（默认 高）。存在 SharedPreferences hoshino-reasoning。 */
data class UltraSettings(val concurrency: Int = 3, val floor: SubagentFloor = SubagentFloor.High)

class ReasoningPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("hoshino-reasoning", Context.MODE_PRIVATE)
    fun ultra(): UltraSettings = UltraSettings(
        prefs.getInt("ultra-concurrency", 3).coerceIn(1, 5),
        SubagentFloor.entries.firstOrNull { it.key == prefs.getString("ultra-floor", "high") } ?: SubagentFloor.High,
    )
    fun setUltra(value: UltraSettings) {
        prefs.edit().putInt("ultra-concurrency", value.concurrency.coerceIn(1, 5)).putString("ultra-floor", value.floor.key).apply()
    }
}

/** 内核 reasoning_level 工具 → App 输入栏：AI 改了推理等级，当前会话的滑块跟着变。 */
object ReasoningBus {
    data class Change(val sessionId: String, val level: ReasoningEffort)
    private val flow = MutableSharedFlow<Change>(extraBufferCapacity = 8)
    val changes: SharedFlow<Change> get() = flow
    fun emit(change: Change) { flow.tryEmit(change) }
}

// Keep in step with the kernel family hints. An explicit provider value or the
// switch in settings takes precedence; this does not turn effort on by itself.
private val reasoningFamilies = listOf(
    Regex("^(gpt-[56]|o[1-9])(?:[-.]|$)"),
    Regex("^claude-(?:3-7|(?:sonnet|opus|haiku)-4|4)(?:[-.]|$)"),
    Regex("^gemini-(?:2[.]5|3)(?:[-.]|$)"),
    Regex("^deepseek-(?:r1|reasoner|v3[.-][2-9])(?:[-.:]|$)"),
    Regex("^glm-(?:4[.-][5-9]|[5-9])(?:[-.:]|$)"),
    Regex("^(?:qwen3|qwq)(?:[-.:]|$)"),
)
internal fun inferredModelReasoning(type: String, model: String): Boolean =
    type == "anthropic" || reasoningFamilies.any { it.containsMatchIn(model.substringAfterLast('/').lowercase()) }

internal fun availableReasoningLevels(model: String, advertised: List<String>, default: ReasoningEffort): List<String> {
    if (advertised.isNotEmpty()) return advertised
    val id = model.substringAfterLast('/').lowercase()
    return buildList {
        addAll(listOf("low", "medium", "high"))
        if (Regex("^(?:gpt-6|gpt-5[.][1245])(?:[-.]|$)").containsMatchIn(id)) add("xhigh")
        if (default == ReasoningEffort.Max || Regex("^gpt-6(?:[-.]|$)").containsMatchIn(id)) add("max")
    }
}

private val visualFamilies = listOf(
    Regex("^gpt-[56](?:[-.]|$)"),
    Regex("^claude-(?:3|(?:sonnet|opus|haiku)-4|4)(?:[-.]|$)"),
    Regex("^gemini-(?:2[.]5|3)(?:[-.]|$)"),
    Regex("^qwen(?:2(?:[.]5)?|3)[-_.]?vl(?:[-.:]|$)"),
)
internal fun inferredModelVision(model: String): Boolean =
    visualFamilies.any { it.containsMatchIn(model.substringAfterLast('/').lowercase()) }
