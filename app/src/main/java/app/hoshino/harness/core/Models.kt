package app.hoshino.harness.core

/*
 * 领域模型。与 dsh（DeepSeek Harness headless 内核）协议字段一一对应的地方用 key 标注，
 * 便于以后在 M0 bridge 中做 JSON <-> Kotlin 映射。
 */

enum class ConnectionState(val label: String) {
    Connecting("内核预热中"), Connected("已连接"), Disconnected("未连接")
}

enum class PermissionTier(val label: String, val key: String, val description: String) {
    ReadOnly("只读", "read-only", "只看不改，所有写操作都会被拒绝。"),
    WorkspaceWrite("工作区内修改", "workspace-write", "只能修改当前工作区；危险操作会弹出审批卡。"),
    FullAccess("完全访问", "full-access", "通过 已授权的 Shizuku使用系统执行能力；危险操作仍需审批。打开/操作 App 不需要完全访问。"),
}

/**
 * 推理等级（m2.32 起是输入栏 / 模型面板里的离散滑块，照 Claude Code /effort 滑块）。
 * Ultra 不是模型参数：= 该模型最高推理档 + 主代理派子代理并行（plugins/hoshino-reasoning），映射见 [ReasoningMap]。
 */
enum class ReasoningEffort(val label: String, val key: String) {
    Off("关", "off"), Low("低", "low"), Medium("中", "medium"), High("高", "high"), XHigh("超高", "xhigh"), Max("Max", "max"), Ultra("Ultra", "ultra");
    companion object {
        /** 模型「默认推理等级」可选的档（Ultra 是会话级模式，不作模型默认）。 */
        val modelDefaults: List<ReasoningEffort> get() = entries.filter { it != Ultra }
        fun parse(v: String?): ReasoningEffort? = v?.trim()?.let { s -> entries.firstOrNull { it.key.equals(s, true) || it.name.equals(s, true) || it.label == s } }
    }
}

enum class ShizukuStatus(val label: String) {
    NotInstalled("未安装"), NotRunning("未运行"), NotAuthorized("未授权"), Ready("已就绪")
}

data class Workspace(val id: String, val name: String, val path: String)
data class SessionSearchHit(val sessionId:String,val snippet:String)
data class SessionSearchResults(val items:List<SessionSearchHit>,val hasMore:Boolean=false)

data class ModelRef(val providerId: String, val modelId: String)

data class SessionInfo(
    val id: String,
    val title: String,
    val workspaceId: String,
    val presetId: String,
    val tier: PermissionTier,
    val createdAt: Long,
    val updatedAt: Long,
    val running: Boolean = false,
    val archived: Boolean = false,
    val parentId: String? = null,
    /** 置顶时间（毫秒）；0 表示未置顶。 */
    val pinnedAt: Long = 0L,
) {
    val pinned: Boolean get() = pinnedAt > 0L
}

enum class AttachmentKind(val label: String) { File("文件"), Image("图片"), Camera("拍照"), WorkspaceFile("工作区文件") }

data class Attachment(val id: String, val name: String, val kind: AttachmentKind, val sizeLabel: String = "")

data class TurnOptions(
    val presetId: String,
    val tier: PermissionTier,
    val model: ModelRef?,
    val effort: ReasoningEffort,
    val planMode: Boolean,
)

data class Usage(
    val inputTokens: Int,
    val outputTokens: Int,
    val cacheReadTokens: Int,
    val reasoningTokens: Int,
    val durationMs: Long,
) {
    val total: Int get() = inputTokens + outputTokens
}

data class ContextUsage(val usedTokens: Int, val limitTokens: Int, val breakdown: List<Pair<String, Int>>) {
    val fraction: Float get() = if (limitTokens == 0) 0f else (usedTokens.toFloat() / limitTokens).coerceIn(0f, 1f)
}

enum class ToolStatus(val label: String) { Running("运行中"), Success("成功"), Failed("失败"), Denied("被拒") }

enum class ToolKind { Generic, Bash, Edit }

enum class DiffLineType { Hunk, Context, Add, Remove }

data class DiffLine(val type: DiffLineType, val text: String, val oldNo: Int? = null, val newNo: Int? = null)

enum class DiffState(val label: String) { Pending("待确认"), Accepted("已接受"), Reverted("已撤销") }

data class TodoItem(val id: String, val text: String, val done: Boolean, val active: Boolean = false)

enum class TaskStatus(val label: String) { Pending("等待"), Running("运行中"), Done("完成"), Failed("失败") }

data class SubTask(
    val id: String,
    val title: String,
    val agent: String,
    val status: TaskStatus,
    val progress: Float,
    val log: List<String> = emptyList(),
    /** m2.32 Ultra 子代理：内部步骤（工具名 + 精简参数 + 状态 + 耗时）、总耗时、token、实际推理档。 */
    val steps: List<SubStep> = emptyList(),
    val durationMs: Long = 0,
    val startedAt: Long = 0,
    val tokensIn: Int = 0,
    val tokensOut: Int = 0,
    val effort: String = "",
    val error: String = "",
    val elapsedStart: Long? = null,
)

/** 子代理里的一步（App 侧用 StepRules.tool 生成动词式摘要）。 */
data class SubStep(
    val id: String,
    val name: String,
    val args: String,
    val status: TaskStatus,
    val startedAt: Long,
    val ms: Long,
    val elapsedStart: Long? = null,
)

data class QuestionOption(val id: String, val label: String, val description: String = "", val recommended: Boolean = false)

enum class GoalStatus(val label: String) { Active("进行中"), Paused("暂停"), Done("完成") }

data class Goal(
    val id: String,
    val title: String,
    val description: String,
    val status: GoalStatus,
    val progress: Float,
    val updatedAt: Long,
)

enum class Repeat(val label: String) { Once("一次"), Daily("每天"), Weekly("每周"), Cron("cron") }

data class ScheduleRun(val at: Long, val ok: Boolean, val summary: String)

data class Schedule(
    val id: String,
    val title: String,
    val prompt: String,
    val repeat: Repeat,
    val rule: String,
    val timezone: String,
    val nextRun: Long?,
    val enabled: Boolean,
    val runs: List<ScheduleRun> = emptyList(),
)

enum class ApprovalDecision(val label: String) { AllowOnce("允许一次"), AllowSession("本会话总是允许"), Deny("拒绝") }

/**
 * The choices every approval surface offers (chat card, notification, phone capsule), so they never disagree.
 * One-shot approvals (an irreversible phone step bound to that step on that screen; clipboard/share) cannot be
 * remembered for the session: the kernel would ignore it, so the button is not shown.
 */
fun approvalChoices(oneShot: Boolean): List<ApprovalDecision> =
    if (oneShot) listOf(ApprovalDecision.AllowOnce, ApprovalDecision.Deny) else listOf(ApprovalDecision.AllowOnce, ApprovalDecision.AllowSession, ApprovalDecision.Deny)

/** Approval actions the kernel treats as one-shot (mirrors android-policy `onceOnly` and android-phone `phone_irreversible`). */
val ONE_SHOT_APPROVAL_TOOLS = setOf("phone_irreversible", "system_shell", "shell", "bash", "exec", "self_build", "self_update", "plugin_install", "plugin_market_install", "plugin_market_update", "plugin_market_uninstall", "phone_package_control", "phone_component_control", "phone_firewall", "phone_tweak_destructive", "clipboard_read", "clipboard_write", "app_screenshot", "share_text", "share_file", "preference_save", "tracker_create", "tracker_record")

// ---------- 模型供应商（opencode 风格：一个供应商 → 多个模型） ----------

enum class ProviderProtocol(val label: String) {
    Anthropic("Anthropic"), OpenAICompatible("OpenAI 兼容"), OpenAIResponses("OpenAI Responses"),
    GeminiNative("Gemini 原生")
}

internal fun ProviderProtocol.storedType(): String = when (this) {
    ProviderProtocol.Anthropic -> "anthropic"
    ProviderProtocol.GeminiNative -> dev.hoshino.bridge.GEMINI_NATIVE
    ProviderProtocol.OpenAICompatible -> "openai-compatible"
    ProviderProtocol.OpenAIResponses -> "openai-responses"
}

internal fun storedProviderProtocol(type: String): ProviderProtocol = when (type) {
    "anthropic" -> ProviderProtocol.Anthropic
    "openai-responses" -> ProviderProtocol.OpenAIResponses
    dev.hoshino.bridge.GEMINI_NATIVE -> ProviderProtocol.GeminiNative
    else -> ProviderProtocol.OpenAICompatible
}

data class ModelInfo(
    val id: String,
    val displayName: String,
    val contextLength: Int,
    val maxOutput: Int,
    val vision: Boolean,
    val reasoning: Boolean,
    val defaultEffort: ReasoningEffort,
    /** Model-hosted web search override: "auto" | "on" | "off" (see dev.hoshino.bridge.WebSearchMode). */
    val webSearchMode: String = "auto",
    /** Detected hosted-search method id, "none", or "" when not yet known (see dev.hoshino.bridge.WebSearchMethods). */
    val webSearchMethod: String = "",
    /** m2.32：模型声明的推理档位（如 ChatGPT 模型表的 low/medium/high/xhigh）；空 = 未声明，滑块按档名原样发。 */
    val reasoningLevels: List<String> = emptyList(),
    val reasoningAuto: Boolean = false,
    val visionAuto: Boolean = false,
)

data class Provider(
    val id: String,
    val name: String,
    val catalogId: String,
    val protocol: ProviderProtocol,
    val baseUrl: String,
    val apiKey: String,
    val headers: List<Pair<String, String>>,
    val enabled: Boolean,
    val models: List<ModelInfo>,
)
