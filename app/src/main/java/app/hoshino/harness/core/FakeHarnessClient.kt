package app.hoshino.harness.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 纯本地模拟的内核：不联网、不调用任何模型。
 * 发送消息后按脚本产生全部消息组件（思考、工具、终端、diff、审批、提问、子代理、Todo、Goal、定时任务、Markdown、用量），
 * 用于开发 UI 和演示。接入 dsh 后整体替换为 DshHarnessClient（见 README）。
 */
class FakeHarnessClient(
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : HarnessClient {
    private val session = DemoClientState(scope)
    override val supportedPermissionTiers get() = session.supportedPermissionTiers
    override val events: SharedFlow<HarnessEvent> get() = session.events
    override val connection: StateFlow<ConnectionState> get() = session.connection
    override val workspaces: StateFlow<List<Workspace>> get() = session.workspaces
    override val sessions: StateFlow<List<SessionInfo>> get() = session.sessions
    override suspend fun addWorkspace(name: String, path: String): Workspace = session.addWorkspace(name, path)
    override suspend fun createSession(workspaceId: String, presetId: String, tier: PermissionTier): SessionInfo = session.createSession(workspaceId, presetId, tier)
    override suspend fun renameSession(sessionId: String, title: String) = session.renameSession(sessionId, title)
    override suspend fun forkSession(sessionId: String): SessionInfo = session.forkSession(sessionId)
    override suspend fun exportSession(sessionId: String): String = session.exportSession(sessionId)
    override suspend fun setArchived(sessionId: String, archived: Boolean) = session.setArchived(sessionId, archived)
    override suspend fun setPinned(sessionId: String, pinned: Boolean) = session.setPinned(sessionId, pinned)
    override suspend fun approvalState(sessionId: String?) = session.approvalState(sessionId)
    override suspend fun setApprovalMode(sessionId: String?, mode: ApprovalMode, scope: ApprovalScope) = session.setApprovalMode(sessionId, mode, scope)
    override suspend fun deleteSession(sessionId: String) = session.deleteSession(sessionId)
    override suspend fun setSessionTier(sessionId: String, tier: PermissionTier) = session.setSessionTier(sessionId, tier)
    override suspend fun setSessionPreset(sessionId: String, presetId: String) = session.setSessionPreset(sessionId, presetId)
    override suspend fun searchWorkspaceFiles(workspaceId: String, query: String): List<String> = session.searchWorkspaceFiles(workspaceId, query)
    override suspend fun send(sessionId: String, text: String, attachments: List<Attachment>, options: TurnOptions) = session.send(sessionId, text, attachments, options)
    override suspend fun steer(sessionId: String, text: String) = session.steer(sessionId, text)
    override suspend fun stop(sessionId: String) = session.stop(sessionId)
    override suspend fun respondApproval(sessionId: String, approvalId: String, decision: ApprovalDecision) = session.respondApproval(sessionId, approvalId, decision)
    override suspend fun answerQuestion(sessionId: String, questionId: String, answer: String) = session.answerQuestion(sessionId, questionId, answer)
    override suspend fun resolveDiff(sessionId: String, diffId: String, accept: Boolean) = session.resolveDiff(sessionId, diffId, accept)
    override suspend fun compact(sessionId: String) = session.compact(sessionId)
    override val slashCommands: StateFlow<List<SlashCommand>> get() = session.slashCommands
    override val catalog: List<CatalogProvider> get() = session.catalog
    override val providers: StateFlow<List<Provider>> get() = session.providers
    override val routing: StateFlow<ModelRouting> get() = session.routing
    override suspend fun upsertProvider(provider: Provider) = session.upsertProvider(provider)
    override suspend fun deleteProvider(providerId: String) = session.deleteProvider(providerId)
    override suspend fun setProviderEnabled(providerId: String, enabled: Boolean) = session.setProviderEnabled(providerId, enabled)
    override suspend fun testProvider(provider: Provider): Result<String> = session.testProvider(provider)
    override suspend fun fetchModels(provider: Provider): List<ModelInfo> = session.fetchModels(provider)
    override suspend fun setRouting(routing: ModelRouting) = session.setRouting(routing)
    override val presets: StateFlow<List<AgentPreset>> get() = session.presets
    override suspend fun upsertPreset(preset: AgentPreset) = session.upsertPreset(preset)
    override suspend fun deletePreset(presetId: String) = session.deletePreset(presetId)
    override val plugins: StateFlow<List<Plugin>> get() = session.plugins
    override val restartRequired: StateFlow<Boolean> get() = session.restartRequired
    override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean) = session.setPluginEnabled(pluginId, enabled)
    override suspend fun installPluginFromGit(spec: String): Result<Plugin> = session.installPluginFromGit(spec)
    override suspend fun linkLocalPlugin(path: String): Result<Plugin> = session.linkLocalPlugin(path)
    override suspend fun removePlugin(pluginId: String) = session.removePlugin(pluginId)
    override suspend fun readPluginConfig(pluginId: String): String = session.readPluginConfig(pluginId)
    override suspend fun writePluginConfig(pluginId: String, content: String) = session.writePluginConfig(pluginId, content)
    override val skills: StateFlow<List<Skill>> get() = session.skills
    override suspend fun setSkillEnabled(skillId: String, enabled: Boolean) = session.setSkillEnabled(skillId, enabled)
    override suspend fun createSkill(name: String, description: String, content: String) = session.createSkill(name, description, content)
    override val mcpServers: StateFlow<List<McpServer>> get() = session.mcpServers
    override suspend fun upsertMcpServer(server: McpServer) = session.upsertMcpServer(server)
    override suspend fun removeMcpServer(serverId: String) = session.removeMcpServer(serverId)
    override suspend fun setMcpToolEnabled(serverId: String, toolName: String, enabled: Boolean) = session.setMcpToolEnabled(serverId, toolName, enabled)
    override val hooks: StateFlow<List<Hook>> get() = session.hooks
    override val webhooks: StateFlow<List<WebhookRule>> get() = session.webhooks
    override suspend fun upsertHook(hook: Hook) = session.upsertHook(hook)
    override suspend fun removeHook(hookId: String) = session.removeHook(hookId)
    override suspend fun upsertWebhook(rule: WebhookRule) = session.upsertWebhook(rule)
    override suspend fun removeWebhook(ruleId: String) = session.removeWebhook(ruleId)
    override val schedules: StateFlow<List<Schedule>> get() = session.schedules
    override suspend fun upsertSchedule(schedule: Schedule) = session.upsertSchedule(schedule)
    override suspend fun setScheduleEnabled(scheduleId: String, enabled: Boolean) = session.setScheduleEnabled(scheduleId, enabled)
    override suspend fun runScheduleNow(scheduleId: String) = session.runScheduleNow(scheduleId)
    override suspend fun deleteSchedule(scheduleId: String) = session.deleteSchedule(scheduleId)
    override val goals: StateFlow<List<Goal>> get() = session.goals
    override suspend fun upsertGoal(goal: Goal) = session.upsertGoal(goal)
    override suspend fun setGoalStatus(goalId: String, status: GoalStatus) = session.setGoalStatus(goalId, status)
    override val shizuku: StateFlow<ShizukuStatus> get() = session.shizuku
    override val systemAccess: StateFlow<SystemAccessRoute> get() = session.systemAccess
    override suspend fun refreshSystemAccess(): SystemAccessRoute = session.refreshSystemAccess()
    override suspend fun refreshShizuku() = session.refreshShizuku()
    override suspend fun requestShizukuPermission() = session.requestShizukuPermission()
    override val kernel: StateFlow<KernelInfo> get() = session.kernel
    override suspend fun restartKernel() = session.restartKernel()
    override suspend fun kernelLogs(): List<String> = session.kernelLogs()
    override val phoneCapabilities: StateFlow<List<PhoneCapability>> get() = session.phoneCapabilities
    override suspend fun requestCapability(capabilityId: String) = session.requestCapability(capabilityId)
    override val lspServers: StateFlow<List<LspServer>> get() = session.lspServers
    override val inspector: StateFlow<List<InspectorNode>> get() = session.inspector
    override val terminals: StateFlow<List<TerminalSession>> get() = session.terminals
    override suspend fun openTerminal(): String = session.openTerminal()
    override suspend fun closeTerminal(terminalId: String) = session.closeTerminal(terminalId)
    override suspend fun terminalInput(terminalId: String, input: String) = session.terminalInput(terminalId, input)
}
