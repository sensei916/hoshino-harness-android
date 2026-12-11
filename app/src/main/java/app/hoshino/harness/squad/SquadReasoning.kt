package app.hoshino.harness.squad

import app.hoshino.harness.core.Provider
import app.hoshino.harness.core.ProviderProtocol
import java.net.URI
import app.hoshino.harness.core.ModelInfo
import app.hoshino.harness.core.ReasoningEffort
import org.json.JSONObject
import java.util.Locale

/** Null means no override (the dsh adapter's default), which is NOT an "off" request. */
internal data class SquadEffortDecision(val key: String?, val auto: Boolean) {
    val localLevel get() = when (key) {
        "minimal" -> ReasoningEffort.Low
        else -> ReasoningEffort.parse(key) ?: ReasoningEffort.Off
    }
    val label: String get() {
        val caption = when (key) {
            null -> "模型默认"
            "minimal" -> "极低"
            else -> localLevel.label
        }
        return when {
            auto -> "自动 · $caption"
            key == null -> "模型默认（原档位不可用）"
            else -> caption
        }
    }
    /** Applied to a fresh session/selectModel payload on EVERY turn, even on reused sessions. */
    fun applyTo(selection: JSONObject): JSONObject = selection.apply {
        if (key == null) remove("reasoningEffort") else put("reasoningEffort", key)
    }
}

internal object SquadReasoning {
    private val order = listOf("off", "minimal", "low", "medium", "high", "xhigh", "max")
    private val complex = Regex("分析|对比|比较|诊断|审查|验证|取舍|权衡|根因|架构|推导|trade.?offs?|diagnos|audit|compare|debug|verify|architecture", RegexOption.IGNORE_CASE)

    /** Only offer keys present in BOTH the configured model's metadata and the shipped
     * adapter's selectable spellings (plugins/android-api/routes.ts). A familiar model
     * name, a generic reasoning=true flag or a possibly unrelated relay is not evidence
     * for a specific tier. Unknown/non-reasoning models remain usable with no override. */
    fun choices(model: ModelInfo?, provider: Provider? = null): List<String> {
        if (model?.reasoning != true) return emptyList()
        val advertised = model.reasoningLevels.map { it.trim().lowercase(Locale.ROOT) }.toSet()
        if (advertised.isNotEmpty() && order.drop(1).none { it in advertised }) return emptyList()
        if (advertised.isNotEmpty()) return order.filter {
            if (it == "off") "none" in advertised || ("off" in advertised && "minimal" !in advertised) else it in advertised
        }
        // Strict direct, documented adapters only. A familiar name on an arbitrary
        // OpenAI-compatible relay is deliberately NOT an exact capability declaration.
        val uri = provider?.baseUrl?.let { runCatching { URI(it) }.getOrNull() } ?: return emptyList()
        if (uri.scheme != "https" || uri.port !in listOf(-1, 443) || uri.userInfo != null || uri.query != null || uri.fragment != null) return emptyList()
        val path = uri.path.orEmpty().trimEnd('/')
        val id = model.id.lowercase(Locale.ROOT)
        val basic = listOf("low", "medium", "high")
        return when {
            provider.protocol == ProviderProtocol.GeminiNative && provider.id == "google" && uri.host == "generativelanguage.googleapis.com" &&
                path in setOf("", "/v1beta", "/v1beta/models") && id in setOf("gemini-2.5-pro", "gemini-2.5-flash", "gemini-2.5-flash-lite") -> basic
            provider.protocol == ProviderProtocol.Anthropic && uri.host == "api.anthropic.com" && path in setOf("", "/v1") &&
                id in setOf("claude-3-7-sonnet-20250219", "claude-sonnet-4-20250514", "claude-opus-4-20250514", "claude-opus-4-1-20250805") ->
                basic.filterIndexed { index, _ -> model.maxOutput > (index + 1) * 1024 || model.maxOutput == 0 }
            provider.protocol in setOf(ProviderProtocol.OpenAICompatible, ProviderProtocol.OpenAIResponses) &&
                uri.host == "api.openai.com" && path in setOf("", "/v1") &&
                id in setOf("o3", "o3-2025-04-16", "o4-mini", "o4-mini-2025-04-16") -> basic
            else -> emptyList()
        }
    }

    /** On-device, bounded, deterministic. Never sample another model or silently choose MAX. */
    fun resolve(key: String, offered: List<String>, phase: RoundRole, task: String, attachments: Int): SquadEffortDecision {
        if (key.isNotEmpty()) return SquadEffortDecision(key.takeIf { it in offered }, false)
        val desired = when {
            phase == RoundRole.Critique || phase == RoundRole.Synthesis -> "high"
            task.length > 480 || attachments > 1 || complex.containsMatchIn(task) -> "high"
            phase == RoundRole.Plan || phase == RoundRole.Draft || attachments > 0 || task.length > 96 -> "medium"
            else -> "low"
        }
        // Do not silently upgrade just because a provider has only xhigh/max. Prefer the
        // nearest supported lower tier. Medium/high are acceptable if no lighter tier exists.
        val positive = order.subList(1, order.indexOf("high") + 1).filter { it in offered }
        val target = order.indexOf(desired)
        val actual = positive.lastOrNull { order.indexOf(it) <= target } ?: positive.firstOrNull()
        return SquadEffortDecision(actual, true)
    }

    fun known(key: String) = key.isEmpty() || key in order
}

/** Legacy fixed selections remain fixed; absent JSON field is different from explicit auto (""). */
internal val RoomMember.squadEffortKey: String get() = reasoningChoice ?: effort.key
internal fun RoomMember.withSquadEffort(key: String): RoomMember {
    require(SquadReasoning.known(key)) { "未知推理档位" }
    val legacy = if (key == "minimal") ReasoningEffort.Low else ReasoningEffort.parse(key) ?: ReasoningEffort.Off
    return copy(effort = legacy, reasoningChoice = key)
}
