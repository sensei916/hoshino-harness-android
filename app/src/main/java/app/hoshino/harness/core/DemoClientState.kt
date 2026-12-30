package app.hoshino.harness.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 仅用于本地界面演示，随所属客户端一同销毁。 */
internal class DemoClientState(val scope: CoroutineScope) {

    val supportedPermissionTiers = PermissionTier.entries.toSet()

    val ids = AtomicInteger(0)

    val _events = MutableSharedFlow<HarnessEvent>(extraBufferCapacity = 512)

    val events: SharedFlow<HarnessEvent> = _events.asSharedFlow()

    val _connection = MutableStateFlow(ConnectionState.Connecting)

    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    val _workspaces = MutableStateFlow(
        listOf(
            Workspace("ws-default", "默认工作区", "/data/data/app.hoshino.harness/files/workspace"),
            Workspace("ws-notes", "notes", "/storage/emulated/0/Documents/notes"),
        ),
    )

    val workspaces: StateFlow<List<Workspace>> = _workspaces.asStateFlow()

    val _sessions = MutableStateFlow<List<SessionInfo>>(emptyList())

    val sessions: StateFlow<List<SessionInfo>> = _sessions.asStateFlow()

    val runs = ConcurrentHashMap<String, Job>()

    val turnIds = ConcurrentHashMap<String, String>()

    val turnCount = ConcurrentHashMap<String, Int>()

    val approvals = ConcurrentHashMap<String, CompletableDeferred<ApprovalDecision>>()

    val sessionAllowAll = ConcurrentHashMap<String, Boolean>()

    val questions = ConcurrentHashMap<String, CompletableDeferred<String>>()

    init {
        scope.launch {
            delay(600)
            _connection.value = ConnectionState.Connected
        }
    }

    val approvalBook = ApprovalBook()

    val demoFiles = listOf(
        "README.md", "AGENTS.md", "package.json", "src/index.ts", "src/agent/loop.ts", "src/agent/tools.ts",
        "src/ui/App.tsx", "app/build.gradle.kts", "app/src/main/AndroidManifest.xml",
        "app/src/main/java/app/hoshino/harness/MainActivity.kt", "docs/architecture.md", "scripts/release.sh",
    )

    val slashCommands: StateFlow<List<SlashCommand>> = MutableStateFlow(
        listOf(
            SlashCommand("/goal", "设定长期目标，Agent 会跨会话持续推进"),
            SlashCommand("/plan", "进入规划协作：先出计划，确认后再执行"),
            SlashCommand("/compact", "压缩上下文，保留摘要"),
            SlashCommand("/permission", "切换本会话权限档"),
            SlashCommand("/export", "导出当前会话为 ZIP"),
            SlashCommand("/feedback", "反馈问题或建议"),
            SlashCommand("/skills", "管理 Skills", "skills 插件"),
            SlashCommand("/mcp", "管理 MCP 服务器", "mcp 插件"),
            SlashCommand("/schedule", "创建定时任务", "scheduler 插件"),
        ),
    ).asStateFlow()

    val planItems = listOf("阅读项目结构", "定位相关代码", "修改实现", "运行检查", "总结与交付")

    // ---------------- 模型供应商 ----------------

    val catalog: List<CatalogProvider> = listOf(
        CatalogProvider("anthropic", "Anthropic Claude", ProviderProtocol.Anthropic, "https://api.anthropic.com"),
        CatalogProvider("openai", "OpenAI", ProviderProtocol.OpenAIResponses, "https://api.openai.com/v1"),
        CatalogProvider("deepseek", "DeepSeek", ProviderProtocol.OpenAICompatible, "https://api.deepseek.com"),
        CatalogProvider("openrouter", "OpenRouter", ProviderProtocol.OpenAICompatible, "https://openrouter.ai/api/v1"),
        CatalogProvider("gemini-native", "Google Gemini（原生）", ProviderProtocol.GeminiNative, dev.hoshino.bridge.GEMINI_NATIVE_URL),
        CatalogProvider("gemini", "Google Gemini", ProviderProtocol.OpenAICompatible, "https://generativelanguage.googleapis.com/v1beta/openai"),
        CatalogProvider("moonshot", "Moonshot", ProviderProtocol.OpenAICompatible, "https://api.moonshot.cn/v1"),
        CatalogProvider("zhipu", "智谱", ProviderProtocol.OpenAICompatible, "https://open.bigmodel.cn/api/paas/v4"),
        CatalogProvider("siliconflow", "硅基流动", ProviderProtocol.OpenAICompatible, "https://api.siliconflow.cn/v1"),
        CatalogProvider("ollama", "Ollama 本地", ProviderProtocol.OpenAICompatible, "http://127.0.0.1:11434/v1"),
        CatalogProvider("custom", "自定义", ProviderProtocol.OpenAICompatible, ""),
    )

    val _providers = MutableStateFlow<List<Provider>>(emptyList())

    val providers: StateFlow<List<Provider>> = _providers.asStateFlow()

    val _routing = MutableStateFlow(ModelRouting())

    val routing: StateFlow<ModelRouting> = _routing.asStateFlow()

    // ---------------- 预设 ----------------

    private val standardTools = listOf("文件编辑", "shell", "文件搜索", "网页搜索", "skills", "规划", "goals", "子代理", "workflow")

    val _presets = MutableStateFlow(
        listOf(
            AgentPreset("standard", "Standard", "完整编码 Agent：文件编辑、shell、文件/网页搜索、skills、规划、goals、子代理、workflow", true, "", standardTools, null, PermissionTier.WorkspaceWrite),
            AgentPreset("ptc", "PTC", "模型写一段 TypeScript 程序编排多步工具调用", true, "", listOf("ts_program", "文件编辑", "shell"), null, PermissionTier.WorkspaceWrite),
            AgentPreset("minimal", "Minimal", "只有两个工具：持久 bash + str_replace_editor", true, "", listOf("bash", "str_replace_editor"), null, PermissionTier.WorkspaceWrite),
            AgentPreset("creator", "Creator", "Standard + 运行时检查、内存插件实验、预设编写", true, "", standardTools + listOf("runtime_inspect", "memory_lab", "preset_author"), null, PermissionTier.WorkspaceWrite),
        ),
    )

    val presets: StateFlow<List<AgentPreset>> = _presets.asStateFlow()

    // ---------------- 插件 / Skills / MCP / Hooks ----------------

    val _plugins = MutableStateFlow(
        listOf(
            Plugin("p1", "Anthropic 协议", "@dsh/provider-anthropic", "0.9.4", true, PluginSource.BuiltIn, PluginCategory.Model, "Anthropic Messages API 适配"),
            Plugin("p2", "OpenAI 协议", "@dsh/provider-openai", "0.9.4", true, PluginSource.BuiltIn, PluginCategory.Model, "OpenAI Chat / Responses 适配"),
            Plugin("p3", "Shell 工具", "@dsh/tool-shell", "0.9.4", true, PluginSource.BuiltIn, PluginCategory.Tool, "持久 bash 会话"),
            Plugin("p4", "网页搜索", "@dsh/tool-websearch", "0.9.2", true, PluginSource.BuiltIn, PluginCategory.Tool, "多引擎网页搜索"),
            Plugin("p5", "会话分叉", "@dsh/session-fork", "0.9.0", true, PluginSource.BuiltIn, PluginCategory.Session, "分叉与回放"),
            Plugin("p6", "proot 沙箱", "@hoshino/sandbox-proot", "0.3.1", true, PluginSource.BuiltIn, PluginCategory.Sandbox, "Alpine rootfs + proot"),
            Plugin("p7", "SQLite 存储", "@dsh/storage-sqlite", "0.9.4", true, PluginSource.BuiltIn, PluginCategory.Storage, "会话与轨迹持久化"),
            Plugin("p8", "调度器", "@dsh/scheduler", "0.8.7", true, PluginSource.BuiltIn, PluginCategory.Schedule, "定时任务与 Goals"),
            Plugin("p9", "Skills", "@dsh/skills", "0.9.1", true, PluginSource.BuiltIn, PluginCategory.Tool, "SKILL.md 技能加载"),
            Plugin("p10", "MCP 客户端", "@dsh/mcp", "0.9.3", true, PluginSource.BuiltIn, PluginCategory.Tool, "stdio / HTTP MCP"),
            Plugin("p11", "Trajectory 视图", "@dsh/ui-trajectory", "0.4.0", false, PluginSource.BuiltIn, PluginCategory.UI, "事件流可视化"),
        ),
    )

    val plugins: StateFlow<List<Plugin>> = _plugins.asStateFlow()

    val _restart = MutableStateFlow(false)

    val restartRequired: StateFlow<Boolean> = _restart.asStateFlow()

    val pluginConfigs = ConcurrentHashMap<String, String>()

    val _skills = MutableStateFlow(
        listOf(
            Skill("sk1", "android-build", "Gradle 构建、签名与常见错误排查", true, "内置", "---\nname: android-build\ndescription: Gradle 构建、签名与常见错误排查\n---\n\n# Android 构建\n\n1. 先运行 `./gradlew tasks` 确认任务\n2. 构建失败时读取最后 80 行日志"),
            Skill("sk2", "pdf", "读取、拆分、合并 PDF", true, "内置", "---\nname: pdf\n---\n\n# PDF 处理"),
            Skill("sk3", "web-research", "多来源网页调研并引用出处", true, "内置", "---\nname: web-research\n---\n\n# 网页调研"),
            Skill("sk4", "release-notes", "根据 git log 生成发布说明", false, "工作区", "---\nname: release-notes\n---\n\n# 发布说明"),
        ),
    )

    val skills: StateFlow<List<Skill>> = _skills.asStateFlow()

    val _mcp = MutableStateFlow(
        listOf(
            McpServer(
                "m1", "filesystem", McpTransport.Stdio, "npx -y @modelcontextprotocol/server-filesystem ~/workspace", "", false, McpStatus.Connected,
                listOf(McpTool("read_file", "读取文件", true), McpTool("write_file", "写入文件", true), McpTool("list_directory", "列目录", true)),
            ),
            McpServer(
                "m2", "github", McpTransport.Http, "https://api.githubcopilot.com/mcp/", "GITHUB_TOKEN=••••", true, McpStatus.Error,
                listOf(McpTool("search_issues", "搜索 issue", true), McpTool("create_pr", "创建 PR", false)),
            ),
        ),
    )

    val mcpServers: StateFlow<List<McpServer>> = _mcp.asStateFlow()

    val _hooks = MutableStateFlow(
        listOf(Hook("h1", "PreToolUse", "bash", "~/.hoshino/hooks/guard.sh", "Claude", true)),
    )

    val hooks: StateFlow<List<Hook>> = _hooks.asStateFlow()

    val _webhooks = MutableStateFlow<List<WebhookRule>>(emptyList())

    val webhooks: StateFlow<List<WebhookRule>> = _webhooks.asStateFlow()

    // ---------------- 自动化 ----------------

    val _schedules = MutableStateFlow(
        listOf(
            Schedule(
                "sc1", "依赖安全巡检", "检查 package.json 与 Gradle 依赖的已知漏洞，输出摘要", Repeat.Weekly, "每周一 09:00", "Asia/Shanghai",
                now() + 3 * 86_400_000L, true,
                listOf(ScheduleRun(now() - 4 * 86_400_000L, true, "无高危漏洞"), ScheduleRun(now() - 11 * 86_400_000L, false, "网络超时")),
            ),
        ),
    )

    val schedules: StateFlow<List<Schedule>> = _schedules.asStateFlow()

    val _goals = MutableStateFlow(
        listOf(Goal("g1", "把测试覆盖率提升到 80%", "每周推进一个模块，并在会话中汇报", GoalStatus.Paused, 0.52f, now() - 86_400_000L)),
    )

    val goals: StateFlow<List<Goal>> = _goals.asStateFlow()

    // ---------------- 系统 ----------------

    val _shizuku = MutableStateFlow(ShizukuStatus.NotRunning)

    val shizuku: StateFlow<ShizukuStatus> = _shizuku.asStateFlow()

    val _systemAccess = MutableStateFlow(SystemAccessRoute.None)

    val systemAccess: StateFlow<SystemAccessRoute> = _systemAccess.asStateFlow()

    val _kernel = MutableStateFlow(KernelInfo("dsh 0.9.4", "Node.js v22.11.0 (arm64)", true, "proot · Alpine 3.20", true))

    val kernel: StateFlow<KernelInfo> = _kernel.asStateFlow()

    val _caps = MutableStateFlow(
        listOf(
            PhoneCapability("files", "文件访问", "读写共享存储中的工作区与附件", true),
            PhoneCapability("notify", "通知", "运行完成、需要审批时提醒", false),
            PhoneCapability("a11y", "无障碍服务", "读取屏幕内容、模拟点击（手机操作 Agent）", false),
            PhoneCapability("capture", "截图 / 录屏", "让 Agent 看到当前屏幕", false),
            PhoneCapability("overlay", "悬浮窗", "在其他应用上显示运行状态", false),
        ),
    )

    val phoneCapabilities: StateFlow<List<PhoneCapability>> = _caps.asStateFlow()

    val lspServers: StateFlow<List<LspServer>> = MutableStateFlow(
        listOf(
            LspServer("kotlin-language-server", "Kotlin", "运行中", "1.3.13"),
            LspServer("typescript-language-server", "TypeScript", "运行中", "4.3.3"),
            LspServer("pyright", "Python", "未启动", "1.1.380"),
            LspServer("rust-analyzer", "Rust", "未安装", "—"),
        ),
    ).asStateFlow()

    val inspector: StateFlow<List<InspectorNode>> = MutableStateFlow(
        listOf(
            InspectorNode(
                "kernel", "dsh", "运行中",
                listOf(
                    InspectorNode("session-service", "service", "运行中", listOf(InspectorNode("store: sqlite", "storage", "就绪"))),
                    InspectorNode("tool-runtime", "service", "运行中", listOf(InspectorNode("bash#1", "process", "空闲"), InspectorNode("str_replace_editor", "tool", "就绪"))),
                    InspectorNode("sandbox", "proot", "就绪", listOf(InspectorNode("alpine 3.20", "rootfs", "已挂载"))),
                    InspectorNode("scheduler", "service", "运行中"),
                ),
            ),
            InspectorNode(
                "mcp", "client", "部分可用",
                listOf(InspectorNode("filesystem", "stdio", "已连接"), InspectorNode("github", "http", "错误")),
            ),
            InspectorNode("bridge", "M0", "已连接", listOf(InspectorNode("transport", "stdio", "正常"))),
        ),
    ).asStateFlow()

    // ---------------- 终端 ----------------

    val _terminals = MutableStateFlow<List<TerminalSession>>(emptyList())

    val terminals: StateFlow<List<TerminalSession>> = _terminals.asStateFlow()
}
