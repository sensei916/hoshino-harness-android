package dev.hoshino.bridge

import android.content.Context
import android.os.BatteryManager
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class NativeKernelState(val phase: String="未连接", val logs: List<String> = emptyList(), val startedAt: Long=0, val readyAt: Long=0,
                             /** m2.22：本次启动所用加速档与分段耗时摘要（就绪后填）。 */
                             val level: KernelStartLevel=KernelStartLevel.Fast, val startupSummary: String="")

/** 加速档位持久化（hoshino-startup 偏好，与安全模式同一文件）。 */
class FastStartStore(context: Context) {
    private val prefs=context.getSharedPreferences("hoshino-startup",Context.MODE_PRIVATE)
    @Synchronized fun load()=FastStartState(KernelStartLevel.of(prefs.getString("fast-level",null)),prefs.getInt("fast-failures",0),prefs.getLong("fast-version",0),prefs.getBoolean("fast-enabled",true))
    @Synchronized fun save(state: FastStartState){prefs.edit().putString("fast-level",state.level.key).putInt("fast-failures",state.failures).putLong("fast-version",state.versionCode).putBoolean("fast-enabled",state.enabled).commit()}
    @Synchronized fun update(change:(FastStartState)->FastStartState):FastStartState=change(load()).also(::save)
}

/** Lifecycle and authenticated transports only. dsh remains the Agent and persistence owner. */
class NativeKernel(private val context: Context,
                   private val launcher: KernelLauncher = ProotKernelLauncher(),
                   private val callbackHandler: suspend (String, JSONObject) -> Any) {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val started=AtomicBoolean(false)
    private val generation=AtomicInteger()
    val state=MutableStateFlow(NativeKernelState())
    private val incoming=Channel<Pair<String,JSONObject>>(Channel.UNLIMITED)
    val frames: Flow<Pair<String,JSONObject>> = incoming.receiveAsFlow()
    private var ready=CompletableDeferred<SessionClient>()
    private var api: SessionClient?=null
    private var process: Process?=null
    private var startup: Job?=null
    private var callback: AndroidCallbackServer?=null
    val fastStart=FastStartStore(context)
    @Volatile private var timeline: StartupTimeline?=null
    private val runtimeDir get()=java.io.File(context.filesDir,"hoshino/runtime")
    private fun versionCode():Long=runCatching{context.packageManager.getPackageInfo(context.packageName,0).longVersionCode}.getOrDefault(0L)
    /** 最近一次启动报告（files/hoshino/runtime/startup.json；AI 在 /root/.hoshino/runtime/startup.json 读到同一份）。 */
    fun startupReport():JSONObject?=StartupReport.read(runtimeDir)
    /** 宿主在会话同步完成等阶段补记时刻（只记本次启动的第一次）。 */
    fun markStage(stage:String){val t=timeline?:return;if(t.at(stage)!=null)return;t.mark(stage,System.currentTimeMillis());if(stage=="synced"){StartupReport.write(runtimeDir,t);state.update{it.copy(startupSummary=t.summary())}}}
    fun start() {
        if(!started.compareAndSet(false,true))return
        val current=generation.incrementAndGet()
        val plan=fastStart.update { FastStartPolicy.choose(it,versionCode()) }
        val line=StartupTimeline(System.currentTimeMillis(),plan.level);timeline=line
        state.update { it.copy(phase="启动中",startedAt=SystemClock.elapsedRealtime(),level=plan.level) }
        val previous=startup
        startup=scope.launch {
            try {
                previous?.join();ensureActive()
                val store=ProviderStore(context)
                callback=AndroidCallbackServer(scope,::diagnostic,{ text -> store.redact(text) }) { method,body ->
                    when(method) {
                        "providers" -> JSONArray(store.list().filter { it.metadata.optBoolean("enabled",true) }.map { store.runtimeJson(it) })
                        "credential" -> if(body.getString("ref")==ChatGptAuth.CREDENTIAL_REF) {
                            // Plan token per request; "fresh" asks for a refresh after the API answered 401. A failure yields an empty
                            // value (dsh reports a missing credential) plus a people-facing reason, never a token.
                            try{JSONObject().put("value",ChatGptAuth.get(context).accessToken(body.optBoolean("fresh",false))).put("source","chatgpt-sign-in")}
                            catch(failure:dev.hoshino.bridge.chatgpt.ChatGptAccessException){JSONObject().put("value","").put("source","chatgpt-sign-in").put("error",failure.message)}
                        } else credentialAnswer(store,body.getString("ref"))
                        "web-search-capability" -> {
                            // What a real model request proved about hosted search (plugins/android-api/hosted-search.ts). A user's Off stays Off.
                            val method=body.getString("method");require(method.length<=200&&method.matches(Regex("[a-z]+(:[A-Za-z0-9_.:/-]+)?")))
                            store.updateModel(body.getString("provider"),body.getString("model")) { if(it.optString("webSearchMode","auto")!="off")it.put("webSearchMethod",method) }
                            JSONObject()
                        }
                        "device-info" -> JSONObject().put("model","${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}").put("androidVersion",android.os.Build.VERSION.RELEASE).put("battery",(context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
                        "ready" -> {
                            check(current==generation.get())
                            line.mark("ready",System.currentTimeMillis())
                            StartupReport.nodeBoot(runtimeDir)?.let{boot->boot.optLong("nodeStartedAt").takeIf{it>0}?.let{line.mark("node",it)};boot.optLong("preloadAt").takeIf{it>0}?.let{line.mark("preload",it)};line.compileCache=boot.optString("compileCache")}
                            val connected=SessionClient({}, { if(current==generation.get()) {diagnostic("connection: $it"); state.update { s -> s.copy(phase=if(it=="restored")"已连接"else"重新连接") }} }, { id,frame -> if(current==generation.get())incoming.trySend(id to frame) })
                            connected.connect(body.getInt("port"),body.getString("token"));api=connected
                            ready.complete(connected)
                            // Health record first, then 已连接: observers of the phase (UI, upgrade acceptance) must never read a stale
                            // record from an older install (0.2.0-m2 wrote it without dshVersion).
                            val readyAt=SystemClock.elapsedRealtime()
                            line.mark("connected",System.currentTimeMillis());line.outcome="ready"
                            fastStart.update(FastStartPolicy::onReady);StartupReport.write(runtimeDir,line)
                            diagnostic("startup: "+line.summary())
                            java.io.File(context.filesDir,"m2-runtime-health.json").writeText(JSONObject().put("phase","ready").put("dshVersion",body.optString("dshVersion")).put("startedAt",state.value.startedAt).put("readyAt",readyAt).toString())
                            state.update { it.copy(phase="已连接",readyAt=readyAt,startupSummary=line.summary()) }
                            JSONObject()
                        }
                        else -> callbackHandler(method,body)
                    }
                }
                if(context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE!=0){val wait=context.getSharedPreferences("hoshino-startup",Context.MODE_PRIVATE).getLong("test-start-delay-ms",0).coerceIn(0,10000);if(wait>0)delay(wait)}
                process=launcher.launch(context,JSONObject().put("callbackPort",callback!!.port).put("callbackToken",callback!!.token)
                    .put("tuningMasterEnabled", OfficialPluginStore(context).tuningEnabled()),
                    { code -> if(current==generation.get()) {diagnostic("内核退出 ($code)");if(line.at("ready")==null)earlyFailure(line,"exit $code");state.update { it.copy(phase="崩溃") };watchdogRestart(current)} },::diagnostic,plan.level,line)
                // 就绪超时（从拉起 proot 起算，不含首次解压）：加速档卡住时降档重启，不让用户一直等。
                if(plan.level!=KernelStartLevel.Legacy)scope.launch{delay(READY_TIMEOUT_MS);if(current==generation.get()&&line.at("ready")==null){diagnostic("startup: ${plan.level.key} 未在 ${READY_TIMEOUT_MS/1000}s 内就绪，降档重启");earlyFailure(line,"timeout");stop();start()}}
            } catch(failure: Exception) {
                if(current==generation.get()) {
                    diagnostic("host: ${failure.javaClass.simpleName}")
                    state.update { it.copy(phase="崩溃") }
                    ready.completeExceptionally(IllegalStateException("内核启动失败"))
                }
            }
        }
    }
    private fun earlyFailure(line:StartupTimeline,reason:String){
        line.outcome="failed";val next=fastStart.update{FastStartPolicy.onEarlyFailure(it,line.level)}
        diagnostic("startup: ${line.level.key} 就绪前失败（$reason），下次用 ${next.level.key}");StartupReport.write(runtimeDir,line)
    }
    companion object { const val READY_TIMEOUT_MS=120_000L }
    private val crashTimes=java.util.ArrayDeque<Long>()
    /** Watchdog: an unexpected kernel exit (HyperOS kill, OOM) restarts it with backoff, at most 3 times a minute. */
    private fun watchdogRestart(current:Int){
        val now=SystemClock.elapsedRealtime()
        synchronized(crashTimes){while(crashTimes.isNotEmpty()&&now-crashTimes.first()>60000)crashTimes.removeFirst();if(crashTimes.size>=3){diagnostic("watchdog: 1 分钟内连续崩溃，停止自动重启");return};crashTimes.addLast(now)}
        val attempt=crashTimes.size
        scope.launch{delay(500L*attempt);if(current==generation.get()){diagnostic("watchdog: 内核已重启");stop();start()}}
    }
    suspend fun client(): SessionClient = withTimeout(300000) { ready.await() }
    /** m2.22：内核未连上时，宿主把从磁盘读到的会话历史当作快照帧送进同一条处理队列（与内核帧串行，不并发改状态）。 */
    fun injectLocalFrame(stream:String,frame:JSONObject){incoming.trySend(stream to frame)}
    fun diagnostic(message: String) { state.update { it.copy(logs=(it.logs+message).takeLast(50)) } }
    fun stop() {
        generation.incrementAndGet();started.set(false);startup?.cancel();launcher.stop();api?.close();api=null;callback?.close();callback=null
        ready.cancel();ready=CompletableDeferred();state.update { it.copy(phase="未连接") }
    }
    suspend fun stopAndWait()=withContext(Dispatchers.IO) {
        val child=process;val starting=startup;stop();starting?.join()
        if(child!=null && !child.waitFor(15,java.util.concurrent.TimeUnit.SECONDS)) {
            child.destroyForcibly();child.waitFor(5,java.util.concurrent.TimeUnit.SECONDS)
        }
        process=null
    }
}
