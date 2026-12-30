package dev.hoshino.bridge

import android.content.Context
import android.os.BatteryManager
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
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
                   private val readyTimeoutMs: Long = READY_TIMEOUT_MS,
                   private val callbackHandler: suspend (String, JSONObject) -> Any) {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    // All ownership transitions (start/stop/ready/failure) share this monitor. Every callback
    // belongs to one generation; an old launcher may still exit after a replacement starts.
    private var started=false
    private var deadline: Job?=null
    private var retry: Job?=null
    private val generation=AtomicInteger()
    val state=MutableStateFlow(NativeKernelState())
    private val incoming=Channel<Pair<String,JSONObject>>(Channel.UNLIMITED)
    val frames: Flow<Pair<String,JSONObject>> = incoming.receiveAsFlow()
    @Volatile private var ready=CompletableDeferred<SessionClient>()
    private var connecting: SessionClient?=null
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
    @Synchronized fun markStage(stage: String) {
        val t = timeline ?: return
        if (!started || t.at("connected") == null || t.at(stage) != null) return
        t.mark(stage, System.currentTimeMillis())
        if (stage == "synced") {
            StartupReport.write(runtimeDir, t)
            state.update { it.copy(startupSummary = t.summary()) }
        }
    }
    @Synchronized fun start() {
        if (started) return
        started = true
        retry?.cancel()
        retry = null
        if (ready.isCompleted) ready = CompletableDeferred()
        val current = generation.incrementAndGet()
        val requested = System.currentTimeMillis()
        timeline = null
        state.update { it.copy(phase = "启动中", startedAt = SystemClock.elapsedRealtime(), readyAt = 0, startupSummary = "") }
        val previous = startup
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var line: StartupTimeline? = null
            try {
                previous?.join()
                ensureActive()
                // SharedPreferences.commit and package lookup must not block the main thread.
                val plan = fastStart.update { FastStartPolicy.choose(it, versionCode()) }
                val report = StartupTimeline(requested, plan.level)
                line = report
                val store = ProviderStore(context)
                val server = AndroidCallbackServer(scope, ::diagnostic, { text -> store.redact(text) }) { method, body ->
                    check(current == generation.get()) { "内核已停止" }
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
                        "ready" -> acceptReady(current, report, body)
                        else -> callbackHandler(method,body)
                    }
                }
                synchronized(this@NativeKernel) {
                    if (current != generation.get()) {
                        server.close()
                        return@launch
                    }
                    callback = server
                    timeline = report
                    state.update { it.copy(level = plan.level) }
                }
                if(context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE!=0){val wait=context.getSharedPreferences("hoshino-startup",Context.MODE_PRIVATE).getLong("test-start-delay-ms",0).coerceIn(0,10000);if(wait>0)delay(wait)}
                val child = launcher.launch(context, JSONObject().put("callbackPort", server.port).put("callbackToken", server.token).put("udsName", server.udsName)
                    .put("tuningMasterEnabled", OfficialPluginStore(context).tuningEnabled()),
                    { code -> fail(current, report, "内核退出 ($code)") }, ::diagnostic, plan.level, report)
                synchronized(this@NativeKernel) {
                    if (current != generation.get()) {
                        child.destroy()
                        return@launch
                    }
                    process = child
                    // Count from spawn, not extraction. Legacy must not wait forever either.
                    if (report.at("connected") == null) deadline = scope.launch {
                        delay(readyTimeoutMs)
                        synchronized(this@NativeKernel) {
                            if (current == generation.get() && report.at("connected") == null)
                                fail(current, report, "本地握手超时", retryable = plan.level != KernelStartLevel.Legacy)
                        }
                    }
                }
            } catch (failure: Exception) {
                fail(current, line, "host: ${failure.javaClass.simpleName}")
            }
        }
        startup = job
        job.start()
    }

    private suspend fun acceptReady(current: Int, line: StartupTimeline, body: JSONObject): JSONObject {
        val client = synchronized(this) {
            check(current == generation.get() && connecting == null && api == null) { "重复或过期的内核回调" }
            line.mark("ready", System.currentTimeMillis())
            SessionClient({}, { event -> transportEvent(current, event) }, { id, frame ->
                if (current == generation.get()) incoming.trySend(id to frame)
            }).also { connecting = it }
        }
        try {
            // A /ready callback proves Node has booted, not that Android has authenticated.
            // Never hold the lifecycle lock while waiting for either network operation.
            client.connect(body.getInt("port"), body.getString("token"))
            synchronized(this) {
                check(current == generation.get() && connecting === client) { "内核已停止" }
                val readyAt = SystemClock.elapsedRealtime()
                line.mark("connected", System.currentTimeMillis())
                line.outcome = "ready"
                deadline?.cancel()
                deadline = null
                StartupReport.nodeBoot(runtimeDir)?.let { boot ->
                    boot.optLong("nodeStartedAt").takeIf { it > 0 }?.let { line.mark("node", it) }
                    boot.optLong("preloadAt").takeIf { it > 0 }?.let { line.mark("preload", it) }
                    line.compileCache = boot.optString("compileCache")
                }
                runCatching { fastStart.update(FastStartPolicy::onReady) }
                    .onFailure { diagnostic("startup: 加速档位未保存") }
                StartupReport.write(runtimeDir, line)
                diagnostic("startup: " + line.summary())
                // Write before exposing the live socket. A diagnostic file is not a prerequisite
                // for using an already authenticated session (e.g. low storage).
                val health = java.io.File(context.filesDir, "m2-runtime-health.json")
                runCatching {
                    health.writeText(JSONObject().put("phase","ready").put("dshVersion",body.optString("dshVersion"))
                        .put("startedAt",state.value.startedAt).put("readyAt",readyAt).toString())
                }.onFailure {
                    runCatching { if (health.isFile) health.delete() }
                    diagnostic("startup: 启动记录未写入")
                }
                connecting = null
                api = client
                ready.complete(client)
                state.update { it.copy(phase="已连接", readyAt=readyAt, startupSummary=line.summary()) }
            }
            return JSONObject()
        } catch (failure: Exception) {
            fail(current, line, "本地握手失败: ${failure.javaClass.simpleName}")
            throw failure
        }
    }

    @Synchronized private fun transportEvent(current: Int, event: String) {
        if (current != generation.get()) return
        diagnostic("connection: $event")
        // SessionClient also reports mux rejections and malformed frames here. Neither closes
        // the socket, so neither will ever receive a "restored" event.
        if (api == null) return
        when (event) {
            "restored" -> {
                deadline?.cancel()
                deadline = null
                state.update { it.copy(phase = "已连接") }
            }
            "reconnecting" -> if (state.value.phase != "重新连接") {
                state.update { it.copy(phase = "重新连接") }
                // One deadline per outage, not one per socket attempt. Short outages retain
                // the process and its in-flight work. No chat or provider request is replayed.
                deadline = scope.launch {
                    delay(readyTimeoutMs)
                    synchronized(this@NativeKernel) {
                        if (current == generation.get() && state.value.phase == "重新连接")
                            fail(current, timeline, "本地重连超时")
                    }
                }
            }
        }
    }

    companion object { const val READY_TIMEOUT_MS=120_000L }
    private val crashTimes = java.util.ArrayDeque<Long>()

    /** A failed start, a failed handshake, a timeout and a process exit must converge exactly once. */
    @Synchronized private fun fail(current: Int, line: StartupTimeline?, reason: String, retryable: Boolean = true) {
        if (current != generation.get()) return
        val ticket = release()
        diagnostic(reason)
        if (line != null && line.at("connected") == null) {
            line.outcome = "failed"
            runCatching { fastStart.update { FastStartPolicy.onEarlyFailure(it, line.level) } }
                .onSuccess { diagnostic("startup: ${line.level.key} 就绪前失败，下次用 ${it.level.key}") }
            StartupReport.write(runtimeDir, line)
        }
        val now = SystemClock.elapsedRealtime()
        while (crashTimes.isNotEmpty() && now - crashTimes.first() > 60_000) crashTimes.removeFirst()
        if (retryable && crashTimes.size < 3) {
            crashTimes.addLast(now)
            if (ready.isCompleted) ready = CompletableDeferred()
            val waitMs = 500L * crashTimes.size
            retry = scope.launch {
                delay(waitMs)
                synchronized(this@NativeKernel) {
                    if (generation.get() == ticket) start()
                }
            }
        } else {
            diagnostic("watchdog: 已停止自动重试，请检查内核日志后重试")
            if (ready.isCompleted) ready = CompletableDeferred()
            ready.completeExceptionally(IllegalStateException("内核启动失败，请检查内核日志后重试"))
        }
        state.update { it.copy(phase = "崩溃", readyAt = 0, startupSummary = reason) }
    }

    /** Invalidate first, then close: cleanup can itself trigger process and socket callbacks. */
    private fun release(): Int {
        val ticket = generation.incrementAndGet()
        started = false
        retry?.cancel()
        retry = null
        deadline?.cancel()
        deadline = null
        startup?.cancel()
        runCatching { callback?.close() }
        callback = null
        runCatching { connecting?.close() }
        connecting = null
        runCatching { api?.close() }
        api = null
        runCatching { launcher.stop() }
        return ticket
    }
    suspend fun client(): SessionClient = withTimeout(300000) { ready.await() }
    /** m2.22：内核未连上时，宿主把从磁盘读到的会话历史当作快照帧送进同一条处理队列（与内核帧串行，不并发改状态）。 */
    fun injectLocalFrame(stream:String,frame:JSONObject){incoming.trySend(stream to frame)}
    fun diagnostic(message: String) { state.update { it.copy(logs=(it.logs+message).takeLast(50)) } }
    @Synchronized fun stop() {
        release()
        ready.cancel()
        ready = CompletableDeferred()
        state.update { it.copy(phase = "未连接", readyAt = 0) }
    }

    suspend fun stopAndWait() = withContext(Dispatchers.IO) {
        val (child, starting) = synchronized(this@NativeKernel) {
            val owner = process to startup
            stop()
            owner
        }
        starting?.join()
        if (child != null && !child.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) {
            child.destroyForcibly()
            child.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        synchronized(this@NativeKernel) { if (process === child) process = null }
    }
}
