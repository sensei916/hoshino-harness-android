// Portions derived from Mika (https://github.com/wangzan101/mika), Copyright 2026 wangzan101, Apache-2.0. Modified by Hoshino Harness contributors.
// (m2.10 T1 steer withdraw/edit: 0.1.27 · 9bd29de ChatViewModel.withdrawSteer/editSteer, MessageMenu; re-implemented over dsh session/updateQueue.)
package app.hoshino.harness.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.hoshino.harness.core.ApprovalMode
import app.hoshino.harness.core.ApprovalModeRules
import app.hoshino.harness.core.ApprovalScope
import app.hoshino.harness.core.ApprovalState
import app.hoshino.harness.core.ExportedSession
import app.hoshino.harness.core.Attachment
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

@OptIn(ExperimentalCoroutinesApi::class)
sealed class ChatSessionModel : ViewModel() {
    protected val client = Hoshino.client
    protected val store = Hoshino.store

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

    protected val _currentId = MutableStateFlow<String?>(client.preferredSessionId)
    val currentId: StateFlow<String?> = _currentId.asStateFlow()

    val current: StateFlow<SessionInfo?> = combine(_currentId, client.sessions) { id, list -> list.firstOrNull { it.id == id } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val session: StateFlow<SessionState> = _currentId
        .flatMapLatest { id -> if (id == null) flowOf(SessionState()) else store.state(id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, client.preferredSessionId?.let{store.state(it).value}?:SessionState())

    protected val _composer = MutableStateFlow(ComposerState())
    val composer: StateFlow<ComposerState> = _composer.asStateFlow()

    private val _fileSuggestions = MutableStateFlow<List<String>>(emptyList())
    val fileSuggestions: StateFlow<List<String>> = _fileSuggestions.asStateFlow()

    protected val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** 一次性提示（Toast） */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    protected val errors=CoroutineExceptionHandler { _, failure ->
        _messages.tryEmit(client.describeFailure(failure))
    }
    private var startupRestored=false

    // ---------- 审批档 ----------
    private val _approval = MutableStateFlow(ApprovalState())
    /** 当前会话（或尚未创建的新会话）实际生效的审批档。 */
    val approval: StateFlow<ApprovalState> = _approval.asStateFlow()
    /** 新会话还没创建时选的「仅本会话」档，创建后立即应用。 */
    private var pendingSessionMode: ApprovalMode? = null
    protected val _exports = MutableSharedFlow<ExportedSession>(extraBufferCapacity = 4)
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

    protected fun findModel(list: List<Provider>, ref: ModelRef): ModelInfo? =
        list.firstOrNull { it.id == ref.providerId }?.models?.firstOrNull { it.id == ref.modelId }

    fun modelInfo(ref: ModelRef?): ModelInfo? = ref?.let { findModel(providers.value, it) }
    suspend fun searchSessions(query:String):app.hoshino.harness.core.SessionSearchResults = try {client.searchSessions(query)} catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled} catch(failure:Exception){throw IllegalStateException(client.describeFailure(failure))}

    protected fun options(): TurnOptions {
        val c = _composer.value
        val owner = _currentId.value
        val tier = if (owner == null) c.tier else client.sessions.value.firstOrNull { it.id == owner }?.tier ?: c.tier
        return TurnOptions(c.presetId, supportedTier(tier), c.model, c.effort, c.planMode)
    }
    protected fun recheckTurn(id: String?, picked: TurnOptions): TurnOptions {
        val tierNow = if (id == null) _composer.value.tier else client.sessions.value.firstOrNull { it.id == id }?.tier
        return restrictForFollowup(picked, tierNow, supportedPermissionTiers)
            ?: error("原对话已关闭或权限已收回，这条没有发送。")
    }

    private fun supportedTier(tier: PermissionTier)=tier.takeIf { it in supportedPermissionTiers } ?: PermissionTier.WorkspaceWrite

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

    // ---------- 发送 ----------

    @Volatile var lastSendClickEpoch:Long=0;private set
    private data class FailedSend(val sessionId: String?, val text: String, val attachments: List<Attachment>,
        val mention: app.hoshino.harness.core.StudioChoice?, val error: String, val options: TurnOptions)
    @Volatile private var failedSend: FailedSend? = null
    protected fun recordFailedSend(sessionId: String?, text: String, attachments: List<Attachment>,
        mention: app.hoshino.harness.core.StudioChoice?, failure: Exception, options: TurnOptions) {
        val message = client.describeFailure(failure)
        failedSend = FailedSend(sessionId, text, attachments, mention, message, options)
        _messages.tryEmit(if (_currentId.value == sessionId) message else "另一段对话的消息没有发出去，请回原对话重试。")
    }
    /** Only the matching, genuinely failed send may be retried by a user gesture. */
    fun isFullError(message: String) = ChatErrors.isFullError(message)
    fun setEffort(e: ReasoningEffort) = _composer.update { it.copy(effort = e) }

    protected fun clearFailedSendFor(ids: List<String>) {
        if (failedSend?.sessionId in ids) failedSend = null
    }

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

    protected fun submitNew(text: String, mention: app.hoshino.harness.core.StudioChoice?, onComplete: (Boolean) -> Unit) =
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

    fun searchFiles(query: String) = viewModelScope.launch(errors) {
        _fileSuggestions.value = client.searchWorkspaceFiles(_composer.value.workspaceId, query)
    }

    fun toast(msg: String) {
        _messages.tryEmit(msg)
    }
}
