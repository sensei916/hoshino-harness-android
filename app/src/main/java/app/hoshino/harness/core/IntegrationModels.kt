package app.hoshino.harness.core

data class CatalogProvider(val id: String, val name: String, val protocol: ProviderProtocol, val baseUrl: String)

data class ModelRouting(
    val main: ModelRef? = null,
    val subagent: ModelRef? = null,
    val compact: ModelRef? = null,
    val vision: ModelRef? = null,
    val approval: ModelRef? = null,
)

// ---------- Agent 预设 ----------

data class AgentPreset(
    val id: String,
    val name: String,
    val description: String,
    val builtIn: Boolean,
    val systemPrompt: String,
    val tools: List<String>,
    val defaultModel: ModelRef?,
    val defaultTier: PermissionTier,
)

// ---------- 扩展 ----------

enum class PluginSource(val label: String) { BuiltIn("内置"), Git("Git"), Local("本地") }

enum class PluginCategory(val label: String) {
    Model("模型"), Tool("工具"), Session("会话"), Sandbox("沙箱"), Storage("存储"), Schedule("调度"), UI("UI")
}

data class Plugin(
    val id: String,
    val name: String,
    val pkg: String,
    val version: String,
    val enabled: Boolean,
    val source: PluginSource,
    val category: PluginCategory,
    val description: String,
)

data class Skill(
    val id: String,
    val name: String,
    val description: String,
    val enabled: Boolean,
    val source: String,
    val content: String,
)

enum class McpTransport(val label: String) { Stdio("stdio"), Http("HTTP") }

enum class McpStatus(val label: String) { Connected("已连接"), Connecting("连接中"), Error("错误"), Disabled("已停用"), NeedsAuth("需要授权"), Idle("待命"), Offline("内核未连接") }

data class McpTool(val name: String, val description: String, val enabled: Boolean)

data class McpServer(
    val id: String,
    val name: String,
    val transport: McpTransport,
    val target: String,
    val env: String,
    val oauth: Boolean,
    val status: McpStatus,
    val tools: List<McpTool>,
    // m2.31：真实内核的连接详情（Fake/旧调用方用默认值）。
    val kind: String = "",
    val error: String = "",
    val enabled: Boolean = true,
    val trusted: Boolean = false,
    val logs: List<String> = emptyList(),
    val serverInfo: String = "",
    val resources: Int = 0,
    val prompts: Int = 0,
)

data class Hook(
    val id: String,
    val event: String,
    val matcher: String,
    val command: String,
    val compat: String,
    val enabled: Boolean,
)

data class WebhookRule(val id: String, val name: String, val url: String, val events: String, val enabled: Boolean)

data class SlashCommand(val name: String, val description: String, val source: String = "内置")

// ---------- 内核 / 工具台 ----------

data class KernelInfo(
    val dshVersion: String,
    val nodeVersion: String,
    val running: Boolean,
    val sandbox: String,
    val sandboxReady: Boolean,
    /** m2.25：内核所处阶段（未连接 / 启动中 / 已连接 / 重新连接 / 崩溃），设置页如实显示，不再一律写「重启中」。 */
    val phase: String = "",
)

data class LspServer(val name: String, val language: String, val status: String, val version: String)

data class InspectorNode(val name: String, val kind: String, val status: String, val children: List<InspectorNode> = emptyList())

data class PhoneCapability(val id: String, val name: String, val description: String, val granted: Boolean)

enum class TerminalStream { Input, Output, Error }

data class TerminalLine(val text: String, val stream: TerminalStream)

data class TerminalSession(val id: String, val title: String, val lines: List<TerminalLine>)

enum class TrajSource(val key: String) {
    System("system"), User("user"), Reasoning("reasoning"), ToolCall("tool_call"),
    ToolResult("tool_result"), Subagent("subagent"), Context("context injection")
}

data class TrajectoryEntry(
    val id: String,
    val source: TrajSource,
    val title: String,
    val payload: String,
    val at: Long,
)

data class SessionStats(
    val turns: Int,
    val inputTokens: Int,
    val outputTokens: Int,
    val cacheReadTokens: Int,
    val reasoningTokens: Int,
    val totalDurationMs: Long,
    val toolCalls: Int,
)

enum class ApprovalPolicy(val label: String, val description: String) {
    Always("每次询问", "所有写操作与命令都弹审批卡"),
    Dangerous("危险操作才询问", "仅对删除、联网安装、越出工作区等操作审批（默认）"),
    Remember("本会话记住", "同类操作在本会话内只审批一次"),
}
