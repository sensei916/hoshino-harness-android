package app.hoshino.harness.core

import app.hoshino.harness.squad.SquadDispatchStep
import app.hoshino.harness.squad.SquadDispatchException
import app.hoshino.harness.workbench.LocalWorkbench
import app.hoshino.harness.workbench.LocalTrigger
import app.hoshino.harness.workbench.triggerSessionId

import android.content.Context
import dev.hoshino.bridge.NativeKernel
import dev.hoshino.bridge.ProviderStore
import dev.hoshino.bridge.Provider as StoredProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Only adapts the real dsh Session Controller/Gateway to the ZIP's unmodified event reducer. */
class DshHarnessClient internal constructor(
    private val context: Context,
    launcher: dev.hoshino.bridge.KernelLauncher,
) : UnavailableHarnessClient() {
    constructor(context: Context) : this(context, dev.hoshino.bridge.ProotKernelLauncher())
    override val supportedPermissionTiers=PermissionTier.entries.toSet()
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val vault=ProviderStore(context)
    private val metadata=context.getSharedPreferences("m1-session-metadata",Context.MODE_PRIVATE)
    private val reasoningPrefs=ReasoningPrefs(context)
    private val nativeCache=NativeSessionCache(context)
    private val cachedData=nativeCache.load()
    private val diskHistory=if(cachedData==null)OriginalSessionHistory.read(context)else emptyList()
    private val initialRows=cachedData?.let{nativeCache.rows(it)}?:diskHistory.map{OriginalSessionHistory.row(it,metadata)}
    private val cachedRecords=java.util.concurrent.ConcurrentHashMap<String,List<JSONObject>>()
    private val outbox=PendingKernelMessages(context)
    private val pendingRequestIds=java.util.concurrent.ConcurrentHashMap<String,String>()
    private val draining=java.util.concurrent.atomic.AtomicBoolean(false)
    override fun describeFailure(failure: Throwable)=vault.redact(failure.message.orEmpty()).take(1500).ifBlank { "操作未完成，内核没有返回错误详情" }
    private val shizukuConnection=dev.hoshino.bridge.ShizukuConnection(context.applicationContext)
    private val systemShell=dev.hoshino.bridge.ShizukuShell(context.applicationContext)
    override val shizuku=shizukuConnection.state.map { ShizukuStatus.valueOf(it.name) }.stateIn(scope,SharingStarted.Eagerly,ShizukuStatus.valueOf(shizukuConnection.state.value.name))
    override suspend fun refreshShizuku(){shizukuConnection.refresh()}
    override suspend fun requestShizukuPermission()=withContext(Dispatchers.Main){shizukuConnection.requestPermission()}
    private fun currentSystemAccess(): SystemAccessRoute =
        SystemAccess.route(shizukuConnection.state.value == dev.hoshino.bridge.ShizukuConnectionState.Ready)
    override val systemAccess: StateFlow<SystemAccessRoute> =
        shizukuConnection.state.map { currentSystemAccess() }.stateIn(scope, SharingStarted.Eagerly, currentSystemAccess())
    override suspend fun refreshSystemAccess():SystemAccessRoute{shizukuConnection.refresh();return currentSystemAccess()}
    /** Resolved on each use so a debug test fixture installed later (ChatGptAuth.installForTest) is the one in effect. */
    val chatGptAuth:dev.hoshino.bridge.ChatGptAuth get()=dev.hoshino.bridge.ChatGptAuth.get(context)
    val runtime=NativeKernel(context, launcher, callbackHandler=::callback)
    private val eventBus=MutableSharedFlow<HarnessEvent>(extraBufferCapacity=1024)
    override val events=eventBus.asSharedFlow()
    override val connection=runtime.state.map { when(it.phase) { "已连接" -> ConnectionState.Connected; "启动中", "重新连接" -> ConnectionState.Connecting; else -> ConnectionState.Disconnected } }.stateIn(scope,SharingStarted.Eagerly,ConnectionState.Disconnected)
    override val kernel=runtime.state.map { KernelInfo("0.2.2-alpha.2","24.18.1",it.phase=="已连接","proot + Alpine",it.phase=="已连接",it.phase) }.stateIn(scope,SharingStarted.Eagerly,KernelInfo("0.2.2-alpha.2","24.18.1",false,"proot + Alpine",false))
    // 删除：墓碑立即隐藏，持久化文件在内核停止时删除（dsh 无删除 RPC，见 SessionPurge）。置顶：本地记录为准，同步到 dsh 工作区置顶。
    private val purge=SessionPurge(java.io.File(context.filesDir,"hoshino-deleted-sessions.txt"),java.io.File(context.filesDir,"dsh-home/sessions"))
    private val deletedIds=MutableStateFlow(purge.pending())
    private val pinRows=MutableStateFlow(readPins())
    private val sessionRows=MutableStateFlow<List<SessionInfo>>(initialRows.filterNot{it.id in deletedIds.value})
    private val groupFile=java.io.File(context.filesDir,"squad-studio-v1.json")
    private val groupDirectory=SquadSessionDirectory(metadata,groupFile.exists() || java.io.File(groupFile.path+".bak").exists())
    /** Raw rows remain available to the kernel; direct UI, history, pins and archive all share this filtered flow. */
    override val sessions=combine(sessionRows,pinRows,deletedIds,groupDirectory.owned){rows,pins,deleted,owned->
        directSessionHistory(rows,owned,deleted,pins)
    }.stateIn(scope,SharingStarted.Eagerly,directSessionHistory(sessionRows.value,groupDirectory.owned.value,deletedIds.value,pinRows.value))
    private val workspaceRows=MutableStateFlow(listOf(Workspace("ws-default","workspace","/root/workspace")))
    override val workspaces=workspaceRows.asStateFlow()
    private val providerRows=MutableStateFlow<List<Provider>>(readProviders())
    override val providers=providerRows.asStateFlow()
    private val routingRow=MutableStateFlow(ModelRouting())
    override val routing=routingRow.asStateFlow()
    override val catalog = providerPresets
    init {
        // Upgrade from the retired Codex-CLI login: move the provider to the Responses route at api.openai.com/v1.
        // ChatGptAuth already cleared the old tokens once and asks the user to sign in again.
        vault.list().firstOrNull{it.id=="openai-codex"}?.takeIf{it.baseURL!=chatGptAuth.endpoints.apiBase}?.let{old->runCatching{saveChatGptProvider(old.metadata.optBoolean("enabled",false))};providerRows.value=readProviders()}
    }
    private val approvals=java.util.concurrent.ConcurrentHashMap<String,CompletableDeferred<ApprovalDecision>>()
    private val approvalOwners=java.util.concurrent.ConcurrentHashMap<String,String>()
    private val liveApprovalTurns=java.util.concurrent.ConcurrentHashMap<String,Long>()
    private val singleUseApprovals=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val explicitNativeApprovals=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** 每个会话最近一次读到的审批档（用于把无审批下的工具调用标成自动放行）。 */
    val approvalStates=MutableStateFlow<Map<String,ApprovalState>>(emptyMap())
    private val steerTrackers=java.util.concurrent.ConcurrentHashMap<String,SteerTracker>()
    /** 每个会话的插话跟踪；带上此前已撤回的 id（持久化），重放事件后撤回的那句仍是「已撤回」而不是「已停止」。 */
    private fun trackerOf(sid:String)=steerTrackers.getOrPut(sid){SteerTracker(metadata.getStringSet("withdrawn:$sid",null).orEmpty())}
    private fun rememberWithdrawn(sid:String,messageId:String,keep:Boolean){
        synchronized(metadata){val now=metadata.getStringSet("withdrawn:$sid",null).orEmpty().toMutableSet();if(keep)now+=messageId else now-=messageId;metadata.edit().putStringSet("withdrawn:$sid",now.toSet()).apply()}
    }
    private val questions=java.util.concurrent.ConcurrentHashMap<String,CompletableDeferred<String>>()
    private val seen=mutableMapOf<String,MutableSet<Int>>()
    // 流式累积用 StringBuilder：旧实现 text+=delta 每个 token 复制整段，O(n²)。steps 为托管联网搜索步骤计数（M2.7 chatgpt-search）。
    private data class Live(val id: String,val started: Long=android.os.SystemClock.elapsedRealtime(),val text: StringBuilder=StringBuilder(),val thinking: StringBuilder=StringBuilder(),var steps: Int=0)
    private val live=mutableMapOf<String,Live>()
    private val calls=mutableMapOf<String,String>()
    private val capacities=java.util.concurrent.ConcurrentHashMap<String,Int>()
    private data class TurnTokens(val start:Long,var input:Int=0,var output:Int=0,var cache:Int=0,var reasoning:Int=0,var reported:Boolean=false)
    private val tokenTurns=mutableMapOf<String,TurnTokens>()
    @Volatile private var activeSession=""
    private val phoneControl get() = app.hoshino.harness.phone.PhoneController.of(context)
    private val terminalRows=MutableStateFlow<List<TerminalSession>>(emptyList())
    override val terminals=terminalRows.asStateFlow()
    private val terminalOwners=java.util.concurrent.ConcurrentHashMap<String,String>()
    private val terminalSequences=java.util.concurrent.ConcurrentHashMap<String,Int>()
    private val terminalWritable=java.util.concurrent.ConcurrentHashMap<String,Boolean>()
    private val pluginRows=MutableStateFlow<List<Plugin>>(emptyList())
    override val plugins=pluginRows.asStateFlow()
    private val skillRows=MutableStateFlow<List<Skill>>(emptyList())
    override val skills=skillRows.asStateFlow()
    // m2.31 MCP：配置在 App（McpStore，密钥 Keystore 加密），内核经桥 mcp-config 拉取；状态由页面轮询 m2Control("mcp")。
    private val mcpStore by lazy { app.hoshino.harness.mcp.McpStore.of(context) }
    private val mcpRows=MutableStateFlow<List<McpServer>>(emptyList())
    override val mcpServers:StateFlow<List<McpServer>> = mcpRows.asStateFlow()
    override fun mcpConfig(name:String)=mcpStore.get(name)
    private fun mcpRowsFrom(status:JSONObject?):List<McpServer>{
        val live=status?.optJSONArray("servers")?.let{a->(0 until a.length()).associate{a.getJSONObject(it).let{o->o.optString("name") to o}}}.orEmpty()
        return mcpStore.list().map{c->
            val o=live[c.name]
            val st=when{!c.enabled->McpStatus.Disabled;o==null->if(status==null)McpStatus.Offline else McpStatus.Connecting;else->when(o.optString("status")){"connected"->McpStatus.Connected;"connecting"->McpStatus.Connecting;"needs-auth"->McpStatus.NeedsAuth;"error"->McpStatus.Error;"disabled"->McpStatus.Disabled;else->McpStatus.Idle}}
            val tools=o?.optJSONArray("tools")?.let{a->(0 until a.length()).map{a.getJSONObject(it).let{t->McpTool(t.optString("name"),t.optString("description"),t.optBoolean("enabled",true))}}}.orEmpty()
            val logs=o?.optJSONArray("logs")?.let{a->(0 until a.length()).map{a.optString(it)}}.orEmpty()
            McpServer(c.name,c.name,if(c.stdio)McpTransport.Stdio else McpTransport.Http,c.target,"",!c.stdio&&mcpStore.hasOauthTokens(c.name),st,tools,
                kind=o?.optString("kind").orEmpty(),error=o?.optString("error").orEmpty(),enabled=c.enabled,trusted=c.trusted,logs=logs,serverInfo=o?.optString("server").orEmpty(),resources=o?.optInt("resources")?:0,prompts=o?.optInt("prompts")?:0)
        }
    }
    override suspend fun refreshMcp(){
        val status=if(connection.value==ConnectionState.Connected)runCatching{m2Control("mcp",JSONObject().put("op","status"))}.getOrNull() else null
        mcpRows.value=mcpRowsFrom(status)
    }
    private suspend fun mcpReload(){if(connection.value==ConnectionState.Connected)runCatching{m2Control("mcp",JSONObject().put("op","reload"))};refreshMcp()}
    override suspend fun saveMcpServers(configs:List<app.hoshino.harness.mcp.McpServerConfig>){withContext(Dispatchers.IO){mcpStore.put(configs,keepUserFlags=false)};mcpReload()}
    override suspend fun upsertMcpServer(server:McpServer){val c=mcpStore.get(server.id)?:error("MCP 服务器不存在");saveMcpServers(listOf(c))}
    override suspend fun removeMcpServer(serverId:String){withContext(Dispatchers.IO){mcpStore.remove(serverId)};mcpReload()}
    override suspend fun setMcpToolEnabled(serverId:String,toolName:String,enabled:Boolean){withContext(Dispatchers.IO){mcpStore.update(serverId){c->c.copy(disabledTools=if(enabled)c.disabledTools-toolName else c.disabledTools+toolName)}};mcpReload()}
    override suspend fun setMcpTrusted(name:String,trusted:Boolean){withContext(Dispatchers.IO){mcpStore.update(name){it.copy(trusted=trusted)}};mcpReload()}
    override suspend fun setMcpEnabled(name:String,enabled:Boolean){withContext(Dispatchers.IO){mcpStore.update(name){it.copy(enabled=enabled)}};mcpReload()}
    override suspend fun mcpAction(name:String,op:String){check(connection.value==ConnectionState.Connected){"内核未连接"};m2Control("mcp",JSONObject().put("op",op).put("name",name));refreshMcp()}
    /** 内核 → App：mcp-config（list/put/remove）、mcp-secret（OAuth 令牌等，加密存）、mcp-open-url（浏览器授权）。 */
    private suspend fun mcpCallback(method:String,body:JSONObject):JSONObject=withContext(Dispatchers.IO){
        when(method){
            "mcp-config" -> when(body.optString("op")){
                "list" -> app.hoshino.harness.mcp.McpConfig.toKernel(mcpStore.list().map{it})
                "directory" -> context.assets.open("mcp-directory.json").bufferedReader().use { JSONObject().put("entries", JSONArray(it.readText())) }
                "put" -> {val rows=body.optJSONArray("servers")?:JSONArray();val items=(0 until rows.length()).map{i->val o=rows.getJSONObject(i);app.hoshino.harness.mcp.McpConfig.fromEntry(o.optString("name"),kernelEntry(o))}
                    // AI（内核 mcp_add）加的配置不能改信任：新服务器一律不信任，已有的保留用户的信任与停用工具。
                    mcpStore.put(items.map{it.copy(trusted=false)},keepUserFlags=true);scope.launch{refreshMcp()};JSONObject().put("ok",true)}
                "remove" -> {mcpStore.remove(body.getString("name"));scope.launch{refreshMcp()};JSONObject().put("ok",true)}
                else -> error("unknown mcp-config op")
            }
            "mcp-secret" -> {val server=body.getString("server");val key=body.getString("key")
                when(body.optString("op")){"get"->JSONObject().put("value",mcpStore.secret(server,key)?:JSONObject.NULL);"put"->{mcpStore.putSecret(server,key,body.getString("value"));JSONObject()};else->{mcpStore.putSecret(server,key,null);JSONObject()}}}
            else -> {val url=body.getString("url");require(url.startsWith("https://")||url.startsWith("http://127.0.0.1")||url.startsWith("http://localhost")){"只打开 https 授权链接"}
                withContext(Dispatchers.Main){context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))};JSONObject().put("opened",true)}
        }
    }
    /** 内核 ServerConfig（transport/mode 字段）→ 通用 mcpServers 条目。 */
    private fun kernelEntry(o:JSONObject):JSONObject{val e=JSONObject(o.toString());if(o.optString("transport")=="http"){e.remove("transport");o.optString("mode").takeIf{it=="sse"||it=="streamable"}?.let{e.put("type",if(it=="sse")"sse" else "http")}};if(o.optString("transport")=="stdio")e.remove("transport");if(o.has("enabled")&&!o.optBoolean("enabled"))e.put("disabled",true);return e}
    private val inspectorRows=MutableStateFlow<List<InspectorNode>>(emptyList())
    override val inspector=inspectorRows.asStateFlow()
    override val uiCustomization=MutableStateFlow(UiCustomization())
    override val uiCustomizationError=MutableStateFlow<String?>(null)
    override val configurationRollbackSupported=true
    // M2.7：交付文件归属轮次。currentTurn = 正在运行的 dsh 轮次（turn/start 事件 id），callTurn = 工具调用所在轮次。
    private val liveCardCalls=dev.hoshino.bridge.LiveCallGate()
    private val currentTurn=java.util.concurrent.ConcurrentHashMap<String,String>()
    // Accessed by durable() and its event-coroutine housekeeping only, not normal direct chat.
    private val squadBoundaries=mutableMapOf<String,SquadTurnBoundary>()

    private val callTurn=java.util.concurrent.ConcurrentHashMap<String,String>()
    val m2=M2Runtime(context,turnOf={sid,callId->callId?.let{callTurn["$sid:$it"]}?:currentTurn[sid]},onDelivered={file->publish(HarnessEvent.FileDelivered(file.sessionId,file))}){systemShell.installApk(it)}
    override val presets=MutableStateFlow(listOf("chat" to "聊天","standard" to "Agent","plan" to "Plan","ask" to "Ask","research" to "Research","review" to "Review","goal" to "Goal","auto" to "Auto","orchestrator" to "Orchestrator").map{(id,name)->AgentPreset(id,name,"",true,"",emptyList(),null,PermissionTier.WorkspaceWrite)})
    val workspaceDav=WorkspaceDavController(context.applicationContext,scope){action,args->
        check(runtime.state.value.phase=="已连接"){"先连接手机内核，再开启本地挂载"}
        withTimeout(if(action=="workspace-dav-stop") 1800L else 30_000L){control(action,args)}
    }
    val files=dev.hoshino.bridge.WorkspaceFiles(java.io.File(context.filesDir,"workspace"),java.io.File(context.filesDir,"hoshino-trash"))
    private val restartAfter=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    override val preferredSessionId:String? get()=metadata.getString("last-active-session",null)?.takeIf { id ->
        groupDirectory.owned.value?.let { id !in it } == true && id !in deletedIds.value
    }
    private fun activateSessionInternal(sessionId:String) {
        activeSession=sessionId;metadata.edit().putString("last-active-session",sessionId).apply();if(runtime.state.value.phase=="已连接")scope.launch{runCatching{api().follow(sessionId)}} else showOfflineHistory(sessionId) }
    /**
     * m2.22：内核还没连上时打开任意会话，直接读磁盘上的 dsh 会话日志（只读）显示历史，不等内核。连上后 follow 的快照按 seq 去重。
     */
    private fun showOfflineHistory(sessionId:String){
        if(!cachedRecords[sessionId].isNullOrEmpty())return
        scope.launch{runCatching{
            val entry=OriginalSessionHistory.readOne(context,sessionId)?:return@launch
            if(runtime.state.value.phase=="已连接"||entry.events.isEmpty())return@launch
            runtime.injectLocalFrame("session:$sessionId",JSONObject().put("type","snapshot").put("records",JSONArray(entry.events.map{JSONObject().put("event",it)})))
        }}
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
    fun startKernel(){if(runtime.state.value.phase in setOf("未连接","崩溃"))purgeDeleted();runtime.start()}
    /** 只在内核进程不在时删除会话目录；上一个进程的内核仍活着（启动器稍后会结束它）就留到下次。 */
    private fun purgeDeleted(){
        if(purge.pending().isEmpty()||kernelProcessAlive())return
        runCatching{purge.purge()}.onFailure{runtime.diagnostic("purge: ${it.javaClass.simpleName}")}
        deletedIds.value=purge.pending()
    }
    private fun kernelProcessAlive():Boolean=runCatching{
        val record=java.io.File(context.filesDir,"hoshino/runtime-process.json");if(!record.isFile)return false
        val saved=JSONObject(record.readText());val proc=java.io.File("/proc/${saved.getInt("pid")}");if(!proc.isDirectory)return false
        val stat=java.io.File(proc,"stat").readText();stat.substring(stat.lastIndexOf(')')+2).split(' ')[19]==saved.optString("startTicks")&&java.io.File(proc,"cmdline").readText().contains("node-host")
    }.getOrDefault(false)
    fun stopKernel() { phoneControl.clearGuide(); liveCardCalls.reset();workspaceDav.stop(); approvals.values.forEach { it.complete(ApprovalDecision.Deny) };systemShell.close();runtime.stop() }
    suspend fun closeForRestore(){stopKernel();runtime.stopAndWait()}
    fun disposeAfterRestore(){scope.cancel()}
    override suspend fun restartKernel() {
        workspaceDav.stop()
        for(session in sessionRows.value.filter { it.running })runCatching { api().rpc("session/cancel",JSONObject().put("sessionId",session.id)) }
        withTimeoutOrNull(5000) { sessionRows.first { rows -> rows.none { it.running } } }
        approvals.values.forEach { it.complete(ApprovalDecision.Deny) }
        runtime.stopAndWait();purgeDeleted();runtime.start()
        // Keep the reducer's delivered sequence set: replaying it would duplicate the ZIP store's items.
    }
    override suspend fun kernelLogs()=runtime.state.value.logs
    suspend fun api()=runtime.client()
    private suspend fun publish(event: HarnessEvent)=eventBus.emit(event)
    private suspend fun callback(method: String,body: JSONObject): Any {
        when(method) {
            "intelligent-ui" -> {
                val sid=body.getString("sessionId");val call=body.getString("callId")
                require(sid.length in 1..96 && call.length in 1..256)
                val expected=when(body.getString("op")) { "render"->"render_interactive_ui"; "offerPin"->"pin_interactive_ui"; else->error("未知卡片请求") }
                // Socket and callback are independent transports. Wait for THE matching durable call, never any id offered by a model.
                val turn=(body.opt("turn") as? Number)?.toLong() ?: error("卡片缺少轮次")
                val seq=(body.opt("seq") as? Number)?.toLong() ?: error("卡片缺少事件序号")
                val key=dev.hoshino.bridge.LiveCallGate.Key(sid,turn,seq,call,expected)
                check(liveCardCalls.await(key)){"未找到本轮对应的交互卡片调用"}
                return withContext(Dispatchers.IO) { liveCardCalls.claim(key){ LiveSurfaceStore.handle(context,body) } ?: error("卡片调用已失效") }
            }
            "studio-approve-once" -> {
                val sid=body.getString("sessionId")
                check(sid==activeSession && currentTurn.containsKey(sid) && unlockedForApproval(context)){"必须在当前解锁的会话进行审批"}
                return requestApproval(body,forceOneShot=true,explicitTitle="智能体权限确认")
            }
            "workspace-dav-claim", "workspace-dav-active" -> return workspaceDav.callback(method,body)
            "system-access" -> {val route=refreshSystemAccess();return JSONObject().put("authorized",SystemAccess.authorized(route)).put("route",route.name.lowercase())}
            "system-shell" -> return systemShellCallback(body)
            "system-shell-cancel" -> {
                val id=body.getString("id");val sid=body.getString("sessionId")
                systemShell.cancel(id,sid);return JSONObject()
            }
            "terminal-output" -> {appendAgentTerminal(body.getString("sessionId"),body.getString("text"),if(body.optString("stream")=="stderr")TerminalStream.Error else TerminalStream.Output);return JSONObject()}
            "ui-action" -> return withContext(Dispatchers.Main) {
                AppSurface.activity()
                when(body.getString("action")) {
                    "app_screenshot" -> {
                        val bitmap=AppSurface.capture()
                        try{
                            val (w,h)=app.hoshino.harness.phone.ShotScale.target(bitmap.width,bitmap.height)
                            val scaled=if(w==bitmap.width&&h==bitmap.height) bitmap else android.graphics.Bitmap.createScaledBitmap(bitmap,w,h,true)
                            try{
                                val out=java.io.ByteArrayOutputStream()
                                check(scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG,app.hoshino.harness.phone.ShotScale.QUALITY,out))
                                AppMedia(context).jpegBlock(out.toByteArray(),"Hoshino-app-screenshot.jpg")
                            }finally{if(scaled!==bitmap) scaled.recycle()}
                        }finally{bitmap.recycle()}
                    }
                    "clipboard_read" -> {val cm=context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager;JSONObject().put("text",vault.redact(cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()))}
                    "clipboard_write" -> {copyRedactedPlatformText(context,body.getString("text"));JSONObject().put("written",true)}
                    "share_text" -> {shareRedactedPlatformText(context,body.getString("text"));JSONObject().put("opened",true)}
                    "share_file" -> {AppMedia(context).shareFile(files.resolve(body.getString("path")));JSONObject().put("opened",true)}
                    else -> error("Unknown UI action")
                }
            }
            "ga-health" -> return withContext(Dispatchers.IO) {
                val phone = app.hoshino.harness.phone.PhoneController.of(context)
                val status = phone.handle(JSONObject().put("action", "status"))
                val power = context.getSystemService(android.os.PowerManager::class.java)
                JSONObject().put("phone", status)
                    .put("rom", app.hoshino.harness.phone.RomFamily.current().label)
                    .put("battery_exempt", power.isIgnoringBatteryOptimizations(context.packageName))
                    .put("system_route", currentSystemAccess().name)
                    .put("recent_crash_count", CrashRecorder.forAgent(context).length())
            }
            "self-status" -> return JSONObject().put("currentModel",routing.value.main?.modelId ?: "").put("provider",routing.value.main?.providerId ?: "").put("logs",JSONArray(runtime.state.value.logs))
                // m2.22：self_inspect 结果里带内核启动耗时与加速档（AI 可直接回答「内核为什么慢」）。
                .put("kernelStartup",KernelStartupInfo.forAgent(context,runtime))
                // m2.27：最近崩溃（filesDir/crash），AI 可直接读栈定位闪退。
                .put("recentCrashes",CrashRecorder.forAgent(context))
                // m2.27：悬浮层当前状态 + 最近 30 条事件（含形变帧耗时 morph out/in: frames/max/jank）。
                .put("overlay",JSONObject().put("phase",app.hoshino.harness.phone.PhoneCapsule.state?.phase?.name ?: "NotAttached").put("recent",JSONArray(app.hoshino.harness.phone.OverlayLog.snapshot().takeLast(30))))
            "self-changed" -> {scope.launch {runCatching {refreshControl()}};return JSONObject()}
            // m2.32：内核 reasoning_level 工具改推理等级 → 输入栏滑块跟着变（下一条消息起生效）。
            "reasoning-level" -> {val level=ReasoningEffort.parse(body.optString("level"))?:error("unknown reasoning level");ReasoningBus.emit(ReasoningBus.Change(body.getString("sessionId"),level));return JSONObject().put("ok",true)}
            // m2.32：Ultra 子代理进度 → 步骤流里的「子代理 · 名称」组（工具调用 id 换成本地步骤 id）。
            "subagent-progress" -> {val sid=body.getString("sessionId");val tool=calls["$sid:${body.optString("callId")}"]?:body.optString("callId");publish(UltraProgress.event(sid,tool,body));return JSONObject()}
            "bridge-v1" -> return try{m2.handle(body)}catch(failure:Exception){JSONObject().put("ok",false).put("error",vault.redact(failure.message.orEmpty()).take(1200).ifBlank{"原生能力执行失败"})}
            "question" -> {
                val sid=body.getString("sessionId");val id=UUID.randomUUID().toString();val answer=CompletableDeferred<String>();questions[id]=answer
                val options=body.optJSONArray("options")?:JSONArray()
                publish(HarnessEvent.QuestionAsked(sid,id,"需要你的输入",body.getString("question"),(0 until options.length()).map{QuestionOption(it.toString(),options.getString(it))},true));M2Notifications.question(context,sid,id,body.getString("question"))
                return try{val value=withTimeout(290000){answer.await()};publish(HarnessEvent.QuestionAnswered(sid,id,value));JSONObject().put("answer",value)}finally{questions.remove(id);M2Notifications.dismiss(context,id)}
            }
            "phone" -> return phoneControl.handle(body.put("sessionId",body.optString("sessionId").ifEmpty{activeSession}))
            "app-knowledge" -> return app.hoshino.harness.phone.AppKnowledge.handle(context,body)
            "notifications" -> return app.hoshino.harness.phone.AgentNotifications.handle(context,body)
            "data" -> return app.hoshino.harness.phone.AgentData.handle(context,body)
            "tuning-master" -> {
                val tuning = app.hoshino.harness.audio.TuningMaster.of(context)
                val action = body.getString("action")
                if (action == "status") return withContext(Dispatchers.Main) { tuning.result() }
                val session = body.getString("sessionId").also { check(it.isNotBlank()) }
                withContext(Dispatchers.Main) { tuning.applyIfDelegated(body) }?.let { return it }
                val change = withContext(Dispatchers.Main) { tuning.prepare(body) }
                val approved = requestApproval(JSONObject().put("sessionId", session)
                    .put("tool", "audio_master_$action").put("command", "保存调音方案；音效已连接时同步应用")
                    .put("arguments", JSONObject().put("anchors", change.curve.json())), forceOneShot = true)
                if (!approved.optBoolean("approved")) return JSONObject().put("saved", false).put("status", "未批准，调音方案未改变")
                return withContext(Dispatchers.Main) { tuning.apply(change) }
            }
            "workbench" -> return withContext(Dispatchers.IO) {
                LocalWorkbench.of(context).call(body.getString("action"), body)
            }
            "workflow-trigger" -> return withContext(Dispatchers.IO) {
                app.hoshino.harness.workbench.LocalTriggers.of(context).addWorkflow(body)
            }
            "mcp-config","mcp-secret","mcp-open-url" -> return mcpCallback(method,body)
            "connector-store" -> return withContext(Dispatchers.IO) {
                val store = app.hoshino.harness.connectors.ConnectorStore.of(context)
                when (body.optString("op")) {
                    "list" -> JSONObject().put("items", store.list())
                    "auth" -> store.requestAuth(body.getString("id"))
                    else -> error("连接器操作无效")
                }
            }
            "mcp-wake-profile" -> return withContext(Dispatchers.IO) {
                JSONObject().put("value", mcpStore.secret(body.getString("server"), McpPreview.WAKE_PROFILE) ?: JSONObject.NULL)
            }
            "mcp-wake-progress" -> {
                McpPreview.wakeProgress(body.getString("server"), body.getString("phase"))
                return JSONObject().put("ok", true)
            }
            "mcp-live-source" -> {
                McpPreview.receiveSource(body)
                return JSONObject().put("ok", true)
            }
            "intents" -> return app.hoshino.harness.phone.AgentIntents.handle(context,body)
            "media" -> return app.hoshino.harness.phone.AgentMedia.handle(context,body)
            "location" -> return app.hoshino.harness.phone.AgentLocation.handle(context,body)
            "tweaks" -> return app.hoshino.harness.phone.AgentTweaks.handle(context,body)
            // m2.29：内核（AI 工具 / 未缓存的索引）请 App 下载；报错原样带回（含步骤与逐源记录）。
            "market-index" -> return marketIndexCallback(body)
            "market-fetch" -> return marketService.fetchPackage(body)
            "restart-after-turn" -> {restartAfter.add(body.getString("sessionId"));return JSONObject()}
            "context-notice" -> {contextNotice(body)?.let{publish(it)};return JSONObject()}
            "file-diff" -> {
                val before=body.optString("before","");val after=body.getString("after")
                val lines=before.lines().mapIndexed { i,line->DiffLine(DiffLineType.Remove,line,i+1,null) }+after.lines().mapIndexed{i,line->DiffLine(DiffLineType.Add,line,null,i+1)}
                publish(HarnessEvent.FileDiff(body.getString("sessionId"),body.getString("id"),body.getString("path"),lines));return JSONObject()
            }
        }
        if(method!="approve")error("手机能力即将支持")
        return requestApproval(body)
    }
    private suspend fun requestApproval(body: JSONObject, forceOneShot: Boolean = false, explicitTitle:String="调音变更确认"): JSONObject {
        val session=body.optString("sessionId").ifEmpty { activeSession }
        check(session.isNotEmpty())
        if (!forceOneShot && ApprovalModeRules.autoAnswer(approvalStates.value[session]) != null) {
            return JSONObject().put("approved", true).put("remember", false)
        }
        // Explicit audio delegation is separate from the generic session approval mode.
        val id=UUID.randomUUID().toString();val decision=CompletableDeferred<ApprovalDecision>()
        val network=body.optString("kind")=="network"
        val detail=if(network) "向所选模型接口发送本次上下文" else vault.redact(listOf(body.optString("path"),body.optString("before"),body.optString("after"),body.optJSONObject("arguments")?.toString(2).orEmpty()).filter {it.isNotBlank() && it!="null"}.joinToString("\n").take(12000))
        val tool=body.optString("tool");val phoneStep=tool=="phone_irreversible"
        val oneShot=forceOneShot||tool in ONE_SHOT_APPROVAL_TOOLS||body.optJSONObject("arguments")?.optBoolean("once")==true
        val title=when{forceOneShot->explicitTitle;network->"模型网络请求";phoneStep->"手机不可逆操作";else->"工具执行审批"}
        val command=if(network) "发送到当前 provider" else vault.redact(body.optString("command").ifEmpty{tool}).take(12000)
        if (oneShot) singleUseApprovals.add(id)
        if (forceOneShot) explicitNativeApprovals.add(id)
        approvalOwners[id]=session;approvals[id]=decision
        val card=ChatItem.Approval(id,title,detail,command,null,oneShot)
        val surface=M2Notifications.ledger.register(session,card,SurfacePolicy.from(body),decision,liveApprovalTurns[session])
        return try {
            publish(HarnessEvent.ApprovalRequested(session,id,title,detail,command,oneShot))
            M2Notifications.postApproval(context,surface)
            val chosen=withTimeoutOrNull(ApprovalSurfaceLedger.LIFETIME_MS) { decision.await() } ?: ApprovalDecision.Deny
            publish(HarnessEvent.ApprovalResolved(session,id,chosen))
            JSONObject().put("approved",if (forceOneShot) chosen == ApprovalDecision.AllowOnce && unlockedForApproval(context) else chosen != ApprovalDecision.Deny).put("remember",chosen==ApprovalDecision.AllowSession&&!oneShot)
        } finally {
            M2Notifications.dismissApproval(context,surface)
            approvals.remove(id);approvalOwners.remove(id);singleUseApprovals.remove(id);explicitNativeApprovals.remove(id)
        }
    }
    override suspend fun respondApproval(sessionId: String,approvalId: String,decision: ApprovalDecision) {
        if(approvalOwners[approvalId] != sessionId || (decision == ApprovalDecision.AllowSession && approvalId in singleUseApprovals)) return
        approvals[approvalId]?.complete(decision)
    }
    override suspend fun answerQuestion(sessionId:String,questionId:String,answer:String){questions[questionId]?.complete(answer.take(32000))}
    private fun JSONArray.rows()=(0 until length()).map { getJSONObject(it) }
    /** Kernel recovery audit (redacted, no tool data): filesDir/hoshino/kernel-audit.log, last ~200 lines kept. */
    private fun audit(kind:String,detail:String){runCatching{val f=java.io.File(context.filesDir,"hoshino/kernel-audit.log");f.parentFile?.mkdirs();val crash=runCatching{dev.hoshino.bridge.KernelRecovery.crashReason(runtime.state.value.logs.map{it.toString()})}.getOrNull();val lines=(if(f.isFile)f.readLines() else emptyList())+("${System.currentTimeMillis()} $kind $detail"+(crash?.let{" crash=$it"}?:""));f.writeText(lines.takeLast(200).joinToString("\n")+"\n")}}
    private fun content(array: JSONArray?,type: String)=array?.rows()?.filter { it.optString("type")==type }?.joinToString("") { it.optString("text") }.orEmpty()
    private fun attachmentsOf(array: JSONArray?): List<Attachment> = array?.rows().orEmpty().mapIndexedNotNull { index, block ->
        when (block.optString("type")) {
            "image", "file" -> {
                val a = block.optJSONObject("attachment") ?: JSONObject()
                Attachment(a.optString("attachmentId"), a.optString("name","附件"),
                    if (block.optString("type")=="image") AttachmentKind.Image else AttachmentKind.File,
                    "${a.optLong("bytes")/1024} KB")
            }
            "text" -> if (index > 0) DocumentReferencePrompt.decode(block) else null
            else -> null
        }
    }
    private fun inboxMessage(m: JSONObject): InboxMessage {
        val source = m.optJSONObject("source") ?: JSONObject()
        val blocks = m.optJSONArray("content")
        return InboxMessage(m.optString("id"), source.optString("kind"), source.optString("rpcId").ifEmpty{null},
            DocumentReferencePrompt.visibleUserText(blocks), source.optString("display").ifEmpty{null}, attachmentsOf(blocks))
    }
    /** 把 inbox 变化画到界面：插话气泡及其去向、停止后的交代。 */
    private suspend fun applyInboxEffects(sid:String,effects:List<InboxEffect>){
        val tracker=steerTrackers[sid]
        for(effect in effects)when(effect){
            is InboxEffect.SteerAdded -> {val item=SteerTracker.steerItemId(effect.message.id);Steering.set(item,tracker?.states?.get(effect.message.id)?:SteerState.Received);publish(HarnessEvent.UserMessage(sid,item,effect.message.text,effect.message.attachments,steer=true))}
            is InboxEffect.SteerCancelled -> Steering.set(SteerTracker.steerItemId(effect.messageId),SteerState.Cancelled)
            // 撤回成功：气泡从对话里去掉（胶囊等其他读 SessionStore 的地方同样看不到）。
            is InboxEffect.SteerWithdrawn -> {val item=SteerTracker.steerItemId(effect.messageId);Steering.set(item,SteerState.Withdrawn);publish(HarnessEvent.ItemDiscarded(sid,item))}
            is InboxEffect.StopNoteAdded -> effect.message.display?.takeIf{it.isNotBlank()}?.let{text->val item=SteerTracker.stopNoteItemId(effect.message.id);publish(HarnessEvent.AssistantDelta(sid,item,"**已停止 · 停止前的交代**\n\n"+vault.redact(text)));publish(HarnessEvent.AssistantDone(sid,item))}
        }
    }
    /** 快照只带最近一页事件；用其中的 dsh `inbox` 投影校正插话镜像（见 [SteerTracker.seed]）。 */
    private suspend fun seedInbox(sid:String,projections:JSONObject?){
        val inbox=projections?.optJSONObject("values")?.optJSONObject("inbox") ?: return
        val turn=inbox.optJSONArray("next-turn")?.rows().orEmpty().map(::inboxMessage)
        val step=inbox.optJSONArray("next-step")?.rows().orEmpty().map(::inboxMessage)
        applyInboxEffects(sid,trackerOf(sid).seed(turn,step))
    }
    private suspend fun accept(sid: String,frame: JSONObject) {
        if(sid in deletedIds.value)return
        when(frame.optString("type")) {
            "snapshot" -> {
                val pending=metadata.getBoolean("pending:$sid",false)
                val records=frame.getJSONArray("records").rows()
                records.forEach { record -> durable(sid,record.getJSONObject("event"),true) }
                publishDeliveries(sid)
                seedInbox(sid,frame.optJSONObject("projections"))
                if(pending){val last=records.map{it.getJSONObject("event")}.lastOrNull{it.optString("type") in setOf("turn/start","turn/end")};if(last?.optString("type")=="turn/end"&&last.optJSONObject("data")?.optJSONObject("reason")?.optString("kind")=="completed")metadata.edit().remove("pending:$sid").apply()}
                frame.optJSONObject("projections")?.optJSONObject("values")?.let{publishContext(sid,it)}
            }
            "event" -> durable(sid,frame.getJSONObject("event"))
            "assistant-stream" -> {
                val f=frame.getJSONObject("frame")
                when(f.optString("type")) {
                    // 上一次尝试没有落成 assistant/message 就开始了新的尝试 = 那次请求失败、正在重试：清掉它已流出的半句。
                    "start" -> {discardLive(sid);live[sid]=Live("a:${f.getString("attemptId")}")}
                    "chunk" -> {
                        val l=live.getOrPut(sid) { Live("a:${f.getString("attemptId")}") };val chunk=f.getJSONObject("chunk");val delta=chunk.optString("text")
                        when(chunk.optString("type")) {
                            "text-delta" -> { l.text.append(delta);publish(HarnessEvent.AssistantDelta(sid,l.id,delta)) }
                            "reasoning-delta" -> if(HostedSearchSteps.isStep(delta))HostedSearchSteps.events(sid,"ws:${l.id}:${l.steps++}",delta).forEach{publish(it)} else { l.thinking.append(delta);publish(HarnessEvent.ThinkingDelta(sid,"r:${l.id}",delta)) }
                        }
                    }
                    "end" -> live[sid]?.let { l -> if(l.text.isNotEmpty())publish(HarnessEvent.AssistantDone(sid,l.id));if(l.thinking.isNotEmpty())publish(HarnessEvent.ThinkingDone(sid,"r:${l.id}",android.os.SystemClock.elapsedRealtime()-l.started)) }
                }
            }
        }
    }
    /** 断流重试（m2.10 T4，对照 Mika 0.1.24）：失败的那次尝试已流出的正文/思考不留在界面上，重试的回答不会重复半句。 */
    private suspend fun discardLive(sid:String){
        val l=live.remove(sid)?:return
        for(item in StreamRetry.discardedItems(l.id,l.text.isNotEmpty(),l.thinking.isNotEmpty(),l.steps))publish(HarnessEvent.ItemDiscarded(sid,item))
    }
    private suspend fun durable(sid: String,event: JSONObject,replay:Boolean=false) {
        val seq=event.getInt("seq");if(!seen.getOrPut(sid) { mutableSetOf() }.add(seq))return
        // m3.4：删除 / 撤回 / 编辑 / 重试截掉的那段（内核已从模型上下文排除），界面重放时同样跳过。
        if(seq in hiddenOf(sid))return
        val id="e:$seq";val data=event.optJSONObject("data") ?: return
        val recordedAt = OriginalSessionHistory.time(event.opt("time")).takeIf { it > 0 }
        cachedRecords[sid]=(cachedRecords[sid].orEmpty().filterNot{it.optInt("seq")==seq}+event).takeLast(300)
        if(event.optString("type") in setOf("user/message","assistant/message")){val time=OriginalSessionHistory.time(event.opt("time"));sessionRows.update{rows->rows.map{if(it.id==sid)it.copy(updatedAt=time)else it}}}
        when(event.getString("type")) {
            "turn/start" -> {
                if (metadata.getBoolean("squad:$sid",false) &&
                    !squadBoundaries.getOrPut(sid) { SquadTurnBoundary() }.start(seq,data)) return
                // This is dsh's actual numeric turn identity (NOT the session, sequence number or timestamp).
                if (!replay) (data.opt("turn") as? Number)?.toLong()?.takeIf { it >= 0 }?.let { liveApprovalTurns[sid]=it;liveCardCalls.start(sid,it) }
                attemptText.remove(sid)
                if (!replay) M2SafeMode.recordRunningMemory(context)
                val at = recordedAt ?: System.currentTimeMillis()
                tokenTurns[sid] = TurnTokens(at)
                currentTurn[sid] = id
                publish(HarnessEvent.TurnStarted(sid, id, at, replayed = replay))
                sessionRows.update { list -> list.map { if (it.id == sid) it.copy(running = true) else it } }
            }
            "turn/end" -> {
                val squad=metadata.getBoolean("squad:$sid",false)
                // Validate before changing running/approval/text state. A prior end in a
                // reconnect snapshot must never be attributed to the currently active turn.
                val ownedId = if (squad) squadBoundaries[sid]?.end(seq,data) ?: return else null
                if (!replay) (data.opt("turn") as? Number)?.toLong()?.takeIf { it >= 0 }?.let {
                    liveApprovalTurns.remove(sid,it);liveCardCalls.end(sid,it); M2Notifications.ledger.revokeSession(sid,it)
                }
                if(!replay)metadata.edit().remove("pending:$sid").apply()
                val turnId = ownedId?.also { currentTurn.remove(sid,it) } ?: currentTurn.remove(sid) ?: id
                callTurn.keys.removeIf { it.startsWith("$sid:") }
                tokenTurns.remove(sid)?.takeIf{it.reported}?.let{u->publish(HarnessEvent.UsageReported(sid,turnId,Usage(u.input,u.output,u.cache,u.reasoning,((recordedAt ?: System.currentTimeMillis()) - u.start).coerceAtLeast(0))))}
                live.remove(sid)?.let { l -> if(l.text.isNotEmpty())publish(HarnessEvent.AssistantDone(sid,l.id));if(l.thinking.isNotEmpty())publish(HarnessEvent.ThinkingDone(sid,"r:${l.id}",android.os.SystemClock.elapsedRealtime()-l.started)) }
                val reason=data.optJSONObject("reason")
                val kind=reason?.optString("kind")
                val failure=reason?.optJSONObject("error")
                if(kind=="error") {
                    // Publish preserved public text before terminal. The group collects terminal exactly once.
                    attemptText.remove(sid)?.takeIf{it.isNotBlank()}?.let{kept->
                        publish(HarnessEvent.AssistantDelta(sid,"kept:$seq",kept+if(squad)"" else "\n\n> 回答在这里中断了，以上是已经收到的部分（已保留）。"))
                        publish(HarnessEvent.AssistantDone(sid,"kept:$seq"))
                    }
                }
                if(!replay&&!AppSurface.foreground&&!squad)
                    M2Notifications.post(context,"Hoshino 任务"+if(kind=="error")"失败"else"完成","打开应用查看会话结果")
                publish(HarnessEvent.TurnFinished(sid, turnId, kind=="aborted", recordedAt,
                    failure=squadTurnFailure(kind,failure), replayed=replay))
                sessionRows.update { list -> list.map { if(it.id==sid)it.copy(running=false) else it } }
                scope.launch{persistCache()}
                scope.launch{runCatching{api().rpc("session/list",JSONObject()).getJSONArray("items").rows().firstOrNull{it.optString("sessionId")==sid}?.optJSONObject("projections")?.optJSONObject("values")?.let{publishContext(sid,it)}}}
                if(kind=="error") {
                    val facts=listOfNotNull(failure?.optString("code")?.takeIf { it.isNotBlank() },failure?.optInt("status")?.takeIf { it in 100..599 }?.let { "HTTP $it" }).joinToString(" · ")
                    val detail=failureDetail(sid,failure)
                    val (why,action)=StabilityErrors.describe(failure?.optString("code"),failure?.optInt("status")?.takeIf{it in 100..599},failure?.optString("message"))
                    publish(HarnessEvent.Notice(sid,"error:$seq",StabilityErrors.noticeText(why,action,"请求未完成${if(facts.isBlank()) "" else "（$facts）"}：$detail")))
                }
            }
            "user/message" -> when(data.optJSONObject("source")?.optString("kind")) {
                "user" -> {
                    // 插话在进 inbox 时已画出气泡；被认领成 user/message 时只把状态改为「已加入当前任务」。
                    val messageId=data.optString("id")
                    if(messageId.isNotEmpty()&&steerTrackers[sid]?.onUserMessage(messageId)==true)Steering.set(SteerTracker.steerItemId(messageId),SteerState.Joined)
                    else {
                        val blocks = data.optJSONArray("content")
                        publish(HarnessEvent.UserMessage(sid,id,DocumentReferencePrompt.visibleUserText(blocks),attachmentsOf(blocks)))
                    }
                }
                // 停止交代被下一轮认领；它进 inbox 的事件不在已加载的这一页里时在这里补画。
                SteerTracker.STOP_NOTE_SOURCE -> trackerOf(sid).onNoteMessage(inboxMessage(data))?.let{applyInboxEffects(sid,listOf(it))}
            }
            // dsh 把失败的那次流式尝试落成 assistant/attempt（不进上下文）；重放时没有 live 缓冲，无事可做。
            "assistant/attempt" -> {attemptText[sid]=attemptTextOf(data);if(!replay)discardLive(sid)}
            "agent/inbox/spliced" -> {
                val inserted=data.optJSONArray("inserted")?.rows().orEmpty().map(::inboxMessage)
                applyInboxEffects(sid,trackerOf(sid).onSplice(data.optString("target"),data.optInt("start"),data.optInt("removedCount",0),inserted,data.optString("outcome").ifEmpty{null}))
            }
            "session/title" -> sessionRows.update { list -> list.map { if(it.id==sid)it.copy(title=data.optString("title",it.title)) else it } }
            "assistant/message" -> {
                data.optJSONObject("usage")?.let{usage->val u=tokenTurns.getOrPut(sid){TurnTokens(event.optLong("time",System.currentTimeMillis()))};u.reported=true;u.input+=usage.optInt("inputTokens");u.output+=usage.optInt("outputTokens");u.cache+=usage.optInt("cacheReadTokens");u.reasoning+=usage.optInt("reasoningTokens")}
                val message=data.getJSONObject("message");val text=content(message.optJSONArray("content"),"text")
                // Model-hosted search steps (see HostedSearchSteps) are process items, not thinking text.
                val (steps,reasoning)=HostedSearchSteps.split(message.optJSONArray("content")?.rows()?.filter{it.optString("type")=="reasoning"}?.map{it.optString("text")}.orEmpty())
                val l=live.remove(sid)
                if(l==null) {
                    steps.forEachIndexed{i,step->HostedSearchSteps.events(sid,"ws:$id:$i",step).forEach{publish(it)}}
                    if(reasoning.isNotEmpty()) {publish(HarnessEvent.ThinkingDelta(sid,"r:$id",reasoning));publish(HarnessEvent.ThinkingDone(sid,"r:$id",0))}
                    if(text.isNotEmpty()) {publish(HarnessEvent.AssistantDelta(sid,id,text));publish(HarnessEvent.AssistantDone(sid,id))}
                } else {
                    if(text.length>l.text.length && text.startsWith(l.text))publish(HarnessEvent.AssistantDelta(sid,l.id,text.substring(l.text.length)))
                    if(text.isNotEmpty())publish(HarnessEvent.AssistantDone(sid,l.id))
                    if(l.thinking.isNotEmpty())publish(HarnessEvent.ThinkingDone(sid,"r:${l.id}",android.os.SystemClock.elapsedRealtime()-l.started))
                }
            }
            "request/context" -> {data.optInt("contextWindow").takeIf{it>0}?.let{capacities[sid]=it;publish(HarnessEvent.ContextUsageChanged(sid,ContextUsage(0,it,emptyList())))}}
            "tool/call" -> { val call=data.getString("callId");calls["$sid:$call"]=id;currentTurn[sid]?.let{callTurn["$sid:$call"]=it};val name=data.getString("name");if(!replay && (name=="render_interactive_ui" || name=="pin_interactive_ui")) (data.opt("turn") as? Number)?.toLong()?.let{liveCardCalls.observed(dev.hoshino.bridge.LiveCallGate.Key(sid,it,seq.toLong(),call,name))};publish(HarnessEvent.ToolCallStarted(sid,id,name,name,data.getString("arguments"),when(name){"bash","terminal" -> ToolKind.Bash;"write","edit" -> ToolKind.Edit;else -> ToolKind.Generic},callId=call, recordedAt = recordedAt.takeIf { replay }));if(name=="bash")appendAgentTerminal(sid,"$ "+JSONObject(data.getString("arguments")).optString("command"),TerminalStream.Input) }
            "tool/result" -> {
                val result=data.getJSONObject("message")
                if(!replay)(data.opt("turn") as? Number)?.toLong()?.let{liveCardCalls.finished(sid,it,result.getString("toolCallId"))}
                val callId=calls["$sid:${result.getString("toolCallId")}"] ?: return
                publish(HarnessEvent.ToolCallOutput(sid,callId,content(result.optJSONArray("content"),"text")))
                publish(HarnessEvent.ToolCallFinished(sid,callId,if(result.optBoolean("isError"))ToolStatus.Failed else ToolStatus.Success, at = recordedAt))
                if(result.optString("toolName")=="bash" || terminalRows.value.any{it.id=="agent:$sid"})appendAgentTerminal(sid,content(result.optJSONArray("content"),"text"),if(result.optBoolean("isError"))TerminalStream.Error else TerminalStream.Output)
            }
        }
        if(event.getString("type")=="turn/end" && restartAfter.remove(sid))scope.launch {delay(500);restartKernel()}
    }
    private suspend fun publishContext(sid:String,values:JSONObject) {
        val pressure=values.optJSONObject("contextPressure")
        val parts=values.optJSONObject("contextBreakdown")
        if(pressure==null && parts==null)return
        val breakdown=mutableListOf<Pair<String,Int>>()
        parts?.let{breakdown+=listOf("系统提示（估算）" to it.optInt("systemTokens"),"工具定义（估算）" to it.optInt("toolsTokens"),"会话消息（估算）" to it.optInt("messageTokens"))}
        if(pressure?.has("pressureTokens")==true)breakdown+="最近实际输入" to pressure.optInt("pressureTokens")
        if(pressure?.has("projectedTokens")==true)breakdown+="下次请求（估算）" to pressure.optInt("projectedTokens")
        val used=when{pressure?.has("projectedTokens")==true->pressure.optInt("projectedTokens");pressure?.has("pressureTokens")==true->pressure.optInt("pressureTokens");else->parts?.let{it.optInt("systemTokens")+it.optInt("toolsTokens")+it.optInt("messageTokens")} ?: 0}
        val limit=pressure?.optInt("contextWindow")?.takeIf{it>0} ?: capacities[sid] ?: 128000
        publish(HarnessEvent.ContextUsageChanged(sid,ContextUsage(used.coerceAtLeast(0),limit,breakdown)))
    }
    suspend fun refreshSessions() {
        val history=withContext(Dispatchers.IO){OriginalSessionHistory.read(context)}.associateBy{it.id}
        val client=api();val items=client.rpc("session/list",JSONObject()).getJSONArray("items").rows()
        val recovered=workspaceRows.value.toMutableList()
        val rows=items.map { row ->
            row.optJSONObject("projections")?.optJSONObject("values")?.let{publishContext(row.getString("sessionId"),it)}
            val id=row.getString("sessionId");val old=sessionRows.value.firstOrNull { it.id==id }
            val cwd=row.optString("cwd").replace(Regex("^/workspace(?=/|$)"),"/root/workspace")
            val saved=old?.workspaceId ?: metadata.getString("workspace:$id","ws-default")!!
            val workspace=recovered.firstOrNull{it.path==cwd} ?: recovered.firstOrNull{it.id==saved} ?: Workspace(saved,cwd.substringAfterLast('/').ifBlank{"历史工作区"},cwd.ifBlank{"/root/workspace"}).also{recovered.add(it)}
            val title=(row.optJSONObject("projections")?.optJSONObject("values")?.opt("title") as? String)?.takeIf{it.isNotBlank()} ?: old?.title
            SessionInfo(id,title ?: "会话 ${id.take(8)}",workspace.id,old?.presetId ?: metadata.getString("preset:$id","standard")!!,old?.tier ?: PermissionTier.entries.firstOrNull{it.key==metadata.getString("tier:$id",null)} ?: PermissionTier.WorkspaceWrite,history[id]?.created ?: old?.createdAt ?: OriginalSessionHistory.time(row.opt("updatedAt")),history[id]?.updated ?: old?.updatedAt ?: 0L,row.getBoolean("running"),old?.archived ?: metadata.getBoolean("archived:$id",false),row.optString("parentSessionId").ifEmpty { null })
        }
        val deleted=deletedIds.value
        workspaceRows.value=recovered.distinctBy{it.id};sessionRows.value=(rows+sessionRows.value.filter{local->metadata.getBoolean("local:${local.id}",false)&&rows.none{it.id==local.id}}).filterNot{it.id in deleted}
        flushForgetQueue()
        preferredSessionId?.takeIf{it !in deleted}?.let{client.follow(it)}
        scope.launch{persistCache()}
    }
    override suspend fun searchSessions(query:String):SessionSearchResults {
        val value=api().rpc("session/search",JSONObject().put("query",query.trim()))
        val owned=groupDirectory.owned.filterNotNull().first()
        val hits=value.getJSONArray("items").rows().filter{isDirectSession(it.optString("sessionId"),owned,deletedIds.value)}
            .map{SessionSearchHit(it.getString("sessionId"),vault.redact(it.getString("snippet")))}
        if(hits.any{hit->sessionRows.value.none{it.id==hit.sessionId}})refreshSessions()
        return SessionSearchResults(hits,value.optBoolean("hasMore"))
    }
    /**
     * system_shell: Shizuku when it is ready, else (or when Shizuku cannot even bind) the built-in helper.
     * The kernel already applied the tier gate and the approval policy; the session tier it reports is authoritative
     * over the local row, which is re-synced here (m2.8.1: a stale row made every call fail with a bare 500).
     */
    private suspend fun systemShellCallback(body: JSONObject): JSONObject {
        val sid=body.getString("sessionId")
        val local=sessionRows.value.firstOrNull{it.id==sid}?.tier
        val kernelTier=body.optString("tier").ifEmpty{null}
        check(SystemAccess.sessionAllowsSystemShell(local,kernelTier)){SystemAccess.SESSION_NOT_FULL_ACCESS}
        if(local!=PermissionTier.FullAccess && kernelTier==PermissionTier.FullAccess.key)syncLocalTier(sid,PermissionTier.FullAccess)
        shizukuConnection.refresh()
        val id=body.getString("id");val command=body.getString("command");val timeout=body.optInt("timeout",120000)
        val echo:(String)->Unit={ text -> appendAgentTerminal(sid,text,TerminalStream.Output) }
        check(SystemAccess.authorized(currentSystemAccess())) { SystemAccess.UNAVAILABLE }
        return try { systemShell.execute(id,sid,command,timeout,echo).put("host","shizuku") }
        catch (failure: dev.hoshino.bridge.ShizukuUnavailable) { throw IllegalStateException(SystemAccess.UNAVAILABLE, failure) }
    }
    private fun syncLocalTier(sessionId:String,tier:PermissionTier){
        sessionRows.update { list -> list.map { if(it.id==sessionId)it.copy(tier=tier) else it } };metadata.edit().putString("tier:$sessionId",tier.key).apply()
    }
    override suspend fun createSession(workspaceId: String,presetId: String,tier: PermissionTier): SessionInfo {
        require(tier!=PermissionTier.FullAccess || SystemAccess.authorized(refreshSystemAccess())) { SystemAccess.ENABLE_FIRST }
        val path=workspaceRows.value.firstOrNull { it.id==workspaceId }?.path ?: "/root/workspace"
        val id=UUID.randomUUID().toString()
        val connected=runtime.state.value.phase=="已连接"
        if(connected)api().rpc("session/create",JSONObject().put("cwd",path).put("sessionId",id))else metadata.edit().putBoolean("local:$id",true).apply()
        val now=System.currentTimeMillis();val result=SessionInfo(id,"新会话",workspaceId,presetId,tier,now,0L)
        sessionRows.update { it.filterNot { row -> row.id==id }+result };activeSession=id;activateSession(id);if(connected)api().follow(id)
        metadata.edit().putString("workspace:$id",workspaceId).putString("preset:$id",presetId).putString("tier:$id",tier.key).apply()
        return result
    }
    override suspend fun renameSession(sessionId: String,title: String) { val value=api().rpc("session/rename",JSONObject().put("sessionId",sessionId).put("title",title));sessionRows.update { list -> list.map { if(it.id==sessionId)it.copy(title=value.getString("title")) else it } } }
    override suspend fun forkSession(sessionId: String): SessionInfo { val id=api().rpc("session/fork",JSONObject().put("sessionId",sessionId)).getString("sessionId");refreshSessions();return sessionRows.value.first { it.id==id } }
    override suspend fun setSessionTier(sessionId: String,tier: PermissionTier) {
        require(tier!=PermissionTier.FullAccess || SystemAccess.authorized(refreshSystemAccess())) { SystemAccess.ENABLE_FIRST }
        control("session-options",JSONObject().put("sessionId",sessionId).put("tier",tier.key))
        syncLocalTier(sessionId,tier)
    }
    /**
     * One user turn with kernel recovery: an orphaned/crashed kernel (session.lock still held → "is already owned by an
     * active write handle", or the loopback link dropped) restarts the kernel and retries once; a busy session cancels the
     * stale turn and waits for idle instead of failing; a session the kernel no longer has open is reloaded via session/list.
     */
    override suspend fun send(sessionId: String,text: String,attachments: List<Attachment>,options: TurnOptions) =
        dev.hoshino.bridge.KernelRecovery.runWithRecovery({ sendOnce(sessionId,text,attachments,options) }) { action, failure, cause ->
            audit("kernel-recovery", "${failure.name}/${action.name}: "+vault.redact(cause.message.orEmpty()).take(300))
            when(action){
                dev.hoshino.bridge.KernelRecovery.Action.RestartKernel -> { restartKernel(); publish(HarnessEvent.Notice(sessionId,"kernel-recovered:${System.currentTimeMillis()}","内核已重启，已自动恢复")) }
                dev.hoshino.bridge.KernelRecovery.Action.CancelStaleTurn -> {
                    var polls=0
                    while(true){
                        val running=sessions.value.firstOrNull{it.id==sessionId}?.running==true||runCatching{api().rpc("session/list",JSONObject()).getJSONArray("items").rows().firstOrNull{it.optString("sessionId")==sessionId}?.optBoolean("running")==true}.getOrDefault(false)
                        when(dev.hoshino.bridge.KernelRecovery.nextBusyState(running,polls)){
                            dev.hoshino.bridge.KernelRecovery.BusyState.Ready -> break
                            dev.hoshino.bridge.KernelRecovery.BusyState.Cancel -> runCatching{api().rpc("session/cancel",JSONObject().put("sessionId",sessionId))}
                            dev.hoshino.bridge.KernelRecovery.BusyState.Wait -> kotlinx.coroutines.delay(500)
                            dev.hoshino.bridge.KernelRecovery.BusyState.GiveUp -> throw cause
                        }
                        polls++
                    }
                }
                dev.hoshino.bridge.KernelRecovery.Action.ReloadSession -> runCatching{api().rpc("session/list",JSONObject())}
                dev.hoshino.bridge.KernelRecovery.Action.None -> throw cause
            }
        }
    internal suspend fun dispatchLocalRule(rule: LocalTrigger, dispatchId: String) {
        startKernel()
        withTimeoutOrNull(45_000) { connection.first { it == ConnectionState.Connected } }
            ?: error("内核尚未连接")
        if (rule.workflowId.isNotBlank()) {
            control("workflows", JSONObject().put("op", "run-direct").put("id", rule.workflowId)
                .put("revision", rule.workflowRevision).put("input", JSONObject(rule.workflowInput)).put("run", dispatchId))
            return
        }
        val model = providers.value.firstOrNull { it.id == rule.model.providerId && it.enabled }
            ?.models?.firstOrNull { it.id == rule.model.modelId } ?: error("模型未配置")
        val sessionId = triggerSessionId(dispatchId)
        val client = api()
        val found = client.rpc("session/list", JSONObject()).getJSONArray("items").rows().any { it.optString("sessionId") == sessionId }
        if (!found) client.rpc("session/create", JSONObject().put("sessionId", sessionId).put("cwd", "/root/workspace"))
        metadata.edit().putString("workspace:$sessionId", "ws-default").putString("preset:$sessionId", "standard")
            .putString("tier:$sessionId", PermissionTier.WorkspaceWrite.key).apply()
        client.follow(sessionId)
        if (!found) renameSession(sessionId, "触发器 · ${rule.name}")
        val attached=control("custom-ai",JSONObject().put("op","for_trigger").put("triggerId",rule.id)).optJSONObject("profile")
        val scheduledProfile=attached?.let{control("custom-ai",JSONObject().put("op","bind").put("id",it.getString("id")).put("sessionId",sessionId).put("background",true)).getJSONObject("profile")}
        val options = TurnOptions("standard", PermissionTier.WorkspaceWrite, rule.model, model.defaultEffort, false)
        sendOnce(sessionId, rule.prompt, emptyList(), options, backgroundRequest = dispatchId, transientStudio=scheduledProfile)
        runCatching { refreshSessions() }
    }

    private suspend inline fun <T> squadStep(
        step:SquadDispatchStep, detail:String, reset:Boolean=false, group:Boolean=true, block:()->T
    ):T {
        if(!group)return block()
        try{return block()}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:SquadDispatchException){throw e}
        catch(e:Exception){throw SquadDispatchException(step,detail,reset,e)}
    }

    private suspend fun squadApi():dev.hoshino.bridge.SessionClient =
        withTimeoutOrNull(6500){api()} ?: throw SquadDispatchException(SquadDispatchStep.Connection,"本机内核未及时连接。")

    /** Room-only local workbench adapter. No UI activation, automatic reconnect, or queued offline replay. */
    internal suspend fun createSquadMemberSession(roomId: String, title: String): String {
        check(runtime.state.value.phase == "已连接") { "内核尚未连接" }
        val id = UUID.randomUUID().toString()
        val transport = squadApi()
        withContext(Dispatchers.IO) { groupDirectory.claim(roomId,id) }
        squadStep(SquadDispatchStep.OpenSession,"本机没有建立成员会话。"){
            transport.rpc("session/create", JSONObject().put("sessionId", id).put("cwd", "/root/workspace"), timeoutSeconds=8)
        }
        squadStep(SquadDispatchStep.FollowSession,"没有收到成员的消息订阅确认。",reset=true){transport.followReady(id)}
        // A display label is not a prerequisite for a working session.
        runCatching{transport.rpc("session/rename", JSONObject().put("sessionId", id).put("title", title.take(60)), timeoutSeconds=4)}
            .onFailure{if(it is kotlinx.coroutines.CancellationException)throw it}
        return id
    }

    /** Called only for a locally confirmed room deletion after its plan has drained. No provider
     * request, workspace mutation, deletion of referenced originals or reliance on a display name. */
    internal suspend fun retireSquadRoom(roomId:String,candidates:Set<String>,protected:Set<String>) {
        groupDirectory.owned.filterNotNull().first()
        withContext(Dispatchers.IO) {
            val exact=groupDirectory.forRemoval(roomId,candidates,protected)
            if(exact.isNotEmpty()) {
                for(sid in exact){liveCardCalls.forget(sid);LiveSurfaceStore.clearSession(context,sid)}
                purge.mark(exact)
                deletedIds.update { it+exact }
                if(runtime.state.value.phase in setOf("未连接","崩溃"))purgeDeleted()
            }
        }
    }

    internal suspend fun promptSquadMember(sessionId: String, body: String, model: ModelRef, effort: app.hoshino.harness.squad.SquadEffortDecision, images: List<app.hoshino.harness.squad.SquadFileInfo> = emptyList()) {
        check(effort.localLevel != ReasoningEffort.Ultra)
        released.remove(sessionId)
        metadata.edit().putBoolean("squad:$sessionId",true).remove("pending:$sessionId").apply()
        squadStep(SquadDispatchStep.Isolation,"内核没有确认只读隔离，未发送。",reset=true){
            check(squadApi().mobile("control",JSONObject().put("action","squad-lock").put("request",JSONObject().put("sessionId",sessionId)),timeoutSeconds=8).optBoolean("locked"))
        }
        sendOnce(sessionId, body, emptyList(), TurnOptions("chat", PermissionTier.ReadOnly, model, effort.localLevel, false),
            backgroundRequest = UUID.randomUUID().toString(), preserveProviderSettings = true, squadImages = images, allowRecovery = false, squadReasoning = effort)
    }

    internal suspend fun steerSquadMember(id: String, text: String) {
        val transport = squadApi()
        transport.rpc("session/prompt", JSONObject().put("sessionId", id).put("requestId", UUID.randomUUID().toString())
            .put("mode", "steer").put("content", promptContent(transport, id, text, emptyList())),timeoutSeconds=3)
    }

    internal suspend fun recoverSquadMemberTurn(id: String, startId: String): SquadTurnReceipt? {
        if (!metadata.getBoolean("squad:$id", false)) return null
        return withContext(Dispatchers.IO) {
            val entry = OriginalSessionHistory.readOne(context, id) ?: return@withContext null
            recoverSquadTurn(entry.events, startId)?.let { it.copy(text = vault.redact(it.text)) }
        }
    }

    internal suspend fun hasLiveCard(sid:String,call:String)=withContext(Dispatchers.IO){LiveSurfaceStore.read(context,sid,call)!=null}
    internal suspend fun stopSquadMember(id: String) {
        liveCardCalls.forget(id)
        M2Notifications.ledger.revokeSession(id)
        val transport=squadApi()
        transport.rpc("session/cancel",JSONObject().put("sessionId",id),timeoutSeconds=3)
        for (item in steerTrackers[id]?.unconsumed().orEmpty()) {
            transport.rpc("session/updateQueue",JSONObject().put("sessionId",id).put("itemId",item).put("action",JSONObject().put("kind","remove")),timeoutSeconds=3)
        }
    }

    private suspend fun sendOnce(
        sessionId: String, text: String, attachments: List<Attachment>, options: TurnOptions,
        backgroundRequest: String? = null,
        preserveProviderSettings: Boolean = false,
        squadImages: List<app.hoshino.harness.squad.SquadFileInfo> = emptyList(),
        allowRecovery: Boolean = true,
        squadReasoning: app.hoshino.harness.squad.SquadEffortDecision? = null,
        transientStudio:org.json.JSONObject?=null,
        beforeSubmit:(()->Unit)?=null,
    ) {
        if(runtime.state.value.phase!="已连接"){
            check(backgroundRequest == null && transientStudio==null) { "内核已离线；没有把临时角色的消息改用普通身份发送" }
            val id="waiting:"+UUID.randomUUID();outbox.add(PendingKernelMessages.Pending(id,sessionId,text,attachments,options,workspaceRows.value.firstOrNull{it.id==sessionRows.value.firstOrNull{s->s.id==sessionId}?.workspaceId}?.path?:"/root/workspace"));Hoshino.store.enqueue(sessionId,QueuedMessage(id,text,attachments));persistCache();startKernel();return
        }
        val bound=metadata.getString("studio-profile:$sessionId",null)
        val studioOpts=transientStudio ?: if(bound!=null && !preserveProviderSettings) {
            val value=control("custom-ai",JSONObject().put("op","bind").put("id",bound).put("sessionId",sessionId))
            value.optJSONObject("profile") ?: error("未能验证智能体设置，本轮未发送")
        } else null
        val effective=studioOpts?.let { profile ->
            val binding=StudioRoute.from(profile,providers.value,options.model,interactive=backgroundRequest==null)
            options.copy(model=binding.ref,effort=binding.local)
        } ?: options
        val studioWire=studioOpts?.let{StudioRoute.from(it,providers.value,options.model,interactive=backgroundRequest==null).wire}
        val client=if(allowRecovery)api() else squadApi()
        if (backgroundRequest == null) activeSession=sessionId
        if(!allowRecovery)squadStep(SquadDispatchStep.FollowSession,"没有收到成员的消息订阅确认，未发送。",reset=true){
            client.followReady(sessionId)
        }
        val localDeadline=if(allowRecovery)0L else 8L
        val model=effective.model ?: error("请先配置模型供应商")
        val provider=providers.value.first{it.id==model.providerId}
        metadata.edit().putString("session-provider:$sessionId",provider.id).apply()
        val modelInfo=provider.models.first{it.id==model.modelId}
        // m2.32: Max and Ultra both run the model's top reasoning level (ReasoningMap). Models whose 推理 switch is off get no
        // reasoning parameter at all — the kernel's deep-think prompt carries the level instead (plugins/hoshino-reasoning) —
        // so a level no longer silently flips a non-reasoning model to reasoning=true (that 400'd on APIs without the field).
        val top=effective.effort==ReasoningEffort.Max||effective.effort==ReasoningEffort.Ultra
        // Native Gemini's outputTokenLimit is the provider's ceiling, not an app preference to raise.
        val maxBudget=if(top&&modelInfo.reasoning&&provider.protocol!=ProviderProtocol.GeminiNative)maxOf(modelInfo.maxOutput,minOf(32768,(modelInfo.contextLength-1024).coerceAtLeast(modelInfo.maxOutput))) else modelInfo.maxOutput
        if(!preserveProviderSettings && studioOpts==null && modelInfo.reasoning && (maxBudget!=modelInfo.maxOutput || provider.protocol==ProviderProtocol.Anthropic && top && modelInfo.defaultEffort!=ReasoningEffort.Max))
            upsertProvider(provider.copy(models=provider.models.map{if(it.id==model.modelId)it.copy(defaultEffort=if(top)ReasoningEffort.Max else it.defaultEffort,maxOutput=maxBudget) else it}))
        if (squadReasoning?.key != null) check(squadReasoning.key in app.hoshino.harness.squad.SquadReasoning.choices(modelInfo, provider)) {
            "成员模型的推理能力在本次派发前已变化；未发送"
        }
        val wire=if(studioOpts!=null) studioWire else if (squadReasoning != null) squadReasoning.key else ReasoningMap.wireEffort(effective.effort,modelInfo.reasoning,availableReasoningLevels(modelInfo.id,modelInfo.reasoningLevels,modelInfo.defaultEffort))
        val ultra=reasoningPrefs.ultra()
        val localPreferences = withContext(Dispatchers.IO) {
            LocalWorkbench.of(context).agentPreferences().map {
                JSONObject().put("name", it.key).put("description", it.description)
            }
        }
        require(attachments.none{it.kind==AttachmentKind.Image || it.kind==AttachmentKind.Camera} || modelInfo.vision){"当前模型未开启视觉，请在模型设置开启或切换模型"}
        val phoneModel = PhoneModelPrefs(context)
        val executor = phoneModel.executor()?.takeIf { ref ->
            providers.value.any { provider -> provider.enabled && provider.id == ref.providerId && provider.models.any { it.id == ref.modelId } }
        }
        val optionBody=JSONObject().put("sessionId",sessionId).put("tier",effective.tier.key).put("planMode",effective.planMode).put("mode",effective.presetId).put("model",model.modelId)
            .put("phoneAdapter",phoneModel.mode().key)
            .put("phoneExecutorProvider",executor?.providerId.orEmpty()).put("phoneExecutorModel",executor?.modelId.orEmpty())
            .put("reasoning",effective.effort.key).put("nativeReasoning",modelInfo.reasoning).put("wireEffort",wire ?: JSONObject.NULL).put("preferences", JSONArray(localPreferences)).put("ultraConcurrency",ultra.concurrency).put("ultraFloor",ultra.floor.key)
        squadStep(SquadDispatchStep.Isolation,"内核未确认本轮的会话权限和设置，未发送。",group=!allowRecovery){
            client.mobile("control",JSONObject().put("action","session-options").put("request",optionBody),timeoutSeconds=localDeadline)
        }
        // The kernel now holds this turn's tier; keep the local row in step so system-shell callbacks agree with it.
        if(sessionRows.value.firstOrNull{it.id==sessionId}?.tier!=effective.tier)syncLocalTier(sessionId,effective.tier)
        // A relay model whose hosted search was detected on Responses is served by its "<id>--responses" route (plugins/android-api/routes.ts).
        val route=if(provider.protocol==ProviderProtocol.OpenAICompatible&&provider.id!="openai-codex"&&modelInfo.webSearchMode!="off"&&modelInfo.webSearchMethod.startsWith("responses:"))provider.id+"--responses" else model.providerId
        val selection=JSONObject().put("sessionId",sessionId).put("provider",route).put("model",model.modelId)
        // dsh exposes no reasoning capability for a non-reasoning model; even
        // sending "off" then causes session/model-unavailable before any HTTP call.
        if(studioOpts!=null){if(wire!=null)selection.put("reasoningEffort",wire)}
        else if (squadReasoning != null) squadReasoning.applyTo(selection)
        else if(providerRows.value.firstOrNull{it.id==model.providerId}?.models?.firstOrNull{it.id==model.modelId}?.reasoning==true)
            selection.put("reasoningEffort",wire ?: "off")
        squadStep(SquadDispatchStep.ModelSelection,"内核未能选中该成员的模型。请检查该成员的模型和登录。",group=!allowRecovery){
            selectModelOrExplain(client,selection,provider,modelInfo,localDeadline)
        }
        val content=promptContent(client,sessionId,text,attachments)
        if(squadImages.isNotEmpty()) {
            check(preserveProviderSettings && backgroundRequest!=null && modelInfo.vision &&
                squadImages.size <= app.hoshino.harness.squad.SQUAD_MAX_FILES)
            val blocks=squadStep(SquadDispatchStep.Attachment,"本地图片无法读取或编码，未发送。"){
                withContext(Dispatchers.IO){
                    val storage=app.hoshino.harness.squad.squadStorage(context)
                    val media=AppMedia(context)
                    squadImages.map{ storage.selectedImageBlock(it,media,vault.redact(it.name)) }
                }
            }
            blocks.forEach{content.put(it)}
        }
        if(allowRecovery)metadata.edit().putBoolean("pending:$sessionId",true).apply()
        try {
            squadStep(SquadDispatchStep.Submit,"没有收到内核受理确认；不会自动再发。",group=!allowRecovery){
                beforeSubmit?.invoke()
                client.rpc("session/prompt",JSONObject().put("sessionId",sessionId)
                    .put("requestId",backgroundRequest ?: pendingRequestIds[sessionId] ?: UUID.randomUUID().toString())
                    .put("mode","queue").put("content",content),timeoutSeconds=if(allowRecovery)0 else 12)
            }
        }catch(failure:Exception){metadata.edit().remove("pending:$sessionId").apply();throw failure}
    }
    /**
     * m3.5-beta.3: `session/selectModel` answers session/model-unavailable when the kernel has no usable route for the model
     * (see [ModelUnavailable]). The kernel's provider set can lag behind the app's (a refused reload, a capability update
     * stored after the last reload), so reload it once and ask again; a second refusal becomes a Chinese explanation.
     */
    internal suspend fun bindStudioSession(sid:String,id:String) {
        val row=control("custom-ai",JSONObject().put("op","bind").put("id",id).put("sessionId",sid))
        check(row.optJSONObject("profile")?.optString("id")==id){"当前智能体不可用"}
        metadata.edit().putString("studio-profile:$sid",id).apply()
    }

    internal suspend fun sendWithStudioMention(sid:String,id:String,text:String,attachments:List<Attachment>,options:TurnOptions) {
        check(connection.value==ConnectionState.Connected && currentTurn[sid]==null){"本轮结束并连接内核后才能切换智能体"}
        val binding=control("custom-ai",JSONObject().put("op","bind").put("id",id).put("sessionId",sid).put("once",true))
        val profile=binding.getJSONObject("profile")
        var submitted=false
        try {sendOnce(sid,text,attachments,options,transientStudio=profile,beforeSubmit={submitted=true})}
        catch(e:Exception){
            // A timeout after submission has indeterminate acceptance. The plugin releases one-turn policy on turn/end.
            val token=binding.optString("bindingToken");if(!submitted && token.isNotBlank() && currentTurn[sid]==null) runCatching{control("custom-ai",JSONObject().put("op","cancel_once").put("sessionId",sid).put("bindingToken",token))}
            throw e
        }
    }
    internal suspend fun submitStudioTrial(sid:String, draft:JSONObject, input:String):JSONObject {
        val bound=control("custom-ai",JSONObject().put("op","bind_trial").put("sessionId",sid).put("profile",draft))
        val profile=bound.getJSONObject("profile")
        val route=StudioRoute.from(profile,providers.value,null)
        check(bound.optBoolean("trial") && bound.optInt("hiddenTools",-1)>=0){"内核未确认试跑隔离，本次未发送"}
        sendOnce(sid,input,emptyList(),TurnOptions("chat",PermissionTier.ReadOnly,route.ref,route.local,false),
            backgroundRequest=UUID.randomUUID().toString(),preserveProviderSettings=true,allowRecovery=false,transientStudio=profile)
        return JSONObject().put("providerId",route.ref.providerId).put("modelId",route.ref.modelId).put("protocol",route.protocol)
            .put("effort",route.local.key).put("wireEffort",route.wire?:JSONObject.NULL)
            .put("toolsHidden",bound.opt("hiddenTools")?:JSONObject.NULL).put("estimatedTokens",bound.opt("tokens")?:JSONObject.NULL)
            .put("outputCap",profile.opt("outputCap")?:JSONObject.NULL)
    }
    /** Safe actions have explicit schemas. Never pass through arbitrary tool arguments, files, shell or endpoints. */
    internal suspend fun runLiveStatus(sid:String, payload:JSONObject):String {
        val tool=payload.getString("tool")
        val profile=if(tool=="audio_master_switch_profile")payload.optString("profile").also{require(it in setOf("flat","quiet","soft"))} else null
        val safeTool=when(tool){"phone_status"->"phone_device_status";"audio_master_status","audio_master_switch_profile"->tool;else->error("卡片不允许执行这个工具")}
        val label=when(tool){"phone_status"->"查看手机连接状态";"audio_master_status"->"查看调音大师状态";else->"保存调音预设 $profile；若已启用当前音效，将同步应用。不改变系统音量。"}
        val request=JSONObject().put("sessionId",sid).put("tool",safeTool)
        suspend fun authorize(){
            check(connection.value==ConnectionState.Connected && sid==activeSession && !metadata.getBoolean("squad:$sid",false) && unlockedForApproval(context)){"请在解锁的原会话内操作"}
            check(app.hoshino.harness.phone.IrreversibleDetector.matchName(label)==null)
            check(control("studio-card-permission",request).optBoolean("allowed")){"当前智能体、工具权限或会话模式不允许"}
        }
        authorize()
        val tuning=if(profile!=null)app.hoshino.harness.audio.TuningMaster.of(context)else null
        val prepared=if(tuning!=null)withContext(Dispatchers.Main){tuning.prepare(JSONObject().put("action","preset").put("profile",profile))}else null
        val args=if(prepared!=null)JSONObject().put("profile",profile).put("anchors",prepared.curve.json())else JSONObject()
        val approval=requestApproval(JSONObject().put("sessionId",sid).put("tool",tool).put("command",label).put("arguments",args),true,"微工具执行确认")
        check(approval.optBoolean("approved")){"未执行：没有本次操作的确认"}
        authorize()
        val result=when(tool){
            "phone_status"->app.hoshino.harness.phone.PhoneController.of(context).handle(JSONObject().put("action","status").put("sessionId",sid))
            "audio_master_status"->withContext(Dispatchers.Main){app.hoshino.harness.audio.TuningMaster.of(context).result()}
            "audio_master_switch_profile"->withContext(Dispatchers.Main){checkNotNull(tuning).apply(checkNotNull(prepared))}
            else->error("未授权")
        }
        return vault.redact(result.toString()).take(1200)
    }
    private suspend fun selectModelOrExplain(client:dev.hoshino.bridge.SessionClient,selection:JSONObject,provider:Provider,modelInfo:ModelInfo,timeoutSeconds:Long=0){
        val first=try{client.rpc("session/selectModel",selection,timeoutSeconds);return}catch(failure:dev.hoshino.bridge.KernelRpcException){if(failure.code!=ModelUnavailable.CODE)throw failure;failure}
        val second=try{runCatching{client.reloadProviders(timeoutSeconds)};client.rpc("session/selectModel",selection,timeoutSeconds);return}catch(failure:dev.hoshino.bridge.KernelRpcException){if(failure.code!=ModelUnavailable.CODE)throw failure;failure}
        val codex=provider.id=="openai-codex"
        val stored=vault.list().firstOrNull{it.id==provider.id}
        val facts=ModelUnavailable.Facts(modelName=modelInfo.displayName.ifBlank{modelInfo.id},providerName=provider.name.ifBlank{provider.id},providerEnabled=provider.enabled,
            hasKey=stored?.let{vault.hasSecret(it.credentialRef)}?:false,chatGpt=codex,chatGptSignedIn=chatGptAuth.state.value.signedIn,
            proxySet=runCatching{dev.hoshino.bridge.KernelNetwork.kernelProxyEnvironment(context).isNotEmpty()}.getOrDefault(false))
        throw dev.hoshino.bridge.KernelRpcException(second.code,ModelUnavailable.message(vault.redact(second.message ?: first.message.orEmpty()),facts))
    }
    private fun persistCache(){runCatching{val keep=preferredSessionId?:activeSession;nativeCache.save(sessionRows.value,cachedRecords.filterKeys{it==keep},vault::redact)}}
    fun restoreVisibleCache(){runBlocking{withTimeout(2000){eventBus.subscriptionCount.first{it>0}};for((id,records)in cachedRecords.toMap()){for(event in records)runCatching{durable(id,event,true)};publishDeliveries(id)}}}
    fun hasWaitingMessages()=outbox.list().isNotEmpty()
    fun cancelWaiting(id:String){if(id.startsWith("waiting:"))outbox.remove(id)}
    fun restoreWaitingMessages(){for(p in outbox.list())Hoshino.store.enqueue(p.sessionId,QueuedMessage(p.id,p.text,p.attachments))}
    private suspend fun flushOutbox(){
        if(!draining.compareAndSet(false,true))return
        try{val pending=outbox.list();if(pending.isEmpty())return;val existing=api().rpc("session/list",JSONObject()).getJSONArray("items").rows().map{it.getString("sessionId")}.toMutableSet();for(p in pending){
            try{
                if(p.sessionId !in existing){api().rpc("session/create",JSONObject().put("sessionId",p.sessionId).put("cwd",p.cwd));existing.add(p.sessionId);metadata.edit().remove("local:${p.sessionId}").apply()}
                api().follow(p.sessionId);pendingRequestIds[p.sessionId]=p.id;send(p.sessionId,p.text,p.attachments,p.options);outbox.remove(p.id);Hoshino.store.removeQueued(p.sessionId,p.id)
            }catch(failure:Exception){publish(HarnessEvent.Notice(p.sessionId,"waiting-error:${p.id}","等待内核消息仍已保留："+describeFailure(failure)))}finally{pendingRequestIds.remove(p.sessionId)}
        }}finally{draining.set(false)}
    }
    private suspend fun promptContent(client: dev.hoshino.bridge.SessionClient, sessionId: String,
                                      text: String, attachments: List<Attachment>): JSONArray {
        val content = JSONArray().put(JSONObject().put("type","text").put("text",text))
        if (attachments.isEmpty()) return content
        val media = AppMedia(context)
        val documents = LocalDocumentRefs(context)
        val budget = DocumentReferencePrompt.perFileExcerptBudget(attachments.count {
            it.id.startsWith(LocalDocumentRefs.PREFIX) || it.kind == AttachmentKind.WorkspaceFile
        })
        for (attachment in attachments) {
            when {
                attachment.kind == AttachmentKind.File && attachment.id.startsWith(LocalDocumentRefs.PREFIX) -> {
                    val key = attachment.id.removePrefix(LocalDocumentRefs.PREFIX)
                    val ref = documents.lookup(key) ?: throw DocumentReferenceUnavailable(attachment.name)
                    val excerpt = try { documents.read(ref) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { throw DocumentReferenceUnavailable(ref.name) }
                    content.put(DocumentReferencePrompt.local(ref.copy(name=vault.redact(ref.name)), excerpt, budget))
                }
                attachment.kind == AttachmentKind.WorkspaceFile -> {
                    val block = withContext(Dispatchers.IO) {
                        val original = files.resolve(attachment.name)
                        if (!original.isFile || !original.canRead()) throw DocumentReferenceUnavailable(attachment.name)
                        DocumentReferencePrompt.workspace(files.publicPath(original), vault.redact(original.name),
                            original.length(), app.hoshino.harness.squad.readSquadDocument(original,original.name), budget)
                    }
                    content.put(block)
                }
                attachment.kind == AttachmentKind.Image || attachment.kind == AttachmentKind.Camera -> {
                    val file = media.keepOriginal(sessionId,attachment)
                    content.put(media.imageBlock(file,attachment.name))
                }
                else -> {
                    // Older callers can still supply an already-imported legacy attachment.
                    val file = media.keepOriginal(sessionId,attachment)
                    content.put(JSONObject().put("type","file").put("receiptId",client.uploadFile(sessionId,file,attachment.name)))
                }
            }
        }
        return content
    }
    override suspend fun steer(sessionId: String,text: String)=steer(sessionId,text,emptyList())
    /**
     * 插话：dsh 原生 `session/prompt mode=steer`，消息进 inbox 的 next-step，在下一次模型请求前被当前任务认领，不另开任务。
     * 气泡与「已收到 → 已加入当前任务」的状态都从持久化的 inbox 事件推出（见 [SteerTracker]），重放后一致。
     */
    override suspend fun steer(sessionId: String,text: String,attachments:List<Attachment>) {
        val client=api();activeSession=sessionId
        client.rpc("session/prompt",JSONObject().put("sessionId",sessionId).put("requestId",UUID.randomUUID().toString()).put("mode","steer").put("content",promptContent(client,sessionId,text,attachments)))
    }
    /**
     * 撤回插话（m2.10 T1，对照 Mika 0.1.27 9bd29de）：dsh 原生 `session/updateQueue {action:{kind:"remove"}}`。
     * 内核串行处理 inbox：模型先取走则返回 `session/queue-item-not-found`，撤回与取走只有一个成功。
     * 先记下意图再发请求，移除事件即使先于响应到达也记为「已撤回」。
     */
    override suspend fun withdrawSteer(sessionId: String,itemId: String):SteerWithdrawal {
        val messageId=SteerTracker.messageIdOf(itemId)?:return SteerWithdrawal.NotWithdrawable
        val tracker=steerTrackers[sessionId]?:return SteerWithdrawal.NotWithdrawable
        if(!tracker.beginWithdraw(messageId))return if(tracker.states[messageId]==SteerState.Joined)SteerWithdrawal.AlreadyTaken else SteerWithdrawal.NotWithdrawable
        rememberWithdrawn(sessionId,messageId,true)
        return try {
            api().rpc("session/updateQueue",JSONObject().put("sessionId",sessionId).put("itemId",messageId).put("action",JSONObject().put("kind","remove")))
            SteerWithdrawal.Withdrawn
        } catch(cancelled:kotlinx.coroutines.CancellationException){tracker.withdrawFailed(messageId);if(tracker.states[messageId]!=SteerState.Withdrawn)rememberWithdrawn(sessionId,messageId,false);throw cancelled}
        catch(failure:Exception){
            tracker.withdrawFailed(messageId)
            if(tracker.states[messageId]==SteerState.Withdrawn)return SteerWithdrawal.Withdrawn
            rememberWithdrawn(sessionId,messageId,false)
            if((failure as? dev.hoshino.bridge.KernelRpcException)?.code=="session/queue-item-not-found")SteerWithdrawal.AlreadyTaken else SteerWithdrawal.Failed(describeFailure(failure))
        }
    }
    private suspend fun resumeInterrupted(){
        if(M2SafeMode.enabled(context))return
        val client=api()
        val live=client.rpc("session/list",JSONObject()).getJSONArray("items").rows().associateBy{it.optString("sessionId")}
        val oldSquads=withContext(Dispatchers.IO){
            runCatching{
                app.hoshino.harness.squad.SquadStore(java.io.File(context.filesDir,"squad-studio-v1.json")).read()
                    .flatMap{it.members}.mapNotNull{it.session}.toSet()
            }.getOrNull()
        }
        for(row in sessionRows.value){
            val id=row.id
            // Never infer ownership from a user-editable direct chat title.
            val group=metadata.getBoolean("squad:$id",false) || id in oldSquads.orEmpty()
            if(group){
                metadata.edit().putBoolean("squad:$id",true).remove("pending:$id").apply()
                continue
            }
            // A legacy-looking ambiguous name is a reason not to automatically retry; it is not a group marker.
            if(row.title.startsWith("群聊 · "))continue
            // If old room metadata is corrupt, don't guess at ownership while recovering a queued prompt.
            if(automaticRecoveryAllowed(group,oldSquads!=null,metadata.getBoolean("pending:$id",false),live[id]?.optBoolean("running")==true)){
                client.rpc("session/prompt",JSONObject().put("sessionId",id).put("requestId",UUID.randomUUID().toString())
                    .put("mode","queue").put("content",JSONArray().put(JSONObject().put("type","text").put("text",
                        "Resume the interrupted user task from the persisted session log and last completed step. Inspect actual files before repeating any side effect. Do not duplicate completed actions."))))
            }
        }
    }

    override suspend fun compact(sessionId: String) { publish(compactSession(sessionId)) }
    /**
     * 停止：立即取消本轮（dsh `session/cancel`），还没被认领的插话随之作废（官方 `session/updateQueue remove`），
     * 然后由插件补一段「停止后的交代」写进 inbox（下一轮「继续」能读到），界面从持久化事件画出来。
     */
    // ---------------- m3.4 稳定性：消息截断（删除/撤回/编辑/重试）与本机诊断
    private val attemptText=java.util.concurrent.ConcurrentHashMap<String,String>()
    private val hiddenCache=java.util.concurrent.ConcurrentHashMap<String,HiddenRanges>()
    private fun hiddenOf(sid:String):HiddenRanges=hiddenCache.getOrPut(sid){HiddenRanges.parse(metadata.getString("hidden:$sid",null))}
    private fun attemptTextOf(data:JSONObject):String{
        val out=StringBuilder()
        for(record in data.optJSONArray("stream")?.rows().orEmpty()){
            val chunk=record.optJSONObject("chunk")?:record
            if(chunk.optString("type")=="text-delta")out.append(chunk.optString("text"))
        }
        return out.toString()
    }
    override suspend fun truncateHistory(sessionId:String,fromSeq:Int,toSeq:Int?,discardItemIds:List<String>){
        val r=api().mobile("stability",JSONObject().put("action","cut").put("sessionId",sessionId).put("fromSeq",fromSeq).apply{if(toSeq!=null)put("toSeq",toSeq)})
        r.optString("error").takeIf{it.isNotBlank()}?.let{throw IllegalStateException(it)}
        val end=r.optInt("toSeq",toSeq?:fromSeq)
        val next=hiddenOf(sessionId).plus(fromSeq,maxOf(end,fromSeq+1))
        hiddenCache[sessionId]=next
        metadata.edit().putString("hidden:$sessionId",next.serialize()).apply()
        for(id in discardItemIds)publish(HarnessEvent.ItemDiscarded(sessionId,id))
    }
    override suspend fun modelHealth(provider: String): JSONObject =
        api().mobile("stability", JSONObject().put("action", "model_health").put("provider", provider))
    override suspend fun stabilityDiagnostics():String=api().mobile("stability",JSONObject().put("action","diagnose")).optString("text")
    override suspend fun stabilityControl(request:JSONObject):JSONObject=api().mobile("stability",request)
    /** M3.5 beta.2：外部执行器设置页（status / enable / configure / test / download）。 */
    suspend fun executorControl(request:JSONObject):JSONObject=api().mobile("executor",request)
    override suspend fun stop(sessionId: String) {
        phoneControl.stop(sessionId, "用户停止")
        liveCardCalls.forget(sessionId)
        M2Notifications.ledger.revokeSession(sessionId)
        // live 归事件协程所有；这里只读一次快照，读失败就不带草稿。
        val draft=runCatching{live[sessionId]?.text?.toString()}.getOrNull().orEmpty()
        api().rpc("session/cancel",JSONObject().put("sessionId",sessionId))
        for(item in steerTrackers[sessionId]?.unconsumed().orEmpty())runCatching{api().rpc("session/updateQueue",JSONObject().put("sessionId",sessionId).put("itemId",item).put("action",JSONObject().put("kind","remove")))}
        scope.launch {
            Steering.summarizing(sessionId,true)
            try{m2Control("stop-summary",JSONObject().put("sessionId",sessionId).put("draft",vault.redact(draft).take(8000)))}
            catch(failure:Exception){runtime.diagnostic("stop-summary: ${failure.javaClass.simpleName}")}
            finally{Steering.summarizing(sessionId,false)}
        }
    }

    // ---------------------------------------------------------------- 会话管理（M2.7）
    private fun readPins():Map<String,Long> = metadata.all.mapNotNull{(key,value)->if(key.startsWith("pinned-at:")&&value is Long)key.removePrefix("pinned-at:") to value else null}.toMap()
    private fun savePin(sessionId:String,pinned:Boolean){
        if(pinned)metadata.edit().putLong("pinned-at:$sessionId",System.currentTimeMillis()).apply() else metadata.edit().remove("pinned-at:$sessionId").apply()
        pinRows.value=readPins()
    }
    override suspend fun setPinned(sessionId:String,pinned:Boolean){
        require(!pinned||sessionRows.value.firstOrNull{it.id==sessionId}?.archived!=true){"已归档的会话不能置顶，请先取消归档"}
        savePin(sessionId,pinned)
        // 同步到 dsh 工作区置顶（电脑端可见）；只存在于本机或内核未连接时只保留本地记录。
        if(runtime.state.value.phase=="已连接")runCatching{api().rpc(if(pinned)"workspace/pinSession" else "workspace/unpinSession",JSONObject().put("sessionId",sessionId))}
    }
    override suspend fun deleteSession(sessionId:String)=deleteSessions(listOf(sessionId))
    /**
     * 删除会话。dsh 没有删除接口，也不改它的源码：
     * 1) 立刻隐藏（墓碑）、停止、归档、取消订阅，清除插件侧（审批覆盖、会话提示词、策略选项、定时任务）与 Android 侧（交付记录、附件原件、缓存、元数据、等待消息）的数据；
     * 2) dsh 的会话 JSONL 目录在内核不运行时删除（[SessionPurge]，下一次启动内核前；内核本来就没运行时当场删）。
     */
    override suspend fun deleteSessions(sessionIds:List<String>){
        val targets=sessionIds.distinct().filter{it.matches(Regex("[A-Za-z0-9_-]{1,150}"))}
        if(targets.isEmpty())return
        targets.forEach{liveCardCalls.forget(it)}
        purge.mark(targets);deletedIds.value=deletedIds.value+targets
        for((approval,owner) in approvalOwners)if(owner in targets)approvals[approval]?.complete(ApprovalDecision.Deny)
        if(runtime.state.value.phase=="已连接"){
            val client=api()
            for(id in targets){
                if(sessionRows.value.firstOrNull{it.id==id}?.running==true)runCatching{client.rpc("session/cancel",JSONObject().put("sessionId",id))}
                runCatching{client.cancelStream("session:$id")}
                runCatching{client.rpc("workspace/archiveSession",JSONObject().put("sessionId",id).put("stopActivity",true))}
            }
        }
        queueForget(targets);flushForgetQueue()
        withContext(Dispatchers.IO){
            for(p in outbox.list())if(p.sessionId in targets)outbox.remove(p.id)
            m2.forgetSessions(targets.toSet())
            for(id in targets)java.io.File(context.filesDir,"attachments/$id").deleteRecursively()
        }
        val edit=metadata.edit()
        for(id in targets)for(prefix in listOf("workspace:","preset:","tier:","archived:","local:","pending:","squad:","session-provider:","pinned-at:","withdrawn:"))edit.remove(prefix+id)
        if(preferredSessionId in targets)edit.remove("last-active-session")
        edit.apply()
        for(id in targets){withContext(Dispatchers.IO){LiveSurfaceStore.clearSession(context,id)}; metadata.edit().remove("studio-profile:$id").apply();cachedRecords.remove(id);steerTrackers.remove(id);capacities.remove(id);restartAfter.remove(id);released.remove(id);currentTurn.remove(id);callTurn.keys.removeIf{it.startsWith("$id:")}}
        // seen/live/calls/tokenTurns 只在事件协程里读写（M2.7 perf 约定），交给 housekeeping 清理。
        housekeeping.add{for(id in targets)forgetSession(id)}
        if(activeSession in targets)activeSession=""
        terminalRows.update{rows->rows.filterNot{row->targets.any{row.id=="agent:$it"}}}
        pinRows.value=readPins()
        sessionRows.update{rows->rows.filterNot{it.id in targets}}
        approvalStates.update{it-targets.toSet()}
        persistCache()
        // 内核没在运行（未连接/崩溃，且没有残留进程）时可以马上删除持久化文件。
        if(runtime.state.value.phase in setOf("未连接","崩溃"))withContext(Dispatchers.IO){purgeDeleted()}
    }
    /** 插件侧清理在内核未连接时排队，连上后补做（审批覆盖、会话提示词、定时任务）。 */
    private fun queueForget(ids:List<String>){metadata.edit().putStringSet("forget-queue",(metadata.getStringSet("forget-queue",emptySet()).orEmpty()+ids).toSet()).apply()}
    private fun flushForgetQueue(){
        val queued=metadata.getStringSet("forget-queue",emptySet()).orEmpty().toList();if(queued.isEmpty()||runtime.state.value.phase!="已连接")return
        scope.launch{runCatching{m2Control("sessions-forget",JSONObject().put("ids",JSONArray(queued)))}.onSuccess{val left=metadata.getStringSet("forget-queue",emptySet()).orEmpty()-queued.toSet();metadata.edit().putStringSet("forget-queue",left).apply()}}
    }
    override suspend fun exportSession(sessionId:String):String=exportSessionFile(sessionId,SessionExportFormat.Markdown).displayPath
    /** 导出：插件读 dsh 会话日志写成 Markdown/JSON，这里去掉已知密钥后存到「下载/Hoshino」，并留一份缓存副本供分享。 */
    override suspend fun exportSessionFile(sessionId:String,format:SessionExportFormat):ExportedSession{
        val replay=format==SessionExportFormat.Replay
        val result=m2Control("session-export",JSONObject().put("sessionId",sessionId).put("format",if(replay)"json" else format.key))
        val rel=result.getString("file");require(SessionExportPaths.safeRelative(rel)){"导出文件路径无效"}
        val ext=when(format){SessionExportFormat.Json->"json";SessionExportFormat.Replay->"html";else->"md"}
        val name=SessionExportPaths.safeName(result.optString("name").let{if(replay)it.replace(Regex("\\.json$"),".html") else it},"session-${sessionId.take(8)}.$ext")
        return withContext(Dispatchers.IO){
            val source=java.io.File(context.filesDir,"hoshino/$rel")
            val dir=java.io.File(context.cacheDir,"share/exports").apply{mkdirs()}
            dir.listFiles()?.sortedByDescending{it.lastModified()}?.drop(10)?.forEach{it.delete()}
            val copy=java.io.File(dir,name)
            try{
                if(replay){
                    // 先按行去密钥（与 JSON 导出同一套 redact），再在本机转成回放网页。
                    val redacted=source.bufferedReader().use{input->input.lineSequence().joinToString("\n"){vault.redact(it)}}
                    copy.writeText(SessionReplay.html(redacted))
                } else source.bufferedReader().use{input->copy.bufferedWriter().use{out->input.lineSequence().forEach{line->out.write(vault.redact(line));out.write("\n")}}}
            }finally{source.delete()}
            m2.save(copy,name)
            ExportedSession(name,"下载/Hoshino/$name",copy,format)
        }
    }
    override suspend fun approvalState(sessionId:String?):ApprovalState{
        val state=parseApproval(m2Control("approval-state",JSONObject().put("sessionId",sessionId.orEmpty())))
        if(sessionId!=null)approvalStates.update{it+(sessionId to state)}
        return state
    }
    override suspend fun setApprovalMode(sessionId:String?,mode:ApprovalMode,scope:ApprovalScope):ApprovalState{
        val request=JSONObject().put("sessionId",sessionId.orEmpty()).put("mode",mode.key).put("scope",scope.key)
        val state=parseApproval(m2Control("approval-mode",request))
        if(sessionId!=null){
            approvalStates.update{it+(sessionId to state)}
            // Ordinary requests follow a mode change; changing the generic mode must not authorize a pending native audio change.
        }
        if(scope==ApprovalScope.Default)approvalStates.update{states->states.mapValues{(_,old)->if(old.sessionMode==null)old.copy(defaultMode=state.defaultMode,effective=state.defaultMode) else old.copy(defaultMode=state.defaultMode)}}
        return state
    }
    private fun parseApproval(value:JSONObject):ApprovalState{
        val default=ApprovalMode.of(value.optString("defaultMode"))?:ApprovalMode.Default
        val session=if(value.isNull("sessionMode"))null else ApprovalMode.of(value.optString("sessionMode"))
        return ApprovalState(default,session,ApprovalMode.of(value.optString("effective"))?:session?:default)
    }
    private fun readProviders(): List<Provider> = vault.list().map { p ->
        val m=p.metadata;val configured=m.optJSONArray("models")?.rows()?.associateBy { it.getString("id") }.orEmpty()
        Provider(p.id,m.optString("name",p.id),m.optString("catalogId",p.id),storedProviderProtocol(p.type),p.baseURL,if(vault.hasSecret(p.credentialRef)||p.type=="openai-codex"&&chatGptAuth.state.value.signedIn)"••••••••" else "",m.optJSONArray("headerRefs")?.rows()?.map { it.getString("name") to "••••••••" }.orEmpty(),m.optBoolean("enabled",true),p.models.map { id -> val d=configured[id];ModelInfo(id,d?.optString("displayName",id) ?: id,d?.optInt("contextLength",128000) ?: 128000,d?.optInt("maxOutput",0) ?: 0,d?.optBoolean("vision",inferredModelVision(id)) ?: inferredModelVision(id),d?.optBoolean("reasoning",d.optJSONArray("reasoningLevels")?.let { it.length()>0 } ?: inferredModelReasoning(p.type,id)) ?: inferredModelReasoning(p.type,id),runCatching { ReasoningEffort.valueOf(d?.optString("defaultEffort") ?: if(p.type=="anthropic")"Medium" else "Off") }.getOrDefault(ReasoningEffort.Off),d?.optString("webSearchMode","auto")?.ifBlank{"auto"} ?: "auto",d?.optString("webSearchMethod","").orEmpty(),d?.optJSONArray("reasoningLevels")?.let{a->(0 until a.length()).map{a.optString(it)}.filter{it.isNotBlank()}}.orEmpty(),reasoningAuto=d?.has("reasoning")!=true,visionAuto=d?.has("vision")!=true) })
    }
    private fun priorModel(prior: StoredProvider?, id: String) = prior?.metadata?.optJSONArray("models")?.rows()?.firstOrNull { it.optString("id")==id }
    private fun chatGptOfflineModels()=JSONArray(context.assets.open("codex-models.json").bufferedReader().use{it.readText()})
    /** The Sign-in-with-ChatGPT provider: standard Responses at api.openai.com/v1 (Mika's route); models from the plan's list when known. */
    private fun saveChatGptProvider(enabled:Boolean,models:JSONArray?=null){
        val stored=vault.list().firstOrNull{it.id=="openai-codex"}
        val rows=models ?: stored?.takeIf{it.baseURL==chatGptAuth.endpoints.apiBase}?.metadata?.optJSONArray("models")?.takeIf{it.length()>0} ?: chatGptOfflineModels()
        val previous=stored?.metadata?.optJSONArray("models")?.rows()?.associateBy{it.optString("id")}.orEmpty()
        // Keep the user's per-model hosted-search override across model list refreshes.
        for(row in rows.rows())previous[row.optString("id")]?.let{old->row.put("webSearchMode",old.optString("webSearchMode","auto"))}
        val metadata=JSONObject().put("name","ChatGPT").put("catalogId","openai-codex").put("enabled",enabled).put("models",rows)
        vault.save(StoredProvider("openai-codex","openai-codex",chatGptAuth.endpoints.apiBase,rows.rows().map{it.getString("id")},metadata),"")
    }
    suspend fun setChatGptEnabled(enabled:Boolean){
        saveChatGptProvider(enabled)
        providerRows.value=readProviders();if(runtime.state.value.phase=="已连接")api().reloadProviders()
    }
    /** Refresh just the account's catalog; no inference and no change to model routing. */
    suspend fun refreshChatGptModels(): Boolean {
        val stored=vault.list().firstOrNull{it.id=="openai-codex" && it.metadata.optBoolean("enabled",true)} ?: return false
        val listed=try { chatGptAuth.listModels() }
            catch(cancelled: CancellationException) { throw cancelled }
            catch(_: Exception) { return false }
        val merged=dev.hoshino.bridge.chatgpt.ChatGptModels.merge(listed,chatGptOfflineModels())
        if(merged.length()==0)return false
        val current=vault.list().firstOrNull{it.id==stored.id && it.baseURL==stored.baseURL &&
            it.metadata.optBoolean("enabled",true)} ?: return false
        if(!chatGptAuth.state.value.signedIn)return false
        saveChatGptProvider(current.metadata.optBoolean("enabled",true),merged)
        providerRows.value=readProviders();if(runtime.state.value.phase=="已连接")runCatching{api().reloadProviders()}
        return true
    }
    fun beginChatGptLogin(openBrowser:(String)->Unit)=chatGptAuth.beginLogin(openBrowser){refreshChatGptModels()}
    override suspend fun upsertProvider(provider: Provider) {
        if(provider.id=="openai-codex") {
            val stored=vault.list().firstOrNull{it.id==provider.id}?:error("请通过 ChatGPT 入口启用")
            val metadata=JSONObject(stored.metadata.toString()).put("enabled",provider.enabled)
            // Only the per-model hosted-search override is editable here; the model list comes from the plan.
            val modes=provider.models.associate{it.id to it.webSearchMode}
            metadata.optJSONArray("models")?.rows()?.forEach{row->modes[row.optString("id")]?.let{row.put("webSearchMode",it)}}
            vault.save(stored.copy(metadata=metadata),"");providerRows.value=readProviders();if(runtime.state.value.phase=="已连接")api().reloadProviders();return
        }

        if (provider.protocol==ProviderProtocol.GeminiNative) {
            require(provider.id == dev.hoshino.bridge.GEMINI_ROUTE_ID) { "请通过 Google Gemini（原生）入口添加供应商" }
            dev.hoshino.bridge.providerBaseURL(provider.protocol.storedType(),provider.baseUrl)
            require(provider.models.isNotEmpty() && provider.models.all { dev.hoshino.bridge.isGeminiModelId(it.id) }) { "Gemini 模型请填写模型名称，不加 models/ 前缀" }
        }
        val id=provider.id.takeIf { it.matches(Regex("[a-z][a-z0-9-]*")) } ?: "p-"+provider.id.lowercase().replace(Regex("[^a-z0-9-]"),"-")
        val prior=vault.list().firstOrNull { it.id==id };val oldRefs=prior?.metadata?.optJSONArray("headerRefs")?.rows().orEmpty()
        val oldValues=oldRefs.associate { it.getString("name") to vault.resolve(it.getString("ref")) }
        val headers=JSONArray(provider.headers.mapIndexed { i,pair -> val ref="HEADER_"+id.uppercase().replace('-','_')+"_$i";if(pair.second!="••••••••")vault.putSecret(ref,pair.second) else oldValues[pair.first]?.let { vault.putSecret(ref,it) };JSONObject().put("name",pair.first).put("ref",ref) })
        val metadata=JSONObject().put("name",provider.name).put("catalogId",provider.catalogId).put("enabled",provider.enabled).put("headerRefs",headers).put("models",JSONArray(provider.models.map { m -> JSONObject().put("id",m.id).put("displayName",m.displayName).put("contextLength",m.contextLength).put("maxOutput",m.maxOutput).apply { if (!m.visionAuto) put("vision",m.vision) }.apply { if (!m.reasoningAuto) put("reasoning",m.reasoning) }.put("defaultEffort",m.defaultEffort.name).put("webSearchMode",m.webSearchMode).put("webSearchMethod",m.webSearchMethod).apply{if(m.reasoningLevels.isNotEmpty() || priorModel(prior,m.id)?.has("reasoningLevels")==true) put("reasoningLevels", JSONArray(m.reasoningLevels))} }))
        vault.save(StoredProvider(id,provider.protocol.storedType(),provider.baseUrl,provider.models.map { it.id },metadata),provider.apiKey.takeUnless { it=="••••••••" }.orEmpty())
        providerRows.value=readProviders();if(connection.value==ConnectionState.Connected)api().reloadProviders()
    }
    override suspend fun deleteProvider(providerId: String) {
        if(providerId=="openai-codex"){runCatching{chatGptAuth.signOut()};chatGptAuth.forget()}
        vault.delete(providerId);providerRows.value=readProviders()
        if(providerId==dev.hoshino.bridge.OpenRouterAccount.PROVIDER_ID)openRouterAccount.publish()
        if(connection.value==ConnectionState.Connected)api().reloadProviders()
    }
    /** People-facing reason for a failed turn. ChatGPT plan errors arrive already explained by plugins/android-api. */
    private fun failureDetail(sid:String,failure:JSONObject?):String {
        val base=providerFailureDetail(sid,failure)
        val message=failure?.optString("message").orEmpty()
        if(failure==null||!dev.hoshino.bridge.isTransportFailure(failure.optString("code"),message))return base
        val proxyActive=runCatching{dev.hoshino.bridge.KernelNetwork.kernelProxyEnvironment(context).isNotEmpty()}.getOrDefault(false)
        return base+"\n"+dev.hoshino.bridge.transportFailureHint(dev.hoshino.bridge.classifyTransportFailure(message),proxyActive)
    }
    private fun providerFailureDetail(sid:String,failure:JSONObject?):String {
        val raw=vault.redact(failure?.optString("message").orEmpty()).take(1500)
        if(metadata.getString("session-provider:$sid",null)!="openai-codex")return raw.ifBlank{"内核未返回错误详情"}
        val status=failure?.optInt("status")
        return when {
            status==401 -> "ChatGPT 登录已失效，请到设置 → 模型 → ChatGPT 重新登录"
            raw.contains("Plus 或 Pro")||raw.contains("套餐") -> raw
            status==403 -> "这个 ChatGPT 账号不能在 Hoshino 使用套餐额度（需要 ChatGPT Plus 或 Pro；免费版和 Go 不支持）"
            status==429 -> "ChatGPT 套餐额度已用完或受到限流，请稍后重试"
            failure?.optString("code").orEmpty().contains("CREDENTIAL",true)||raw.contains("api key",true) -> chatGptAuth.state.value.error ?: "ChatGPT 未登录或登录已失效，请到设置 → 模型 → ChatGPT 登录"
            else -> raw.ifBlank{"内核未返回错误详情"}
        }
    }
    override suspend fun probeWebSearch(provider: Provider, modelId: String): String {
        if(provider.id=="openai-codex")return dev.hoshino.bridge.WebSearchMethods.RESPONSES
        if(provider.protocol==ProviderProtocol.GeminiNative)return "none"
        val stored=vault.list().firstOrNull { it.id==provider.id }
        val key=if(provider.apiKey=="••••••••"||provider.apiKey.isBlank())stored?.let { vault.resolve(it.credentialRef) }.orEmpty() else provider.apiKey
        val existing=stored?.metadata?.optJSONArray("headerRefs")?.rows()?.associate { it.getString("name") to vault.resolve(it.getString("ref")).orEmpty() }.orEmpty()
        val headers=provider.headers.associate { it.first to if(it.second=="••••••••")existing[it.first].orEmpty() else it.second }
        val result=dev.hoshino.bridge.WebSearchProbe().probe(provider.protocol.storedType(),provider.baseUrl,modelId,key,headers,provider.models.map{it.id})
        val method=result.method ?: throw IllegalStateException("暂时无法判断联网搜索能力："+vault.redact(result.attempts.lastOrNull()?.let{"${it.method} · HTTP ${it.status} ${it.detail}"}.orEmpty()).take(300))
        if(stored!=null&&vault.updateModel(provider.id,modelId){it.put("webSearchMethod",method)}){providerRows.value=readProviders();if(connection.value==ConnectionState.Connected)runCatching{api().reloadProviders()}}
        return method
    }
    override suspend fun setProviderEnabled(providerId: String,enabled: Boolean) { upsertProvider(providerRows.value.first { it.id==providerId }.copy(enabled=enabled)) }
    override suspend fun setRouting(routing: ModelRouting) {
        routingRow.value=routing
        fun ref(value:ModelRef?):Any = value?.let{JSONObject().put("providerId",it.providerId).put("modelId",it.modelId)}?:JSONObject.NULL
        val saved=m2Control("config",JSONObject().put("name","routing.json"))
        saved.put("main",ref(routing.main)).put("compact",ref(routing.compact)).put("approval",ref(routing.approval)).put("vision",ref(routing.vision))
        m2Control("config",JSONObject().put("name","routing.json").put("value",saved))
    }
    suspend fun control(action:String,request:JSONObject=JSONObject()):JSONObject=api().mobile("control",JSONObject().put("action",action).put("request",request))
    suspend fun m2Control(operation:String,request:JSONObject=JSONObject()):JSONObject=control("m2",request.put("operation",operation).apply{if(!has("sessionId"))put("sessionId",activeSession)})
    override suspend fun setSessionPreset(sessionId:String,presetId:String){metadata.edit().putString("preset:$sessionId",presetId).apply();sessionRows.update{rows->rows.map{if(it.id==sessionId)it.copy(presetId=presetId)else it}}}
    override suspend fun upsertPreset(preset:AgentPreset){val current=m2Control("config",JSONObject().put("name","modes.json"));val rows=current.optJSONArray("modes")?:JSONArray();val next=JSONArray();for(i in 0 until rows.length()){val row=rows.getJSONObject(i);if(row.optString("id")!=preset.id)next.put(row)};next.put(presetRow(preset));m2Control("config",JSONObject().put("name","modes.json").put("value",JSONObject().put("modes",next)));refreshControl()}
    /**
     * m2.9: an empty tool selection is written as "no tools field" (= every tool, including ones added later such as
     * phone_*). Writing `"tools": []` used to disable every tool for an edited or copied preset. Only chat keeps [].
     */
    internal fun presetRow(preset:AgentPreset):JSONObject=PresetRows.row(preset)
    override suspend fun deletePreset(presetId:String){val current=m2Control("config",JSONObject().put("name","modes.json"));val rows=current.optJSONArray("modes")?:JSONArray();val next=JSONArray();for(i in 0 until rows.length()){val row=rows.getJSONObject(i);if(row.optString("id")!=presetId)next.put(row)};m2Control("config",JSONObject().put("name","modes.json").put("value",JSONObject().put("modes",next)));refreshControl()}
    suspend fun refreshControl() {
        val state=control("inspect");val manifest=state.optJSONObject("manifest")
        val built=manifest?.optJSONArray("plugins")?.rows().orEmpty().map{row->Plugin(row.getString("id"),row.getString("id"),row.optString("name"),"0.2.2-alpha.2",true,PluginSource.BuiltIn,PluginCategory.Tool,"Cordis · "+row.optString("source"))}
        val user=state.getJSONArray("plugins").rows().map{row->Plugin(row.getString("id"),row.getString("id"),"用户 Cordis 插件","0.1.0",row.getBoolean("enabled"),PluginSource.Local,PluginCategory.Tool,if(row.optBoolean("invalid"))"加载失败，请回滚" else "可热加载的用户工具")}
        pluginRows.value=built+user
        skillRows.value=state.getJSONArray("skills").rows().map{row->Skill(row.getString("name"),row.getString("name"),row.optString("description"),true,row.optString("source"),"")}
        inspectorRows.value=listOf(InspectorNode("dsh","Cordis","就绪",pluginRows.value.map{InspectorNode(it.id,it.pkg,if(it.enabled)"已挂载" else "已停用")}))
        val overrides=control("ui-read")
        val parsed=runCatching { check(overrides.optBoolean("valid",true));parseUiCustomization(overrides.getJSONObject("value")) }
        uiCustomization.value=parsed.getOrDefault(UiCustomization())
        uiCustomizationError.value=if(parsed.isFailure)"UI 覆盖配置无效，已恢复原始界面；可在内核设置中回滚" else overrides.optJSONObject("slotErrors")?.takeIf{it.length()>0}?.let{"部分 slot 已恢复默认组件："+it.toString().take(2000)}
        runCatching{val config=m2Control("state");presets.value=config.getJSONArray("modes").rows().map{r->AgentPreset(r.getString("id"),r.optString("name",r.getString("id")),r.optString("description"),r.getString("id") in setOf("chat","standard","plan","ask","research","review","goal","auto","orchestrator"),r.optString("systemPrompt"),r.optJSONArray("tools")?.let{a->(0 until a.length()).map{a.getString(it)}}.orEmpty(),null,if(r.optBoolean("readOnly"))PermissionTier.ReadOnly else PermissionTier.WorkspaceWrite)};val prefs=config.optJSONObject("configuration")?.optJSONObject("preferences.json");if(parsed.isSuccess&&!uiCustomization.value.raw.has("process")){uiCustomization.value=uiCustomization.value.copy(raw=JSONObject(uiCustomization.value.raw.toString()).put("process",JSONObject().put("display",prefs?.optString("process","collapsed")?:"collapsed").put("types",prefs?.optJSONObject("typeDefaults")?:JSONObject())))}}
        M2SafeMode.ready(context)
    }
    private fun parseUiCustomization(value:JSONObject):UiCustomization {
        fun scale(key:String)=if(value.has(key))value.getDouble(key).also{require(it.isFinite() && it in 0.8..1.5)}.toFloat() else null
        val accent=value.optString("accent").takeIf{it.isNotBlank()}?.also{require(it.matches(Regex("#[a-fA-F0-9]{6}")))}
        return UiCustomization(accent,scale("bodyScale"),scale("codeScale"),value.optString("tagline").takeIf{it.isNotBlank()},
            value.optJSONArray("capsules")?.rows()?.map{UiCapsule(it.getString("label"),it.getString("prompt"))},
            value.optJSONArray("commands")?.rows().orEmpty().map{UiCommand("/"+it.getString("name"),it.getString("description"),it.getString("prompt"))},
            value.optJSONArray("sidebar")?.rows().orEmpty().map{UiSidebarEntry(it.getString("route"),it.getBoolean("visible"))},value)
    }
    override suspend fun configurationSnapshots():List<String> {
        val rows=control("snapshots").getJSONArray("items");return (0 until rows.length()).map{rows.getString(it)}
    }
    override suspend fun rollbackConfiguration(snapshotId:String) {control("rollback",JSONObject().put("id",snapshotId));refreshControl()}
    override suspend fun setPluginEnabled(pluginId:String,enabled:Boolean) {require(plugins.value.none{it.id==pluginId && it.source==PluginSource.BuiltIn}){"内置依赖请通过源码组合替换"};control("enable-plugin",JSONObject().put("id",pluginId).put("enabled",enabled));refreshControl()}
    override suspend fun removePlugin(pluginId:String) {require(plugins.value.none{it.id==pluginId && it.source==PluginSource.BuiltIn});control("remove-plugin",JSONObject().put("id",pluginId));refreshControl()}
    override suspend fun installPluginFromGit(spec:String):Result<Plugin> = runCatching{val result=m2Control("install-plugin",JSONObject().put("spec",spec));check(result.optBoolean("ok")){result.optString("error","插件安装失败")+"\n"+result.optString("detail")};val id=result.getString("id");control("reload",JSONObject().put("plugin",id));refreshControl();plugins.value.first{it.id==id}}
    override suspend fun linkLocalPlugin(path:String):Result<Plugin> = installPluginFromGit(path)
    // m2.29 插件市场：索引与插件包都由 App 下载（MarketService：多源测速、断点续传、SRI 校验、禁局域网），
    // 内核只解析索引与解压安装；内核缺索引时经回调 market-index 让 App 下载，AI 工具安装经回调 market-fetch。
    val marketService by lazy { app.hoshino.harness.market.MarketService(context) }
    override suspend fun market(op:String,args:JSONObject):JSONObject{
        val request=JSONObject(args.toString()).put("op",op)
        // 刷新：App 先强制重新下载索引，内核再读文件（内核自己 30 分钟缓存）。
        if(request.optBoolean("refresh")&&request.optString("url").isNotBlank()){
            val got=marketService.fetchIndex(request.getString("url"),force=true)
            m2Control("market",JSONObject().put("op","load-file").put("url",request.getString("url")).put("file",got.rel));request.remove("refresh")
            return m2Control("market",request).put("stale",got.stale).put("indexHost",got.host)
        }
        return m2Control("market",request)
    }
    private suspend fun marketIndexCallback(body:JSONObject):JSONObject{val got=marketService.fetchIndex(body.getString("url"));return JSONObject().put("file",got.rel).put("stale",got.stale).put("host",got.host)}
    override suspend fun installFromMarket(source:String,name:String,version:String?,force:Boolean):Result<Plugin> = runCatching{
        val task=app.hoshino.harness.market.MarketActivity
        try{
            task.set(app.hoshino.harness.market.MarketTask(name,app.hoshino.harness.market.MarketTask.Phase.Resolving))
            val spec=market("resolve",JSONObject().put("url",source).put("name",name).put("force",force).apply{if(version!=null)put("version",version)})
            val got=marketService.fetchPackage(spec)
            val args=JSONObject(spec.toString());got.keys().forEach{args.put(it,got.get(it))};args.put("source",source)
            val result=market("install-archive",args)
            check(result.optBoolean("ok")){"【${result.optString("step","安装")}】"+result.optString("error","插件安装失败")+result.optString("detail").takeIf{it.isNotBlank()}?.let{"\n"+it.takeLast(1200)}.orEmpty()}
            val id=result.getString("id");control("reload",JSONObject().put("plugin",id));refreshControl()
            task.set(app.hoshino.harness.market.MarketTask(name,app.hoshino.harness.market.MarketTask.Phase.Done))
            plugins.value.firstOrNull{it.id==id}?:error("已安装，但内核未能加载 $id；可在已安装中查看或移除")
        }catch(e:Exception){task.set(app.hoshino.harness.market.MarketTask(name,app.hoshino.harness.market.MarketTask.Phase.Failed,error=vault.redact(e.message.orEmpty())));throw e}
    }
    override suspend fun uninstallFromMarket(name:String):Result<Unit> = runCatching{
        val id=name.removePrefix("@").replace(Regex("[^a-zA-Z0-9-]"),"-").lowercase()
        if(plugins.value.any{it.id==id})removePlugin(id)
        market("forget",JSONObject().put("name",name));app.hoshino.harness.market.MarketActivity.clear(name);refreshControl()
    }
    override suspend fun marketReadme(name:String):String? = marketService.readme(name)
    override suspend fun installPluginFromZip(archive:java.io.File,name:String):Result<Plugin> = runCatching{
        val id=java.util.UUID.randomUUID().toString();val root=java.io.File(context.filesDir,"hoshino/plugin-sources/$id").also{it.mkdirs()}.canonicalFile
        try{
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){java.util.zip.ZipFile(archive).use{zip->var total=0L;var count=0
                for(entry in zip.entries()){count++;check(count<=20000){"ZIP 文件过多"};val n=entry.name;if(n.startsWith("__MACOSX/"))continue
                    require(!n.contains('\\')&&!n.startsWith("/")&&n.split('/').none{it==".."}){"ZIP 含不安全路径：$n"}
                    val dest=java.io.File(root,n).canonicalFile;require(dest.path.startsWith(root.path+java.io.File.separator)){"ZIP 含不安全路径：$n"}
                    if(entry.isDirectory){dest.mkdirs();continue};dest.parentFile!!.mkdirs()
                    zip.getInputStream(entry).use{input->dest.outputStream().use{out->val b=ByteArray(65536);while(true){val r=input.read(b);if(r<0)break;total+=r;check(total<=256L*1024*1024){"插件解压后超过 256 MiB"};out.write(b,0,r)}}}}}}
            val result=m2Control("install-plugin-zip",JSONObject().put("dir","plugin-sources/$id").put("name",name))
            check(result.optBoolean("ok")){result.optString("error","插件安装失败")+"\n"+result.optString("detail")}
            val pid=result.getString("id");control("reload",JSONObject().put("plugin",pid));refreshControl();plugins.value.first{it.id==pid}
        }catch(e:Exception){root.deleteRecursively();throw e}finally{archive.delete()}
    }
    override suspend fun readPluginConfig(pluginId:String)=control("config-read",JSONObject().put("path","plugins/$pluginId/config.json")).getString("content")
    override suspend fun writePluginConfig(pluginId:String,content:String) {control("config-write",JSONObject().put("path","plugins/$pluginId/config.json").put("content",content));control("reload",JSONObject().put("plugin",pluginId));refreshControl()}
    override suspend fun createSkill(name:String,description:String,content:String) {control("create-skill",JSONObject().put("name",name).put("description",description).put("content",content));refreshControl()}
    override suspend fun resolveDiff(sessionId:String,diffId:String,accept:Boolean) {control("resolve-diff",JSONObject().put("sessionId",sessionId).put("id",diffId).put("accept",accept));publish(HarnessEvent.DiffResolved(sessionId,diffId,if(accept)DiffState.Accepted else DiffState.Reverted))}
    override suspend fun addWorkspace(name:String,path:String):Workspace {
        val file=files.resolve(path);if(!file.exists())files.createDirectory(path);check(file.isDirectory)
        val public=files.publicPath(file);val result=api().rpc("workspace/create",JSONObject().put("path",public))
        val registered=result.getJSONObject("workspace")
        val id=registered.getString("workspaceId")
        val renamed=api().rpc("workspace/rename",JSONObject().put("workspaceId",id).put("title",name)).getJSONObject("workspace")
        val row=Workspace(id,renamed.getString("title"),renamed.getString("path"));workspaceRows.update{it.filterNot{old->old.id==id}+row};return row
    }
    override suspend fun searchWorkspaceFiles(workspaceId:String,query:String)=files.search(query)
    override suspend fun setArchived(sessionId:String,archived:Boolean) {api().rpc(if(archived)"workspace/archiveSession" else "workspace/unarchiveSession",JSONObject().put("sessionId",sessionId));metadata.edit().putBoolean("archived:$sessionId",archived).apply();sessionRows.update{list->list.map{if(it.id==sessionId)it.copy(archived=archived) else it}};if(archived)savePin(sessionId,false)}
    override suspend fun openTerminal():String {
        val sid=activeSession.takeIf{sessionRows.value.any{row->row.id==it}} ?: createSession("ws-default","standard",PermissionTier.WorkspaceWrite).id
        check(sessionRows.value.first{it.id==sid}.tier!=PermissionTier.ReadOnly){"只读会话不允许启动 shell"}
        val id=UUID.randomUUID().toString();val client=api()
        client.rpcArgs("terminal/create",JSONObject().put("agentId",sid).put("request",JSONObject().put("id",id).put("cols",80).put("rows",24)))
        terminalOwners[id]=sid;terminalSequences[id]=0;terminalRows.update{it+TerminalSession(id,"bash",emptyList())}
        client.openNamedStream("terminal:$id","terminal/attach",JSONObject().put("agentId",sid).put("id",id));return id
    }
    override suspend fun closeTerminal(terminalId:String) {
        val sid=terminalOwners.remove(terminalId)
        if(sid!=null){api().cancelStream("terminal:$terminalId");api().rpcArgs("terminal/close",JSONObject().put("agentId",sid).put("id",terminalId))}
        terminalSequences.remove(terminalId);terminalWritable.remove(terminalId);terminalRows.update{it.filterNot{row->row.id==terminalId}}
    }
    override suspend fun terminalInput(terminalId:String,input:String) {
        val sid=terminalOwners[terminalId] ?: error("Agent 日志只读")
        check(sessionRows.value.firstOrNull{it.id==sid}?.tier!=PermissionTier.ReadOnly){"只读会话"}
        withTimeout(15000){while(terminalWritable[terminalId]!=true)delay(20)}
        val data=when(input){"^C"->"\u0003";"\t","\u001b","\u001b[A","\u001b[B"->input;else->input+"\r"}
        require(data.toByteArray().size<=16000){"单次输入过长"}
        val sequence=terminalSequences.compute(terminalId){_,old->(old ?: 0)+1}!!
        api().streamInput("terminal:$terminalId",JSONObject().put("type","write").put("sequence",sequence).put("data",data))
    }
    private fun acceptTerminal(id:String,frame:JSONObject) {
        when(frame.optString("type")) {
            "snapshot"->{terminalWritable[id]=frame.optBoolean("writable");terminalRows.update{list->list.map{if(it.id==id)it.copy(lines=listOf(TerminalLine(frame.getString("screen"),TerminalStream.Output))) else it}}}
            "output"->terminalRows.update{list->list.map{if(it.id==id)it.copy(lines=(it.lines+TerminalLine(frame.getString("data"),TerminalStream.Output)).takeLast(2000)) else it}}
            "state"->{terminalWritable[id]=frame.optBoolean("writable");val info=frame.getJSONObject("info");if(info.optString("state")!="running")terminalRows.update{list->list.map{if(it.id==id)it.copy(title="bash · ${info.optString("state")}") else it}}}
            "ack"->if(frame.has("refusal"))terminalWritable[id]=false
        }
    }
    private fun appendAgentTerminal(sid:String,text:String,stream:TerminalStream) {val id="agent:$sid";terminalRows.update{list->val row=list.firstOrNull{it.id==id} ?: TerminalSession(id,"Agent · 只读",emptyList());list.filterNot{it.id==id}+row.copy(lines=(row.lines+TerminalLine(vault.redact(text),stream)).takeLast(2000))}}
    // ---------------------------------------------------------------- M2.7 会话内存保留与按需读取

    /** dsh 会话日志可完整重放：SessionStore 只在内存保留最近几个会话。 */
    override val sessionRestoreSupported=true
    /** 已被 SessionStore 淘汰的会话：其事件帧直接丢弃，直到再次被需要。 */
    private val released=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** 需要在事件处理协程里执行的清理（seen/live/calls 只在该协程里读写）。 */
    private val housekeeping=java.util.concurrent.ConcurrentLinkedQueue<()->Unit>()
    private fun drainHousekeeping(){while(true){val task=housekeeping.poll()?:break;runCatching{task()}}}
    private fun forgetSession(sid:String){squadBoundaries.remove(sid);seen.remove(sid);live.remove(sid);tokenTurns.remove(sid);calls.keys.removeAll{it.startsWith("$sid:")}}
    override fun releaseSession(sessionId:String){
        liveCardCalls.forget(sessionId)
        released.add(sessionId)
        callTurn.keys.removeIf{it.startsWith("$sessionId:")}
        if(sessionId!=preferredSessionId)cachedRecords.remove(sessionId)
        housekeeping.add{if(sessionId in released)forgetSession(sessionId)}
        if(runtime.state.value.phase=="已连接")scope.launch{runCatching{withTimeout(5000){api()}.cancelStream("session:$sessionId")}}
    }
    override fun retainSession(sessionId:String){
        if(!released.remove(sessionId))return
        housekeeping.add{forgetSession(sessionId)}
        // 先取消再订阅，确保内核重新发送完整快照。
        if(runtime.state.value.phase=="已连接")scope.launch{runCatching{val client=withTimeout(5000){api()};client.cancelStream("session:$sessionId");client.follow(sessionId)}}
    }
    override fun activateSession(sessionId:String){retainSession(sessionId);activateSessionInternal(sessionId)}
    private suspend fun publishDeliveries(sid:String){for(file in m2.deliveries.value)if(file.sessionId==sid)publish(HarnessEvent.FileDelivered(sid,file))}
    /** 在 dsh 会话日志里找到这次调用的 tool/result，把完整文本写入可分享的缓存文件。 */
    override suspend fun fullToolOutput(sessionId:String,callId:String):java.io.File?=withContext(Dispatchers.IO){
        val root=java.io.File(context.filesDir,"dsh-home/sessions");if(!root.isDirectory)return@withContext null
        val log=root.walkTopDown().filter{it.isFile&&it.name.matches(Regex("session(?:\\.v[0-9]+)?\\.jsonl"))}.filter{f->runCatching{f.bufferedReader().use{JSONObject(it.readLine()?:"{}").optString("id")==sessionId}}.getOrDefault(false)}
            .maxByOrNull{Regex("\\.v([0-9]+)\\.").find(it.name)?.groupValues?.get(1)?.toIntOrNull()?:0}?:return@withContext null
        var text:String?=null
        log.bufferedReader().useLines{lines->for(line in lines){if(!line.contains(callId)||!line.contains("tool/result"))continue;val raw=runCatching{JSONObject(line)}.getOrNull()?:continue;val e=raw.optJSONObject("event")?:raw;if(e.optString("type")!="tool/result")continue;val message=e.optJSONObject("data")?.optJSONObject("message")?:continue;if(message.optString("toolCallId")!=callId)continue;text=content(message.optJSONArray("content"),"text")}}
        val value=text?:return@withContext null
        val dir=java.io.File(context.cacheDir,"share").apply{mkdirs()}
        dir.listFiles{f->f.name.startsWith("full-output-")}?.sortedByDescending{it.lastModified()}?.drop(4)?.forEach{it.delete()}
        java.io.File(dir,"full-output-${callId.filter{it.isLetterOrDigit()}.take(40)}.txt").also{it.writeText(value)}
    }
    /** The draft's key and headers, with masked values ("••••••••") resolved from the Keystore. */
    private fun credentials(provider: Provider): Pair<String,Map<String,String>> {
        val stored=vault.list().firstOrNull { it.id==provider.id }
        val key=if(provider.apiKey=="••••••••")stored?.let { vault.resolve(it.credentialRef) }.orEmpty() else provider.apiKey
        val existing=stored?.metadata?.optJSONArray("headerRefs")?.rows()?.associate { it.getString("name") to vault.resolve(it.getString("ref")).orEmpty() }.orEmpty()
        return key to provider.headers.associate { it.first to if(it.second=="••••••••")existing[it.first].orEmpty() else it.second }
    }
    override suspend fun fetchModels(provider: Provider): List<ModelInfo> {
        val (key,headers)=credentials(provider)
        val result=try { dev.hoshino.bridge.ProviderProbe().models(StoredProvider(provider.id,provider.protocol.storedType(),provider.baseUrl,emptyList()),key,headers) }
            catch(cancelled: CancellationException) { throw cancelled } catch(e: Exception) { throw IllegalStateException("拉取模型失败：" + (e.message?.takeIf { it.isNotBlank() } ?: "请检查协议、地址与凭据"), e) }
        return result.rows().map { row -> provider.models.firstOrNull { it.id==row.getString("id") }?.let { refreshedReasoning(it,row) } ?: ModelInfo(row.getString("id"),row.getString("name"),row.optInt("contextLength",128000),row.optInt("maxOutput",0),row.optBoolean("vision",inferredModelVision(row.getString("id"))),row.optBoolean("reasoning",row.optJSONArray("reasoningLevels")?.let { it.length()>0 } ?: inferredModelReasoning(provider.protocol.storedType(),row.getString("id"))),if(provider.protocol==ProviderProtocol.Anthropic)ReasoningEffort.Medium else ReasoningEffort.Off,
            reasoningLevels = row.optJSONArray("reasoningLevels")?.let { levels -> (0 until levels.length()).map { levels.getString(it) } }.orEmpty(), reasoningAuto = !row.has("reasoning"), visionAuto = !row.has("vision")) }
    }
    /**
     * m2.10：真调一次模型（见 dev.hoshino.bridge.ProviderLiveTest）。候选是草稿里配置的模型，没有就先拉列表；
     * 5xx、零额度换下一个候选，全是 5xx 才判整家不可用。返回的说明已脱敏。
     */
    override suspend fun testProvider(provider: Provider): Result<String> = try {
        if(provider.id=="openai-codex") {
            if(chatGptAuth.state.value.signedIn)Result.success("ChatGPT 已登录：套餐模型由登录本身核对") else Result.failure(IllegalStateException("连接失败：ChatGPT 未登录，请先用 ChatGPT 登录"))
        } else {
            val (key,headers)=credentials(provider)
            val ids=provider.models.map { it.id }.filter { it.isNotBlank() }.ifEmpty { fetchModels(provider).map { it.id } }
            val result=dev.hoshino.bridge.ProviderLiveTest().test(provider.protocol.storedType(),provider.baseUrl,key,headers,ids)
            val message=redactWith(key,headers,result.message)
            if(result.ok)Result.success(message) else Result.failure(IllegalStateException(message))
        }
    } catch(cancelled: CancellationException) { throw cancelled } catch(e: Exception) { Result.failure(IllegalStateException((e.message?.removePrefix("拉取模型失败：")?.let { "连接失败：$it" }) ?: "连接失败，请检查协议、地址和凭据")) }
    /** Server error text can echo the request; never show the draft's key or header values. */
    private fun redactWith(key:String,headers:Map<String,String>,text:String)=dev.hoshino.bridge.redactCredentials(vault.redact(text),(listOf(key)+headers.values).filter{it.length>=8})

    // ---------- 用账号登录 › OpenRouter ----------
    val openRouterAccount:dev.hoshino.bridge.OpenRouterAccount get()=dev.hoshino.bridge.OpenRouterAccount.get(context)
    fun beginOpenRouterLogin(openBrowser:(String)->Unit)=openRouterAccount.beginLogin(openBrowser){key->saveOpenRouterProvider(key)}
    /**
     * 授权换来的 Key 存成单独的供应商 openrouter-oauth（不碰手填 Key 的 OpenRouter）。首次登录的模型 = openrouter/auto + 列表里按版本挑的几个；
     * 重新登录保留用户已选的模型。
     */
    private suspend fun saveOpenRouterProvider(key:String){
        val id=dev.hoshino.bridge.OpenRouterAccount.PROVIDER_ID;val base=dev.hoshino.bridge.oauth.OpenRouterAuth.API_BASE
        val prior=vault.list().firstOrNull { it.id==id }
        val ids=if(prior!=null&&prior.models.isNotEmpty())prior.models else {
            val listed=runCatching{dev.hoshino.bridge.ProviderProbe().models(StoredProvider(id,"openai-compatible",base,emptyList()),key,emptyMap()).rows().map{it.getString("id")}}.getOrDefault(emptyList())
            (listOf(dev.hoshino.bridge.OpenRouterAccount.AUTO_MODEL)+dev.hoshino.bridge.LiveTestRules.candidates(listed,6)).distinct()
        }
        val rows=JSONArray(ids.map { m -> priorModel(prior,m) ?: JSONObject().put("id",m).put("displayName",m) })
        val metadata=JSONObject().put("name",dev.hoshino.bridge.OpenRouterAccount.DISPLAY_NAME).put("catalogId","openrouter").put("enabled",prior?.metadata?.optBoolean("enabled",true) ?: true).put("headerRefs",JSONArray()).put("models",rows)
        vault.save(StoredProvider(id,"openai-compatible",base,ids,metadata),key)
        providerRows.value=readProviders();if(connection.value==ConnectionState.Connected)runCatching{api().reloadProviders()}
    }
    /** 退出只清本机：删掉供应商与 Keystore 里的 Key，不调用 OpenRouter。 */
    suspend fun signOutOpenRouter(){ deleteProvider(dev.hoshino.bridge.OpenRouterAccount.PROVIDER_ID) }
}

