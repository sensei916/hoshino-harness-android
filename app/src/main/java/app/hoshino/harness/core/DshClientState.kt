package app.hoshino.harness.core

import android.content.Context
import dev.hoshino.bridge.NativeKernel
import dev.hoshino.bridge.ProviderStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject

/** 每个客户端私有的会话状态。各适配器共享一次初始化和一条事件流。 */
internal class DshClientState(
    val context: Context,
    launcher: dev.hoshino.bridge.KernelLauncher,
    identityStore: MeshIdentityStore? = null,
) {

    val supportedPermissionTiers=PermissionTier.entries.toSet()

    val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)

    val vault=ProviderStore(context)
    val meshIdentity = identityStore ?: EncryptedMeshIdentity(vault)

    val metadata=context.getSharedPreferences("m1-session-metadata",Context.MODE_PRIVATE)

    val reasoningPrefs=ReasoningPrefs(context)

    val nativeCache=NativeSessionCache(context)

    private val cachedData=nativeCache.load()

    private val diskHistory=if(cachedData==null)OriginalSessionHistory.read(context)else emptyList()

    private val initialRows=cachedData?.let{nativeCache.rows(it)}?:diskHistory.map{OriginalSessionHistory.row(it,metadata)}

    val cachedRecords=java.util.concurrent.ConcurrentHashMap<String,List<JSONObject>>()

    val outbox=PendingKernelMessages(context)

    val pendingRequestIds=java.util.concurrent.ConcurrentHashMap<String,String>()

    val draining=java.util.concurrent.atomic.AtomicBoolean(false)

    val shizukuConnection=dev.hoshino.bridge.ShizukuConnection(context.applicationContext)

    val systemShell=dev.hoshino.bridge.ShizukuShell(context.applicationContext)

    val shizuku=shizukuConnection.state.map { ShizukuStatus.valueOf(it.name) }.stateIn(scope,SharingStarted.Eagerly,ShizukuStatus.valueOf(shizukuConnection.state.value.name))

    val systemAccess: StateFlow<SystemAccessRoute> =
        shizukuConnection.state.map { currentSystemAccess() }.stateIn(scope, SharingStarted.Eagerly, currentSystemAccess())

    /** Resolved on each use so a debug test fixture installed later (ChatGptAuth.installForTest) is the one in effect. */
    val chatGptAuth:dev.hoshino.bridge.ChatGptAuth get()=dev.hoshino.bridge.ChatGptAuth.get(context)

    val runtime=NativeKernel(context, launcher, callbackHandler=::callback)

    val eventBus=MutableSharedFlow<HarnessEvent>(extraBufferCapacity=1024)

    val events=eventBus.asSharedFlow()

    val connection=runtime.state.map { when(it.phase) { "已连接" -> ConnectionState.Connected; "启动中", "重新连接" -> ConnectionState.Connecting; else -> ConnectionState.Disconnected } }.stateIn(scope,SharingStarted.Eagerly,ConnectionState.Disconnected)

    val kernel=runtime.state.map { KernelInfo("0.4.0-rc.1","24.24.0",it.phase=="已连接","proot + Alpine",it.phase=="已连接",it.phase) }.stateIn(scope,SharingStarted.Eagerly,KernelInfo("0.4.0-rc.1","24.24.0",false,"proot + Alpine",false))

    // 删除：墓碑立即隐藏，持久化文件在内核停止时删除（dsh 无删除 RPC，见 SessionPurge）。置顶：本地记录为准，同步到 dsh 工作区置顶。
    val purge=SessionPurge(java.io.File(context.filesDir,"hoshino-deleted-sessions.txt"),java.io.File(context.filesDir,"dsh-home/sessions"))

    val deletedIds=MutableStateFlow(purge.pending())

    val pinRows=MutableStateFlow(readPins())

    val sessionRows=MutableStateFlow<List<SessionInfo>>(initialRows.filterNot{it.id in deletedIds.value})

    private val groupFile=java.io.File(context.filesDir,"squad-studio-v1.json")

    val groupDirectory=SquadSessionDirectory(metadata,groupFile.exists() || java.io.File(groupFile.path+".bak").exists())

    /** Raw rows remain available to the kernel; direct UI, history, pins and archive all share this filtered flow. */
    val sessions=combine(sessionRows,pinRows,deletedIds,groupDirectory.owned){rows,pins,deleted,owned->
        directSessionHistory(rows,owned,deleted,pins)
    }.stateIn(scope,SharingStarted.Eagerly,directSessionHistory(sessionRows.value,groupDirectory.owned.value,deletedIds.value,pinRows.value))

    val workspaceRows=MutableStateFlow(listOf(Workspace("ws-default","workspace","/root/workspace")))

    val workspaces=workspaceRows.asStateFlow()

    val providerRows=MutableStateFlow<List<Provider>>(readProviders())

    val providers=providerRows.asStateFlow()

    val routingRow=MutableStateFlow(ModelRouting())

    val routing=routingRow.asStateFlow()

    val catalog = providerPresets

    init {
        // Upgrade from the retired Codex-CLI login: move the provider to the Responses route at api.openai.com/v1.
        // ChatGptAuth already cleared the old tokens once and asks the user to sign in again.
        vault.list().firstOrNull{it.id=="openai-codex"}?.takeIf{it.baseURL!=chatGptAuth.endpoints.apiBase}?.let{old->runCatching{saveChatGptProvider(old.metadata.optBoolean("enabled",false))};providerRows.value=readProviders()}
    }

    val approvals=java.util.concurrent.ConcurrentHashMap<String,CompletableDeferred<ApprovalDecision>>()

    val approvalOwners=java.util.concurrent.ConcurrentHashMap<String,String>()

    val liveApprovalTurns=java.util.concurrent.ConcurrentHashMap<String,Long>()

    val singleUseApprovals=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    val explicitNativeApprovals=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 每个会话最近一次读到的审批档（用于把无审批下的工具调用标成自动放行）。 */
    val approvalStates=MutableStateFlow<Map<String,ApprovalState>>(emptyMap())

    val steerTrackers=java.util.concurrent.ConcurrentHashMap<String,SteerTracker>()

    val questions=java.util.concurrent.ConcurrentHashMap<String,CompletableDeferred<String>>()

    val seen=mutableMapOf<String,MutableSet<Int>>()

    // 流式累积用 StringBuilder：旧实现 text+=delta 每个 token 复制整段，O(n²)。steps 为托管联网搜索步骤计数（M2.7 chatgpt-search）。
    data class Live(val id: String,val started: Long=android.os.SystemClock.elapsedRealtime(),val text: StringBuilder=StringBuilder(),val thinking: StringBuilder=StringBuilder(),var steps: Int=0)

    val live=mutableMapOf<String,Live>()

    val calls=mutableMapOf<String,String>()

    val capacities=java.util.concurrent.ConcurrentHashMap<String,Int>()

    data class TurnTokens(val start:Long,var input:Int=0,var output:Int=0,var cache:Int=0,var reasoning:Int=0,var reported:Boolean=false)

    val tokenTurns=mutableMapOf<String,TurnTokens>()

    @Volatile var activeSession=""

    val phoneControl get() = app.hoshino.harness.phone.PhoneController.of(context)

    val terminalRows=MutableStateFlow<List<TerminalSession>>(emptyList())

    val terminals=terminalRows.asStateFlow()

    val terminalOwners=java.util.concurrent.ConcurrentHashMap<String,String>()

    val terminalSequences=java.util.concurrent.ConcurrentHashMap<String,Int>()

    val terminalWritable=java.util.concurrent.ConcurrentHashMap<String,Boolean>()

    val pluginRows=MutableStateFlow<List<Plugin>>(emptyList())

    val plugins=pluginRows.asStateFlow()

    val skillRows=MutableStateFlow<List<Skill>>(emptyList())

    val skills=skillRows.asStateFlow()

    // m2.31 MCP：配置在 App（McpStore，密钥 Keystore 加密），内核经桥 mcp-config 拉取；状态由页面轮询 m2Control("mcp")。
    val mcpStore by lazy { app.hoshino.harness.mcp.McpStore.of(context) }

    val mcpRows=MutableStateFlow<List<McpServer>>(emptyList())

    val mcpServers:StateFlow<List<McpServer>> = mcpRows.asStateFlow()

    val inspectorRows=MutableStateFlow<List<InspectorNode>>(emptyList())

    val inspector=inspectorRows.asStateFlow()

    val uiCustomization=MutableStateFlow(UiCustomization())

    val uiCustomizationError=MutableStateFlow<String?>(null)

    val configurationRollbackSupported=true

    // M2.7：交付文件归属轮次。currentTurn = 正在运行的 dsh 轮次（turn/start 事件 id），callTurn = 工具调用所在轮次。
    val liveCardCalls=dev.hoshino.bridge.LiveCallGate()

    val currentTurn=java.util.concurrent.ConcurrentHashMap<String,String>()

    // Accessed by durable() and its event-coroutine housekeeping only, not normal direct chat.
    val squadBoundaries=mutableMapOf<String,SquadTurnBoundary>()

    val callTurn=java.util.concurrent.ConcurrentHashMap<String,String>()

    val m2=M2Runtime(context,turnOf={sid,callId->callId?.let{callTurn["$sid:$it"]}?:currentTurn[sid]},onDelivered={file->publish(HarnessEvent.FileDelivered(file.sessionId,file))}){systemShell.installApk(it)}

    val presets=MutableStateFlow(listOf("chat" to "聊天","standard" to "Agent","plan" to "Plan","ask" to "Ask","research" to "Research","review" to "Review","goal" to "Goal","auto" to "Auto","orchestrator" to "Orchestrator").map{(id,name)->AgentPreset(id,name,"",true,"",emptyList(),null,PermissionTier.WorkspaceWrite)})

    val workspaceDav=WorkspaceDavController(context.applicationContext,scope){action,args->
        check(runtime.state.value.phase=="已连接"){"先连接手机内核，再开启本地挂载"}
        withTimeout(if(action=="workspace-dav-stop") 1800L else 30_000L){control(action,args)}
    }

    val files=dev.hoshino.bridge.WorkspaceFiles(java.io.File(context.filesDir,"workspace"),java.io.File(context.filesDir,"hoshino-trash"))

    val restartAfter=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    val preferredSessionId:String? get()=metadata.getString("last-active-session",null)?.takeIf { id ->
        groupDirectory.owned.value?.let { id !in it } == true && id !in deletedIds.value
    }

    init {
        if (groupDirectory.owned.value==null) scope.launch {
            val old=runCatching { val groupStore=app.hoshino.harness.squad.SquadStore(groupFile)
                val retained=groupStore.read().associate { r -> r.id to r.members.mapNotNullTo(hashSetOf()) { it.session } }
                groupStore.retired()+retained
            }.getOrDefault(emptyMap())
            groupDirectory.hydrate(old)
        }
        val saved=cachedData?.optJSONObject("events")
        if(saved!=null)saved.keys().forEach{id->val a=saved.optJSONArray(id)?:JSONArray();cachedRecords[id]=(0 until a.length()).map{a.getJSONObject(it)}}
        else diskHistory.firstOrNull{it.id==preferredSessionId}?.let{cachedRecords[it.id]=it.events}
        scope.launch { runtime.frames.collect { (stream,frame) ->
            try {
                drainHousekeeping()
                if(stream.startsWith("session:")){val sid=stream.removePrefix("session:");if(sid !in released)accept(sid,frame)}
                else if(stream.startsWith("terminal:"))acceptTerminal(stream.removePrefix("terminal:"),frame)
            }
            catch(failure: Exception) { runtime.diagnostic("mapping: ${failure.javaClass.simpleName}") }
        } }
        scope.launch { runtime.state.map { it.phase }.distinctUntilChanged().collect { if(it!="已连接") {
            phoneControl.clearGuide();workspaceDav.stop();liveApprovalTurns.clear();liveCardCalls.reset();approvals.values.forEach { pending -> pending.complete(ApprovalDecision.Deny) }
        }; if(it=="已连接")runCatching { flushOutbox();refreshSessions();runtime.markStage("synced");scope.launch{runCatching{refreshControl();resumeInterrupted()}} }.onFailure { runtime.diagnostic("sessions: ${it.javaClass.simpleName}") } } }
    }

    /**
     * 停止：立即取消本轮（dsh `session/cancel`），还没被认领的插话随之作废（官方 `session/updateQueue remove`），
     * 然后由插件补一段「停止后的交代」写进 inbox（下一轮「继续」能读到），界面从持久化事件画出来。
     */
    // ---------------- m3.4 稳定性：消息截断（删除/撤回/编辑/重试）与本机诊断
    val attemptText=java.util.concurrent.ConcurrentHashMap<String,String>()

    val hiddenCache=java.util.concurrent.ConcurrentHashMap<String,HiddenRanges>()

    val executorCredentials = Mutex()

    // m2.29 插件市场：索引与插件包都由 App 下载（MarketService：多源测速、断点续传、SRI 校验、禁局域网），
    // 内核只解析索引与解压安装；内核缺索引时经回调 market-index 让 App 下载，AI 工具安装经回调 market-fetch。
    val marketService by lazy { app.hoshino.harness.market.MarketService(context) }
    // ---------------------------------------------------------------- M2.7 会话内存保留与按需读取

    /** dsh 会话日志可完整重放：SessionStore 只在内存保留最近几个会话。 */
    val sessionRestoreSupported=true

    /** 已被 SessionStore 淘汰的会话：其事件帧直接丢弃，直到再次被需要。 */
    val released=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 需要在事件处理协程里执行的清理（seen/live/calls 只在该协程里读写）。 */
    val housekeeping=java.util.concurrent.ConcurrentLinkedQueue<()->Unit>()

    // ---------- 用账号登录 › OpenRouter ----------
    val openRouterAccount:dev.hoshino.bridge.OpenRouterAccount get()=dev.hoshino.bridge.OpenRouterAccount.get(context)
}
