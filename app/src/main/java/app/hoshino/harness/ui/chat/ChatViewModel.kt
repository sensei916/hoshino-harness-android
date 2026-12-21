// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
// (m2.10 T1 steer withdraw/edit: 0.1.27 · 9bd29de ChatViewModel.withdrawSteer/editSteer, MessageMenu; re-implemented over dsh session/updateQueue.)
package app.hoshino.harness.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.hoshino.harness.core.ApprovalDecision
import app.hoshino.harness.core.ApprovalMode
import app.hoshino.harness.core.ApprovalModeRules
import app.hoshino.harness.core.ApprovalScope
import app.hoshino.harness.core.ApprovalState
import app.hoshino.harness.core.ExportedSession
import app.hoshino.harness.core.SessionExportFormat
import app.hoshino.harness.core.Attachment
import app.hoshino.harness.core.AttachmentKind
import app.hoshino.harness.core.HarnessEvent
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.ModelInfo
import app.hoshino.harness.core.ModelRef
import app.hoshino.harness.core.PermissionTier
import app.hoshino.harness.core.Provider
import app.hoshino.harness.core.QueuedMessage
import app.hoshino.harness.core.ReasoningEffort
import app.hoshino.harness.core.SessionInfo
import app.hoshino.harness.core.SessionState
import app.hoshino.harness.core.TurnOptions
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 输入框草稿与本轮选项 */
data class ComposerState(
    val workspaceId: String = "ws-default",
    val presetId: String = "standard",
    val tier: PermissionTier = PermissionTier.WorkspaceWrite,
    val model: ModelRef? = null,
    val effort: ReasoningEffort = ReasoningEffort.Medium,
    val planMode: Boolean = false,
    val attachments: List<Attachment> = emptyList(),
)

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel : ViewModel() {
    private val client = Hoshino.client
    private val store = Hoshino.store

    val connection = client.connection
    val sessions = client.sessions
    val workspaces = client.workspaces
    val presets = client.presets
    val providers = client.providers
    val routing = client.routing
    val shizuku = client.shizuku
    val systemAccess = client.systemAccess
    val supportedPermissionTiers = client.supportedPermissionTiers
    private val submission=Mutex()
    internal val drafts = ConversationDrafts()
    private var navigationRevision = 0L
    val uiCustomization=client.uiCustomization
    val slashCommands = combine(client.slashCommands,uiCustomization) { commands,custom ->
        (custom.commands.map{app.hoshino.harness.core.SlashCommand(it.name,it.description,"用户覆盖")}+commands).distinctBy{it.name}
    }.stateIn(viewModelScope,SharingStarted.Eagerly,client.slashCommands.value)

    private val _currentId = MutableStateFlow<String?>(client.preferredSessionId)
    val currentId: StateFlow<String?> = _currentId.asStateFlow()

    val current: StateFlow<SessionInfo?> = combine(_currentId, client.sessions) { id, list -> list.firstOrNull { it.id == id } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val session: StateFlow<SessionState> = _currentId
        .flatMapLatest { id -> if (id == null) flowOf(SessionState()) else store.state(id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, client.preferredSessionId?.let{store.state(it).value}?:SessionState())

    private val _composer = MutableStateFlow(ComposerState())
    val composer: StateFlow<ComposerState> = _composer.asStateFlow()

    private val _fileSuggestions = MutableStateFlow<List<String>>(emptyList())
    val fileSuggestions: StateFlow<List<String>> = _fileSuggestions.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** 一次性提示（Toast） */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val errors=CoroutineExceptionHandler { _, failure ->
        _messages.tryEmit(client.describeFailure(failure))
    }
    private var startupRestored=false

    // ---------- 审批档 ----------
    private val _approval = MutableStateFlow(ApprovalState())
    /** 当前会话（或尚未创建的新会话）实际生效的审批档。 */
    val approval: StateFlow<ApprovalState> = _approval.asStateFlow()
    /** 新会话还没创建时选的「仅本会话」档，创建后立即应用。 */
    private var pendingSessionMode: ApprovalMode? = null
    private val _exports = MutableSharedFlow<ExportedSession>(extraBufferCapacity = 4)
    /** 导出完成：界面据此打开系统分享。 */
    val exports: SharedFlow<ExportedSession> = _exports.asSharedFlow()
    /** 读与写审批档串行，避免较早发出的读取在写入之后返回、把界面盖回旧档。 */
    private val approvalLock = Mutex()
    fun refreshApproval() = viewModelScope.launch(errors) { approvalLock.withLock {
        val id = _currentId.value
        if (client.connection.value != app.hoshino.harness.core.ConnectionState.Connected) return@launch
        val state = client.approvalState(id)
        val pending = pendingSessionMode
        _approval.value = if (id == null && pending != null) ApprovalModeRules.apply(state, pending, ApprovalScope.Session) else state
    } }

    /** 切换审批档；[scope] 为本会话 / 设为默认 / 跟随默认。 */
    fun setApprovalMode(mode: ApprovalMode, scope: ApprovalScope) = viewModelScope.launch(errors) { approvalLock.withLock {
        val id = _currentId.value
        if (id == null && scope != ApprovalScope.Default) {
            // 新会话还没创建：先记下，发送第一条消息创建会话后再写入内核。
            pendingSessionMode = if (scope == ApprovalScope.FollowDefault) null else mode
            _approval.value = ApprovalModeRules.apply(_approval.value, mode, scope)
        } else {
            _approval.value = client.setApprovalMode(id, mode, scope)
        }
        _messages.tryEmit(
            "审批：${_approval.value.effective.label}" + if (scope == ApprovalScope.Default) "（已设为默认）" else "",
        )
    } }

    init {
        viewModelScope.launch(errors) { combine(_currentId, client.connection) { id, c -> id to c }.collect { refreshApproval() } }
        viewModelScope.launch(errors){client.sessions.collect{rows->if(!startupRestored&&rows.isNotEmpty()){startupRestored=true;client.preferredSessionId?.takeIf{id->rows.any{it.id==id}}?.let{openSession(it)}}}}
        // 本轮结束后自动发送排队消息
        viewModelScope.launch(errors) {
            client.events.filterIsInstance<HarnessEvent.TurnFinished>().collect { e ->
                if (!e.replayed && !e.cancelled && e.failure == null) {
                    delay(250)
                    // This queue is one user-initiated handoff, not a reason to retry on replay or
                    // to use the model/permissions of a different open conversation.
                    val next = store.claimFollowup(e) ?: return@collect
                    val picked = checkNotNull(next.turnOptions)
                    try { client.send(e.sessionId, next.text, next.attachments, recheckTurn(e.sessionId, picked)) }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (failure: Exception) {
                        recordFailedSend(e.sessionId, next.text, next.attachments, null, failure, picked)
                    }
                }
            }
        }
        // m2.32：AI 用 reasoning_level 改了推理等级 → 当前会话的滑块跟着变（下一条消息起按新档发）。
        viewModelScope.launch(errors) {
            app.hoshino.harness.core.ReasoningBus.changes.collect { ch -> if (ch.sessionId == _currentId.value || _currentId.value == null) setEffort(ch.level) }
        }
        // 首次出现模型时自动选中主对话模型
        viewModelScope.launch(errors) {
            combine(client.providers, client.routing) { p, r -> p to r }.collect { (p, r) ->
                val cur = _composer.value.model
                val valid = cur != null && p.any { pr -> pr.id == cur.providerId && pr.models.any { it.id == cur.modelId } }
                if (!valid) {
                    val ref = r.main ?: p.firstOrNull { it.enabled && it.models.isNotEmpty() }?.let { ModelRef(it.id, it.models.first().id) }
                    val info = ref?.let { findModel(p, it) }
                    _composer.update { it.copy(model = ref, effort = info?.defaultEffort ?: it.effort) }
                }
            }
        }
    }

    private fun findModel(list: List<Provider>, ref: ModelRef): ModelInfo? =
        list.firstOrNull { it.id == ref.providerId }?.models?.firstOrNull { it.id == ref.modelId }

    fun modelInfo(ref: ModelRef?): ModelInfo? = ref?.let { findModel(providers.value, it) }
    suspend fun searchSessions(query:String):app.hoshino.harness.core.SessionSearchResults = try {client.searchSessions(query)} catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled} catch(failure:Exception){throw IllegalStateException(client.describeFailure(failure))}

    private fun options(): TurnOptions {
        val c = _composer.value
        val owner = _currentId.value
        val tier = if (owner == null) c.tier else client.sessions.value.firstOrNull { it.id == owner }?.tier ?: c.tier
        return TurnOptions(c.presetId, supportedTier(tier), c.model, c.effort, c.planMode)
    }
    private fun recheckTurn(id: String?, picked: TurnOptions): TurnOptions {
        val tierNow = if (id == null) _composer.value.tier else client.sessions.value.firstOrNull { it.id == id }?.tier
        return restrictForFollowup(picked, tierNow, supportedPermissionTiers)
            ?: error("原对话已关闭或权限已收回，这条没有发送。")
    }

    private fun supportedTier(tier: PermissionTier)=tier.takeIf { it in supportedPermissionTiers } ?: PermissionTier.WorkspaceWrite

    // ---------- 会话 ----------

    private val livePending=MutableStateFlow<Pair<String,String>?>(null)
    val liveDraft=livePending.asStateFlow()
    fun setLiveDraft(id:String,value:String){ if(id==_currentId.value)livePending.value=id to value }
    fun clearLiveDraft(){livePending.value=null}
    suspend fun studioChoices()=app.hoshino.harness.core.readStudioChoices(client)
    fun openCustomAi(id:String,done:()->Unit)=viewModelScope.launch(errors) {
        val kernel=client as? app.hoshino.harness.core.DshHarnessClient ?: error("此功能需要本地内核")
        val row=studioChoices().firstOrNull{it.id==id} ?: error("智能体已更新，请重新选择")
        val session=client.createSession(_composer.value.workspaceId,"standard",PermissionTier.WorkspaceWrite)
        kernel.bindStudioSession(session.id,id)
        client.renameSession(session.id,row.name)
        client.setPinned(session.id,true)
        openSession(session.id);row.primary?.let(::setModel);done()
    }
    /** Auto-open a real, newly completed proposal only in its visible direct chat. Replays/messages cannot open the studio. */
    suspend fun watchStudioReview(sid:String,onPending:(String)->Unit){
        val pending=mutableMapOf<String,StringBuilder>()
        client.events.collect { e ->
            if(e.sessionId!=sid || _currentId.value!=sid)return@collect
            when(e){
                is app.hoshino.harness.core.HarnessEvent.ToolCallStarted -> if(e.recordedAt==null && e.name=="custom_ai_propose_patch" && pending.size<8)pending[e.id]=StringBuilder()
                is app.hoshino.harness.core.HarnessEvent.ToolCallOutput -> pending[e.id]?.let{if(it.length+e.delta.length<=65536)it.append(e.delta) else pending.remove(e.id)}
                is app.hoshino.harness.core.HarnessEvent.ToolCallFinished -> pending.remove(e.id)?.let{buf->
                    if(e.status==app.hoshino.harness.core.ToolStatus.Success)app.hoshino.harness.core.studioProposalReference(buf.toString())?.let(onPending)
                }
                is app.hoshino.harness.core.HarnessEvent.TurnFinished->pending.clear()
                else->Unit
            }
        }
    }
    fun handleLiveAction(action:app.hoshino.harness.core.LiveSurfaceAction,openOrigin:Boolean,
                         review:(String)->Unit,draft:(String,String)->Unit) = viewModelScope.launch(errors) {
        val ctx=checkNotNull(Hoshino.applicationContext)
        val bound=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){app.hoshino.harness.core.LiveSurfaceStore.resolve(ctx,action)} ?: error("卡片来源已失效")
        val sid=bound.sessionId
        check(client.sessions.value.any{it.id==sid}){"原会话不在单聊列表；请回原群使用卡片"}
        if(sid!=_currentId.value) {
            check(openOrigin && bound.kind=="send_structured_reply"){"请先打开这张卡片的原会话"}
            openSession(sid)
        }
        when(bound.kind) {
            "send_structured_reply" -> draft(sid,bound.payload.toString().take(16000))
            "propose_custom_ai_patch" -> review(bound.payload.getString("profileId")+":"+bound.payload.getString("proposalId"))
            "request_tool_execution" -> {
                val kernel=client as? app.hoshino.harness.core.DshHarnessClient ?: error("需要已连接的本机内核")
                val text=kernel.runLiveStatus(sid,bound.payload)
                if(sid==_currentId.value)_messages.tryEmit(text)
            }
        }
    }
    fun newSession() {
        if (_currentId.value != null) drafts.releaseEmpty(_currentId.value)
        navigationRevision++
        startupRestored=true
        pendingSessionMode=null
        _currentId.value = null
        _composer.update { it.copy(attachments = emptyList(), planMode = false) }
    }

    fun openSession(id: String) {
        if (id != _currentId.value) drafts.releaseEmpty(_currentId.value)
        navigationRevision++
        client.activateSession(id)
        _currentId.value = id
        val s = client.sessions.value.firstOrNull { it.id == id } ?: return
        _composer.update { it.copy(presetId = s.presetId, tier = supportedTier(s.tier), workspaceId = s.workspaceId, attachments = emptyList()) }
    }

    fun selectWorkspace(id: String) = _composer.update { it.copy(workspaceId = id) }

    fun addWorkspace(name: String, path: String) = viewModelScope.launch(errors) {
        val ws = client.addWorkspace(name, path)
        selectWorkspace(ws.id)
    }

    fun rename(id: String, title: String) = viewModelScope.launch(errors) { client.renameSession(id, title) }

    fun fork(id: String) = viewModelScope.launch(errors) {
        val s = client.forkSession(id)
        openSession(s.id)
        _messages.tryEmit("已分叉为新会话")
    }

    fun export(id: String, format: SessionExportFormat = SessionExportFormat.Markdown) = viewModelScope.launch(errors) {
        val result = runCatching { client.exportSessionFile(id, format) }
        result.onSuccess { _messages.tryEmit("已导出到 ${it.displayPath}"); _exports.tryEmit(it) }
            .onFailure { failure ->
                // 旧实现（如演示客户端）只支持 ZIP 路径导出。
                if (failure is UnsupportedOperationException) _messages.tryEmit("已导出：${client.exportSession(id)}") else throw failure
            }
    }

    fun setPinned(id: String, pinned: Boolean) = viewModelScope.launch(errors) {
        client.setPinned(id, pinned)
        _messages.tryEmit(if (pinned) "已置顶" else "已取消置顶")
    }

    fun setArchived(id: String, archived: Boolean) = viewModelScope.launch(errors) {
        client.setArchived(id, archived)
        if (archived && _currentId.value == id) newSession()
        _messages.tryEmit(if (archived) "已归档" else "已取消归档")
    }

    fun delete(id: String) = delete(listOf(id))

    /** 删除一个或多个会话（确认后调用）。当前会话在其中时先切到新会话，界面不再跟它的任务。 */
    fun delete(ids: List<String>) = viewModelScope.launch(errors) {
        if (ids.isEmpty()) return@launch
        if (_currentId.value in ids) newSession()
        client.deleteSessions(ids)
        ids.forEach { store.clear(it); drafts.forget(it) }
        if (failedSend?.sessionId in ids) failedSend = null
        _messages.tryEmit(if (ids.size == 1) "已删除会话" else "已删除 ${ids.size} 个会话")
    }

    // ---------- 发送 ----------

    @Volatile var lastSendClickEpoch:Long=0;private set
    private data class FailedSend(val sessionId: String?, val text: String, val attachments: List<Attachment>,
        val mention: app.hoshino.harness.core.StudioChoice?, val error: String, val options: TurnOptions)
    @Volatile private var failedSend: FailedSend? = null
    private fun recordFailedSend(sessionId: String?, text: String, attachments: List<Attachment>,
        mention: app.hoshino.harness.core.StudioChoice?, failure: Exception, options: TurnOptions) {
        val message = client.describeFailure(failure)
        failedSend = FailedSend(sessionId, text, attachments, mention, message, options)
        _messages.tryEmit(if (_currentId.value == sessionId) message else "另一段对话的消息没有发出去，请回原对话重试。")
    }
    /** Only the matching, genuinely failed send may be retried by a user gesture. */
    fun isFullError(message: String) = ChatErrors.isFullError(message)
    fun canRetry(error: String) = failedSend?.let { it.sessionId == _currentId.value && it.error == error } == true
    fun retryLast(error: String) {
        val last = failedSend ?: return
        if (last.sessionId != _currentId.value || last.error != error) return
        val field = drafts.forSession(last.sessionId)
        val revision = field.revision.takeIf { field.value.text.trim() == last.text }
        submit(last.text, last.mention, last.attachments, last.options) { accepted ->
            if (accepted && revision != null) field.clearIfUnchanged(revision)
        }
    }

    fun send(text: String, mention:app.hoshino.harness.core.StudioChoice?=null,onComplete: (Boolean) -> Unit = {}) =
        submit(text, mention, null, null, onComplete)

    private fun submit(text: String, mention: app.hoshino.harness.core.StudioChoice?,
            originalAttachments: List<Attachment>?, originalOptions: TurnOptions?, onComplete: (Boolean) -> Unit) {
        lastSendClickEpoch=System.currentTimeMillis()
        val trimmed = text.trim()
        val origin = _currentId.value
        val revision = navigationRevision
        val draft = drafts.forSession(origin)
        val composer = _composer.value
        val attachments = originalAttachments ?: composer.attachments
        if (trimmed.isEmpty() && attachments.isEmpty()) { onComplete(false);return }
        if (composer.model==null) { _messages.tryEmit("请先在设置 → 供应商中添加模型");onComplete(false);return }
        if(!submission.tryLock()){onComplete(false);return}
        val picked = originalOptions ?: options()
        val tier = supportedTier(composer.tier)
        var destination = origin
        failedSend = null
        viewModelScope.launch(errors) {
            var accepted=false
            try {
            val turn = if (originalOptions == null) picked else recheckTurn(origin, picked)
            if(composer.tier !in supportedPermissionTiers && _currentId.value == origin) {
                _composer.update { it.copy(tier=tier) }
                _messages.tryEmit("系统完全访问即将支持，当前使用工作区内修改")
            }
            val id = origin ?: run {
                val s = client.createSession(composer.workspaceId, composer.presetId, tier)
                destination = s.id
                if (navigationRevision == revision && _currentId.value == null) {
                    drafts.promoteUnbound(s.id, draft)
                    _currentId.value = s.id
                    pendingSessionMode?.let { mode -> pendingSessionMode = null; approvalLock.withLock { runCatching { _approval.value = client.setApprovalMode(s.id, mode, ApprovalScope.Session) }.onFailure { _messages.tryEmit("审批档未能应用到新会话：" + client.describeFailure(it)) } } }
                }
                s.id
            }
            if(mention!=null){
                check(!store.state(id).value.running){"请等当前轮次结束后再临时召唤"}
                val native=client as? app.hoshino.harness.core.DshHarnessClient ?: error("召唤需要本机内核")
                native.sendWithStudioMention(id,mention.id,trimmed,attachments,turn)
            }else if(client.connection.value!=app.hoshino.harness.core.ConnectionState.Connected){
                client.send(id,trimmed,attachments,turn)
            }else if (store.state(id).value.running) {
                // 插话：任务进行中继续发的消息进入当前任务（下一次模型请求前读到），不另开任务。
                try { client.steer(id, trimmed, attachments) }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (unavailable: app.hoshino.harness.core.DocumentReferenceUnavailable) { throw unavailable }
                catch (failure: dev.hoshino.bridge.KernelRpcException) {
                    // A timeout/lost acknowledgment is not a rejection. Never send that a second
                    // time automatically, and never silently drop its files to make it go through.
                    if (failure.code != "session/steer-unavailable") throw failure
                    if (store.state(id).value.running) {
                        store.enqueue(id, QueuedMessage("q${System.nanoTime()}", trimmed, attachments, turn))
                        _messages.tryEmit("这句没赶上当前回复，会接着发。")
                    } else client.send(id, trimmed, attachments, recheckTurn(id, turn))
                }
            } else {
                client.send(id, trimmed, attachments, turn)
            }
            accepted=true
            if (_currentId.value == id) _composer.update { c -> c.copy(attachments=c.attachments.filterNot { attachment -> attachments.any { it.id==attachment.id } }) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
              catch (failure: Exception) {
                recordFailedSend(destination, trimmed, attachments, mention, failure, picked)
            } finally { submission.unlock();onComplete(accepted) }
        }
    }

    fun stop() {
        val id = _currentId.value ?: return
        Hoshino.applicationContext?.let { app.hoshino.harness.phone.PhoneController.of(it).stop(id, "用户停止") }
        viewModelScope.launch(errors) { client.stop(id) }
    }

    /**
     * 语音插话：任务在跑时按住说话松手，整句直接走 dsh 原生插话（`session/prompt mode=steer`），
     * 和排队消息里的「插话」同一条路；内核没收下（这一轮刚结束）时由 [app.hoshino.harness.core.SteerState.Deferred] 排到下一条。
     */
    fun interject(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val id = _currentId.value ?: return send(trimmed)
        viewModelScope.launch(errors) { client.steer(id, trimmed) }
        _messages.tryEmit("已作为插话交给当前任务")
    }

    fun steer(queuedId: String) {
        val id = _currentId.value ?: return
        val q = session.value.queued.firstOrNull { it.id == queuedId } ?: return
        store.removeQueued(id, queuedId)
        viewModelScope.launch(errors) { client.steer(id, q.text, q.attachments) }
    }

    /**
     * 撤回一句已发出、模型还没取走的插话（m2.10 T1）。与模型取走的竞态由内核裁决：取走在先就提示撤不回。
     * [onDone] 收到 true 表示已撤回（编辑会在这时把原话放回输入框）。
     */
    fun withdrawSteer(itemId: String, onDone: (Boolean) -> Unit = {}) {
        val id = _currentId.value ?: return onDone(false)
        viewModelScope.launch(errors) {
            val result = client.withdrawSteer(id, itemId)
            steerWithdrawalMessage(result)?.let { _messages.tryEmit(it) }
            onDone(result == app.hoshino.harness.core.SteerWithdrawal.Withdrawn)
        }
    }

    /** 编辑插话只在输入框空着（没有草稿、没有待发附件）且原话不带附件时提供：编辑 = 撤回 + 原话放回输入框。 */
    fun canEditSteer(draft: String, item: app.hoshino.harness.core.ChatItem.User): Boolean =
        steerEditable(draft, _composer.value.attachments.isNotEmpty(), item)

    // ---------- m3.4 消息操作：删除 / 撤回 / 编辑 / 重试 ----------
    // 全部落成「截掉一段历史」：内核 hoshino-stability 把这段消息从模型上下文排除，会话完整性守卫补齐截断处（不留孤儿 tool_call）；
    // 界面把这段条目去掉，重放时也跳过。正在运行的那一轮先停止、等内核空闲再截。

    private suspend fun stopAndSettle(id: String) {
        if (!(session.value.running || store.state(id).value.running)) return
        client.stop(id)
        repeat(40) { if (!store.state(id).value.running) return; delay(200) }
    }

    private suspend fun cut(id: String, span: app.hoshino.harness.core.MessageOps.Span): Boolean {
        val items = store.state(id).value.items
        val (from, to) = app.hoshino.harness.core.MessageOps.seqRange(items, span) ?: run { _messages.tryEmit("这条消息还没写入会话记录，稍后再试"); return false }
        client.truncateHistory(id, from, to, span.ids(items))
        return true
    }

    /** 删除这一轮（这条用户消息与它的回复）；若是正在运行的最后一轮，先停止。 */
    fun deleteRound(itemId: String) {
        val id = _currentId.value ?: return
        viewModelScope.launch(errors) {
            val items = store.state(id).value.items
            val span = app.hoshino.harness.core.MessageOps.roundOf(items, itemId) ?: return@launch _messages.tryEmit("找不到这条消息所在的一轮").let {}
            if (span.toIndex == items.size) stopAndSettle(id)
            if (cut(id, app.hoshino.harness.core.MessageOps.roundOf(store.state(id).value.items, itemId) ?: span)) _messages.tryEmit("已删除这一轮对话")
        }
    }

    /** 撤回刚发的用户消息：正在运行就停止该轮，并把这条消息及其后的内容从历史移除。 */
    fun withdrawMessage(itemId: String, onDone: (String?) -> Unit = {}) {
        val id = _currentId.value ?: return
        viewModelScope.launch(errors) {
            stopAndSettle(id)
            val span = app.hoshino.harness.core.MessageOps.tailFrom(store.state(id).value.items, itemId) ?: return@launch onDone(null)
            if (cut(id, span)) { _messages.tryEmit("已撤回"); onDone(span.user.text) } else onDone(null)
        }
    }

    /** 编辑已发的用户消息：丢弃它及其后的全部内容，用新文字从这里重新生成（原附件一并带上）。 */
    fun editAndResend(itemId: String, newText: String) = rerun(itemId, newText.trim())

    /** 重试：对这一轮的 AI 回复重新生成（同一条用户消息原样再发）。 */
    fun regenerate(itemId: String) = rerun(itemId, null)

    private fun rerun(itemId: String, replacement: String?) {
        val id = _currentId.value ?: return
        val turn = options()
        viewModelScope.launch(errors) {
            stopAndSettle(id)
            val span = app.hoshino.harness.core.MessageOps.tailFrom(store.state(id).value.items, itemId) ?: return@launch _messages.tryEmit("找不到这条消息所在的一轮").let {}
            val text = replacement ?: span.user.text
            if (text.isBlank() && span.user.attachments.isEmpty()) { _messages.tryEmit("这条消息没有可以重发的内容"); return@launch }
            if (!cut(id, span)) return@launch
            val attachments = span.user.attachments
            try { client.send(id, text, attachments, recheckTurn(id, turn)) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) {
                // Never strip files or repeat a possibly accepted provider request after a network error.
                recordFailedSend(id, text, attachments, null, failure, turn)
            }
        }
    }

    /** 错误卡「压缩上下文并继续」：先压缩，再把出错的这一轮重新生成。 */
    fun compactAndRetry(itemId: String) {
        val id = _currentId.value ?: return
        viewModelScope.launch(errors) { client.compact(id); regenerate(itemId) }
    }

    /** 错误卡「去掉图片继续」：把当前模型记为纯文本模型（历史图片改文字占位，设置里可改回），再重新生成这一轮。 */
    fun dropImagesAndRetry(itemId: String) {
        val model = _composer.value.model?.modelId ?: return regenerate(itemId)
        viewModelScope.launch(errors) {
            val current = client.stabilityControl(org.json.JSONObject().put("action", "settings"))
            val list = current.optJSONObject("profile")?.optJSONArray("textOnlyModels") ?: org.json.JSONArray()
            val pattern = "^" + Regex.escape(model) + "$"
            if ((0 until list.length()).none { list.optString(it) == pattern }) list.put(pattern)
            client.stabilityControl(org.json.JSONObject().put("action", "settings").put("settings", org.json.JSONObject().put("profile", org.json.JSONObject().put("textOnlyModels", list))))
            _messages.tryEmit("已把 $model 记为不看图的模型（想改回可以直接让 AI 调整稳定性设置），历史图片改为文字占位")
            regenerate(itemId)
        }
    }

    /** 本机脱敏诊断报告（不上传任何地方）。 */
    private val _receiptExplanation = MutableStateFlow<String?>(null)
    val receiptExplanation = _receiptExplanation.asStateFlow()

    fun closeReceiptExplanation() { _receiptExplanation.value = null }

    fun explainReceipt(noticeId: String) {
        val sid = _currentId.value ?: return
        if (!noticeId.startsWith("receipt:")) return
        viewModelScope.launch(errors) {
            val result = client.stabilityControl(org.json.JSONObject()
                .put("action", "explain_receipt").put("sessionId", sid).put("ticket", noticeId.substringAfter(':')))
            val text = result.optString("text").ifBlank { result.optString("error") }
            if (text.isNotBlank() && _currentId.value == sid) _receiptExplanation.value = text
        }
    }

    fun exportDiagnostics(onReady: (String) -> Unit) {
        viewModelScope.launch(errors) { onReady(client.stabilityDiagnostics()) }
    }

    fun removeQueued(queuedId: String) {
        val id = _currentId.value ?: return
        (client as? app.hoshino.harness.core.DshHarnessClient)?.cancelWaiting(queuedId)
        store.removeQueued(id, queuedId)
    }

    fun respondApproval(approvalId: String, d: ApprovalDecision) {
        val id = _currentId.value ?: return
        viewModelScope.launch(errors) { client.respondApproval(id, approvalId, d) }
    }

    fun answer(questionId: String, answer: String) {
        val id = _currentId.value ?: return
        viewModelScope.launch(errors) { client.answerQuestion(id, questionId, answer) }
    }

    fun resolveDiff(diffId: String, accept: Boolean) {
        val id = _currentId.value ?: return
        viewModelScope.launch(errors) { client.resolveDiff(id, diffId, accept) }
    }

    fun compact() {
        val id = _currentId.value
        if (id == null) {
            _messages.tryEmit("当前没有会话")
            return
        }
        viewModelScope.launch(errors) { client.compact(id) }
    }

    // ---------- 输入框选项 ----------

    fun setTier(t: PermissionTier) {
        if(t !in supportedPermissionTiers) { _messages.tryEmit("系统完全访问即将支持；Shizuku 授权已单独保存，可继续使用工作区内修改");return }
        if(t==PermissionTier.FullAccess && !app.hoshino.harness.core.SystemAccess.authorized(systemAccess.value)) { _messages.tryEmit(app.hoshino.harness.core.SystemAccess.ENABLE_FIRST);return }
        _composer.update { it.copy(tier = t) }
        val id = _currentId.value ?: return
        viewModelScope.launch(errors) { client.setSessionTier(id, t) }
    }

    fun setPreset(presetId: String) {
        _composer.update { it.copy(presetId = presetId) }
        val id = _currentId.value ?: return
        viewModelScope.launch(errors) { client.setSessionPreset(id, presetId) }
    }

    fun setPlanMode(on: Boolean) = _composer.update { it.copy(planMode = on) }

    fun setModel(ref: ModelRef) {
        val info = findModel(providers.value, ref)
        _composer.update { it.copy(model = ref, effort = info?.defaultEffort ?: it.effort) }
    }

    fun setEffort(e: ReasoningEffort) = _composer.update { it.copy(effort = e) }

    fun addAttachment(kind: AttachmentKind, name: String? = null) {
        if(kind!=AttachmentKind.WorkspaceFile || name.isNullOrBlank()){toast("请通过附件菜单选择真实文件");return}
        _composer.update {it.copy(attachments=it.attachments+Attachment("workspace:${System.nanoTime()}",name,kind,"工作区"))}
    }
    fun attach(value:Attachment)=_composer.update { composer ->
        if (value.id.startsWith(app.hoshino.harness.core.LocalDocumentRefs.PREFIX) && composer.attachments.any { it.id==value.id }) composer
        else composer.copy(attachments=composer.attachments+value)
    }

    fun removeAttachment(id: String) = _composer.update { c -> c.copy(attachments = c.attachments.filterNot { it.id == id }) }

    fun searchFiles(query: String) = viewModelScope.launch(errors) {
        _fileSuggestions.value = client.searchWorkspaceFiles(_composer.value.workspaceId, query)
    }

    fun toast(msg: String) {
        _messages.tryEmit(msg)
    }
}

/** 撤回结果给用户的一句话；撤回成功不打扰（气泡消失本身就是反馈）。 */
fun steerWithdrawalMessage(result: app.hoshino.harness.core.SteerWithdrawal): String? = when (result) {
    app.hoshino.harness.core.SteerWithdrawal.Withdrawn -> null
    app.hoshino.harness.core.SteerWithdrawal.AlreadyTaken -> "这句已经交给模型了，撤回不了"
    app.hoshino.harness.core.SteerWithdrawal.NotWithdrawable -> "这句插话现在不能撤回"
    is app.hoshino.harness.core.SteerWithdrawal.Failed -> "撤回没有成功：" + result.reason
}

/** 「编辑」是否可用：输入框没有草稿和待发附件，且这句插话只有文字。 */
fun steerEditable(draft: String, composerHasAttachments: Boolean, item: app.hoshino.harness.core.ChatItem.User): Boolean =
    item.steer && draft.isBlank() && !composerHasAttachments && item.attachments.isEmpty() && item.text.isNotBlank()
