package app.hoshino.harness.core

import app.hoshino.harness.workbench.LocalTrigger
import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

/** Only adapts the real dsh Session Controller/Gateway to the ZIP's unmodified event reducer. */
class DshHarnessClient internal constructor(
    context: Context,
    launcher: dev.hoshino.bridge.KernelLauncher,
    identityStore: MeshIdentityStore? = null,
) : UnavailableHarnessClient() {
    constructor(context: Context) : this(context, dev.hoshino.bridge.ProotKernelLauncher())
    private val session = DshClientState(context, launcher, identityStore)
    override val supportedPermissionTiers get() = session.supportedPermissionTiers
    override fun describeFailure(failure: Throwable) = session.describeFailure(failure)
    override val shizuku get() = session.shizuku
    override suspend fun refreshShizuku() = session.refreshShizuku()
    override suspend fun requestShizukuPermission() = session.requestShizukuPermission()
    override val systemAccess: StateFlow<SystemAccessRoute> get() = session.systemAccess
    override suspend fun refreshSystemAccess():SystemAccessRoute = session.refreshSystemAccess()
    val chatGptAuth:dev.hoshino.bridge.ChatGptAuth get() = session.chatGptAuth
    val runtime get() = session.runtime
    override val events get() = session.events
    override val connection get() = session.connection
    override val kernel get() = session.kernel
    override val sessions get() = session.sessions
    override val workspaces get() = session.workspaces
    override val providers get() = session.providers
    override val routing get() = session.routing
    override val catalog get() = session.catalog
    val approvalStates get() = session.approvalStates
    override val terminals get() = session.terminals
    override val plugins get() = session.plugins
    override val skills get() = session.skills
    override val mcpServers:StateFlow<List<McpServer>> get() = session.mcpServers
    override fun mcpConfig(name:String) = session.mcpConfig(name)
    override suspend fun refreshMcp() = session.refreshMcp()
    override suspend fun saveMcpServers(configs:List<app.hoshino.harness.mcp.McpServerConfig>) = session.saveMcpServers(configs)
    override suspend fun upsertMcpServer(server:McpServer) = session.upsertMcpServer(server)
    override suspend fun removeMcpServer(serverId:String) = session.removeMcpServer(serverId)
    override suspend fun setMcpToolEnabled(serverId:String,toolName:String,enabled:Boolean) = session.setMcpToolEnabled(serverId, toolName, enabled)
    override suspend fun setMcpTrusted(name:String,trusted:Boolean) = session.setMcpTrusted(name, trusted)
    override suspend fun setMcpEnabled(name:String,enabled:Boolean) = session.setMcpEnabled(name, enabled)
    override suspend fun mcpAction(name:String,op:String) = session.mcpAction(name, op)
    override val inspector get() = session.inspector
    override val uiCustomization get() = session.uiCustomization
    override val uiCustomizationError get() = session.uiCustomizationError
    override val configurationRollbackSupported get() = session.configurationRollbackSupported
    val m2 get() = session.m2
    override val presets get() = session.presets
    val workspaceDav get() = session.workspaceDav
    val files get() = session.files
    override val preferredSessionId:String? get() = session.preferredSessionId
    fun startKernel() = session.startKernel()
    fun stopKernel() = session.stopKernel()
    suspend fun closeForRestore() = session.closeForRestore()
    fun disposeAfterRestore() = session.disposeAfterRestore()
    override suspend fun restartKernel() = session.restartKernel()
    override suspend fun kernelLogs() = session.kernelLogs()
    suspend fun api() = session.api()
    override suspend fun respondApproval(sessionId: String,approvalId: String,decision: ApprovalDecision) = session.respondApproval(sessionId, approvalId, decision)
    override suspend fun answerQuestion(sessionId:String,questionId:String,answer:String) = session.answerQuestion(sessionId, questionId, answer)
    suspend fun refreshSessions() = session.refreshSessions()
    override suspend fun searchSessions(query:String):SessionSearchResults = session.searchSessions(query)
    override suspend fun createSession(workspaceId: String,presetId: String,tier: PermissionTier): SessionInfo = session.createSession(workspaceId, presetId, tier)
    override suspend fun renameSession(sessionId: String,title: String) = session.renameSession(sessionId, title)
    override suspend fun forkSession(sessionId: String): SessionInfo = session.forkSession(sessionId)
    override suspend fun setSessionTier(sessionId: String,tier: PermissionTier) = session.setSessionTier(sessionId, tier)
    /**
     * One user turn with kernel recovery: an orphaned/crashed kernel (session.lock still held → "is already owned by an
     * active write handle", or the loopback link dropped) restarts the kernel and retries once; a busy session cancels the
     * stale turn and waits for idle instead of failing; a session the kernel no longer has open is reloaded via session/list.
     */
    override suspend fun send(sessionId: String,text: String,attachments: List<Attachment>,options: TurnOptions) = session.send(sessionId, text, attachments, options)
    internal suspend fun dispatchLocalRule(rule: LocalTrigger, dispatchId: String) = session.dispatchLocalRule(rule, dispatchId)
    /** Room-only local workbench adapter. No UI activation, automatic reconnect, or queued offline replay. */
    internal suspend fun createSquadMemberSession(roomId: String, title: String): String = session.createSquadMemberSession(roomId, title)
    /** Called only for a locally confirmed room deletion after its plan has drained. No provider
     * request, workspace mutation, deletion of referenced originals or reliance on a display name. */
    internal suspend fun retireSquadRoom(roomId:String,candidates:Set<String>,protected:Set<String>) = session.retireSquadRoom(roomId, candidates, protected)
    internal suspend fun promptSquadMember(sessionId: String, body: String, model: ModelRef, effort: app.hoshino.harness.squad.SquadEffortDecision, images: List<app.hoshino.harness.squad.SquadFileInfo> = emptyList()) = session.promptSquadMember(sessionId, body, model, effort, images)
    internal suspend fun steerSquadMember(id: String, text: String) = session.steerSquadMember(id, text)
    internal suspend fun recoverSquadMemberTurn(id: String, startId: String): SquadTurnReceipt? = session.recoverSquadMemberTurn(id, startId)
    internal suspend fun hasLiveCard(sid:String,call:String) = session.hasLiveCard(sid, call)
    internal suspend fun stopSquadMember(id: String) = session.stopSquadMember(id)
    /**
     * m3.5-beta.3: `session/selectModel` answers session/model-unavailable when the kernel has no usable route for the model
     * (see [ModelUnavailable]). The kernel's provider set can lag behind the app's (a refused reload, a capability update
     * stored after the last reload), so reload it once and ask again; a second refusal becomes a Chinese explanation.
     */
    internal suspend fun bindStudioSession(sid:String,id:String) = session.bindStudioSession(sid, id)
    internal suspend fun sendWithStudioMention(sid:String,id:String,text:String,attachments:List<Attachment>,options:TurnOptions) = session.sendWithStudioMention(sid, id, text, attachments, options)
    internal suspend fun submitStudioTrial(sid:String, draft:JSONObject, input:String):JSONObject = session.submitStudioTrial(sid, draft, input)
    /** Safe actions have explicit schemas. Never pass through arbitrary tool arguments, files, shell or endpoints. */
    internal suspend fun runLiveStatus(sid:String, payload:JSONObject):String = session.runLiveStatus(sid, payload)
    fun restoreVisibleCache() = session.restoreVisibleCache()
    fun hasWaitingMessages() = session.hasWaitingMessages()
    fun cancelWaiting(id:String) = session.cancelWaiting(id)
    fun restoreWaitingMessages() = session.restoreWaitingMessages()
    override suspend fun steer(sessionId: String,text: String) = session.steer(sessionId, text)
    /**
     * 插话：dsh 原生 `session/prompt mode=steer`，消息进 inbox 的 next-step，在下一次模型请求前被当前任务认领，不另开任务。
     * 气泡与「已收到 → 已加入当前任务」的状态都从持久化的 inbox 事件推出（见 [SteerTracker]），重放后一致。
     */
    override suspend fun steer(sessionId: String,text: String,attachments:List<Attachment>) = session.steer(sessionId, text, attachments)
    /**
     * 撤回插话（m2.10 T1，对照 Mika 0.1.27 9bd29de）：dsh 原生 `session/updateQueue {action:{kind:"remove"}}`。
     * 内核串行处理 inbox：模型先取走则返回 `session/queue-item-not-found`，撤回与取走只有一个成功。
     * 先记下意图再发请求，移除事件即使先于响应到达也记为「已撤回」。
     */
    override suspend fun withdrawSteer(sessionId: String,itemId: String):SteerWithdrawal = session.withdrawSteer(sessionId, itemId)
    override suspend fun compact(sessionId: String) = session.publish(compactSession(sessionId))
    override suspend fun truncateHistory(sessionId:String,fromSeq:Int,toSeq:Int?,discardItemIds:List<String>) = session.truncateHistory(sessionId, fromSeq, toSeq, discardItemIds)
    override suspend fun modelHealth(provider: String): JSONObject = session.modelHealth(provider)
    override suspend fun stabilityDiagnostics():String = session.stabilityDiagnostics()
    override suspend fun stabilityControl(request:JSONObject):JSONObject = session.stabilityControl(request)
    suspend fun executorControl(request: JSONObject, bearer: String = ""): JSONObject = session.executorControl(request, bearer)
    override suspend fun stop(sessionId: String) = session.stop(sessionId)
    override suspend fun setPinned(sessionId:String,pinned:Boolean) = session.setPinned(sessionId, pinned)
    override suspend fun deleteSession(sessionId:String) = session.deleteSession(sessionId)
    /**
     * 删除会话。dsh 没有删除接口，也不改它的源码：
     * 1) 立刻隐藏（墓碑）、停止、归档、取消订阅，清除插件侧（审批覆盖、会话提示词、策略选项、定时任务）与 Android 侧（交付记录、附件原件、缓存、元数据、等待消息）的数据；
     * 2) dsh 的会话 JSONL 目录在内核不运行时删除（[SessionPurge]，下一次启动内核前；内核本来就没运行时当场删）。
     */
    override suspend fun deleteSessions(sessionIds:List<String>) = session.deleteSessions(sessionIds)
    override suspend fun exportSession(sessionId:String):String = session.exportSession(sessionId)
    /** 导出：插件读 dsh 会话日志写成 Markdown/JSON，这里去掉已知密钥后存到「下载/Hoshino」，并留一份缓存副本供分享。 */
    override suspend fun exportSessionFile(sessionId:String,format:SessionExportFormat):ExportedSession = session.exportSessionFile(sessionId, format)
    override suspend fun approvalState(sessionId:String?):ApprovalState = session.approvalState(sessionId)
    override suspend fun setApprovalMode(sessionId:String?,mode:ApprovalMode,scope:ApprovalScope):ApprovalState = session.setApprovalMode(sessionId, mode, scope)
    suspend fun setChatGptEnabled(enabled:Boolean) = session.setChatGptEnabled(enabled)
    /** Refresh just the account's catalog; no inference and no change to model routing. */
    suspend fun refreshChatGptModels(): Boolean = session.refreshChatGptModels()
    fun beginChatGptLogin(openBrowser:(String)->Unit) = session.beginChatGptLogin(openBrowser)
    override suspend fun upsertProvider(provider: Provider) = session.upsertProvider(provider)
    override suspend fun deleteProvider(providerId: String) = session.deleteProvider(providerId)
    override suspend fun probeWebSearch(provider: Provider, modelId: String): String = session.probeWebSearch(provider, modelId)
    override suspend fun setProviderEnabled(providerId: String,enabled: Boolean) = session.setProviderEnabled(providerId, enabled)
    override suspend fun setRouting(routing: ModelRouting) = session.setRouting(routing)
    suspend fun control(action:String,request:JSONObject=JSONObject()):JSONObject = session.control(action, request)
    suspend fun m2Control(operation:String,request:JSONObject=JSONObject()):JSONObject = session.m2Control(operation, request)
    override suspend fun setSessionPreset(sessionId:String,presetId:String) = session.setSessionPreset(sessionId, presetId)
    override suspend fun upsertPreset(preset:AgentPreset) = session.upsertPreset(preset)
    /**
     * m2.9: an empty tool selection is written as "no tools field" (= every tool, including ones added later such as
     * phone_*). Writing `"tools": []` used to disable every tool for an edited or copied preset. Only chat keeps [].
     */
    internal fun presetRow(preset:AgentPreset):JSONObject = session.presetRow(preset)
    override suspend fun deletePreset(presetId:String) = session.deletePreset(presetId)
    suspend fun refreshControl() = session.refreshControl()
    override suspend fun configurationSnapshots():List<String> = session.configurationSnapshots()
    override suspend fun rollbackConfiguration(snapshotId:String) = session.rollbackConfiguration(snapshotId)
    override suspend fun setPluginEnabled(pluginId:String,enabled:Boolean) = session.setPluginEnabled(pluginId, enabled)
    override suspend fun removePlugin(pluginId:String) = session.removePlugin(pluginId)
    override suspend fun installPluginFromGit(spec:String):Result<Plugin> = session.installPluginFromGit(spec)
    override suspend fun linkLocalPlugin(path:String):Result<Plugin> = session.linkLocalPlugin(path)
    val marketService get() = session.marketService
    override suspend fun market(op:String,args:JSONObject):JSONObject = session.market(op, args)
    override suspend fun installFromMarket(source:String,name:String,version:String?,force:Boolean):Result<Plugin> = session.installFromMarket(source, name, version, force)
    override suspend fun uninstallFromMarket(name:String):Result<Unit> = session.uninstallFromMarket(name)
    override suspend fun marketReadme(name:String):String? = session.marketReadme(name)
    override suspend fun installPluginFromZip(archive:java.io.File,name:String):Result<Plugin> = session.installPluginFromZip(archive, name)
    override suspend fun readPluginConfig(pluginId:String) = session.readPluginConfig(pluginId)
    override suspend fun writePluginConfig(pluginId:String,content:String) = session.writePluginConfig(pluginId, content)
    override suspend fun createSkill(name:String,description:String,content:String) = session.createSkill(name, description, content)
    override suspend fun resolveDiff(sessionId:String,diffId:String,accept:Boolean) = session.resolveDiff(sessionId, diffId, accept)
    override suspend fun addWorkspace(name:String,path:String):Workspace = session.addWorkspace(name, path)
    override suspend fun searchWorkspaceFiles(workspaceId:String,query:String) = session.searchWorkspaceFiles(workspaceId, query)
    override suspend fun setArchived(sessionId:String,archived:Boolean) = session.setArchived(sessionId, archived)
    override suspend fun openTerminal():String = session.openTerminal()
    override suspend fun closeTerminal(terminalId:String) = session.closeTerminal(terminalId)
    override suspend fun terminalInput(terminalId:String,input:String) = session.terminalInput(terminalId, input)
    override val sessionRestoreSupported get() = session.sessionRestoreSupported
    override fun releaseSession(sessionId:String) = session.releaseSession(sessionId)
    override fun retainSession(sessionId:String) = session.retainSession(sessionId)
    override fun activateSession(sessionId:String) = session.activateSession(sessionId)
    /** 在 dsh 会话日志里找到这次调用的 tool/result，把完整文本写入可分享的缓存文件。 */
    override suspend fun fullToolOutput(sessionId:String,callId:String):java.io.File? = session.fullToolOutput(sessionId, callId)
    override suspend fun fetchModels(provider: Provider): List<ModelInfo> = session.fetchModels(provider)
    /**
     * m2.10：真调一次模型（见 dev.hoshino.bridge.ProviderLiveTest）。候选是草稿里配置的模型，没有就先拉列表；
     * 5xx、零额度换下一个候选，全是 5xx 才判整家不可用。返回的说明已脱敏。
     */
    override suspend fun testProvider(provider: Provider): Result<String> = session.testProvider(provider)
    val openRouterAccount:dev.hoshino.bridge.OpenRouterAccount get() = session.openRouterAccount
    fun beginOpenRouterLogin(openBrowser:(String)->Unit) = session.beginOpenRouterLogin(openBrowser)
    /** 退出只清本机：删掉供应商与 Keystore 里的 Key，不调用 OpenRouter。 */
    suspend fun signOutOpenRouter() = session.signOutOpenRouter()
}
