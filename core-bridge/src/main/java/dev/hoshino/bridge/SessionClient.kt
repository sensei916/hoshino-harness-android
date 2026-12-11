package dev.hoshino.bridge

import kotlinx.coroutines.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.TimeUnit

/** dsh 0.2.2-alpha.2 Connection RPC envelopes and API Gateway Mux; no local agent loop. */
class SessionClient(private val onFrame: (JSONObject) -> Unit, private val onFailure: (String) -> Unit,
                    private val onScopedFrame: (String, JSONObject) -> Unit) : Closeable {
    constructor(onFrame: (JSONObject) -> Unit,onFailure: (String) -> Unit): this(onFrame,onFailure,{ _, _ -> })
    private val http = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).followRedirects(false).connectTimeout(2,TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).pingInterval(15,TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
    private var base = ""
    private var cookie = ""
    private var socket: WebSocket? = null
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val streamRequests=java.util.concurrent.ConcurrentHashMap<String,String>()
    private val reconnecting=java.util.concurrent.atomic.AtomicBoolean(false)
    private val socketGeneration=java.util.concurrent.atomic.AtomicInteger()
    @Volatile private var closed=false
    private val snapshotGeneration=java.util.concurrent.ConcurrentHashMap<String,Int>()
    private val snapshotWaiters=java.util.concurrent.ConcurrentHashMap<Pair<String,Int>,CompletableDeferred<Unit>>()
    private val followed=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    suspend fun connect(port: Int, token: String) = withContext(Dispatchers.IO) {
        base = "http://127.0.0.1:$port"
        exchange((base + "/mobile/connect").toHttpUrl(), token, desktop = false)
        openSocket(autoReconnect = true)
    }
    /** The unmodified DSH Web host issues a short-lived API peer for this socket. */
    suspend fun connectDesktop(origin: String, token: String) = withContext(Dispatchers.IO) {
        val endpoint = desktopOrigin(origin)
        require(token.length in 16..512 && token.none { it.isWhitespace() || it.isISOControl() })
        base = endpoint.toString().removeSuffix("/")
        exchange(endpoint.newBuilder().addPathSegment("connect").build(), token, desktop = true)
        // A DSH API peer owns one socket. Reconnecting requires a fresh /connect exchange.
        openSocket(autoReconnect = false)
    }

    private fun exchange(endpoint: HttpUrl, token: String, desktop: Boolean) {
        val url = endpoint.newBuilder().addQueryParameter("token", token).apply {
            if (desktop) addQueryParameter("interactions", "none")
        }.build()
        val call = http.newCall(Request.Builder().url(url).build())
        call.timeout().timeout(12, TimeUnit.SECONDS)
        call.execute().use {
            check(it.code == 302) { "内核鉴权失败 (${it.code})" }
            cookie = checkNotNull(it.header("Set-Cookie")) { "内核没有返回会话凭据" }.substringBefore(';')
        }
    }

    private suspend fun openSocket(autoReconnect: Boolean) {
        val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
        fun open(){
        val generation=socketGeneration.incrementAndGet()
        snapshotGeneration.clear()
        snapshotWaiters.entries.removeIf { (key, waiter) ->
            if(key.second<generation){waiter.completeExceptionally(IllegalStateException("订阅期间内核重新连接"));true} else false
        }
        socket = http.newWebSocket(Request.Builder().url("$base/api/remote.mux").header("Cookie",cookie).build(), object: WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if(closed||generation!=socketGeneration.get()){webSocket.close(1000,null);return}
                streamRequests.values.forEach{webSocket.send(it)}
                if(ready.isCompleted)onFailure("restored")else ready.complete(Unit)
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if(closed || generation!=socketGeneration.get())return
                try {
                    val message=JSONObject(text)
                    if(message.optString("type")=="item") {
                        val value=message.getJSONObject("value")
                        val stream=message.optString("streamId")
                        onScopedFrame(stream, value)
                        onFrame(value)
                        if(stream.startsWith("session:") && value.optString("type")=="snapshot"){
                            val id=stream.removePrefix("session:")
                            snapshotGeneration[id]=generation
                            snapshotWaiters.remove(id to generation)?.complete(Unit)
                        }
                    }
                    else if(message.optString("type")=="error") {
                        val code=message.optJSONObject("error")?.optString("code")?.takeIf { it.matches(Regex("[a-zA-Z0-9/_-]{1,80}")) } ?: "unknown"
                        onFailure("mux:$code")
                    }
                } catch(failure: Exception) {
                    val site=failure.stackTrace.firstOrNull { it.className.startsWith("dev.hoshino.") }
                    onFailure("frame:${failure.javaClass.simpleName}:${site?.methodName}:${site?.lineNumber}")
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if(closed||generation!=socketGeneration.get())return
                snapshotGeneration.clear()
                if (!autoReconnect) {
                    if (!ready.isCompleted) ready.completeExceptionally(IllegalStateException("远程会话连接失败"))
                    else onFailure("disconnected")
                    return
                }
                onFailure("reconnecting")
                if(reconnecting.compareAndSet(false,true))scope.launch{var wait=100L;while(!closed&&generation==socketGeneration.get()){delay(wait);runCatching{open()}.onSuccess{reconnecting.set(false);return@launch};wait=minOf(wait*2,5000)};reconnecting.set(false)}
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
                if(generation==socketGeneration.get())snapshotGeneration.clear()
                if (!autoReconnect) {
                    if (!closed && generation == socketGeneration.get()) onFailure("disconnected")
                    return
                }
                if(!closed&&generation==socketGeneration.get()){onFailure("reconnecting");if(reconnecting.compareAndSet(false,true))scope.launch{delay(100);reconnecting.set(false);if(!closed)open()}}
            }
        })
        }
        open()
        kotlinx.coroutines.withTimeout(15000) { ready.await() }
    }

    companion object {
        fun desktopOrigin(input: String): HttpUrl {
            val endpoint = requireNotNull(input.trim().toHttpUrlOrNull()) { "请输入完整的主机地址" }
            require(endpoint.scheme == "https" || endpoint.host == "127.0.0.1" || endpoint.host == "::1") {
                "远程主机需要 HTTPS。SSH 隧道可使用手机的本机回环地址。"
            }
            require(endpoint.encodedPath == "/" && endpoint.username.isEmpty() && endpoint.password.isEmpty() &&
                endpoint.query == null && endpoint.fragment == null) { "请输入主机根地址，连接令牌单独填写。" }
            return endpoint
        }
    }
    suspend fun rpc(method: String, request: JSONObject? = null, timeoutSeconds:Long = 0): JSONObject {
        // Exact named parameter in dsh-api-session-controller/lib/typert.host.js.
        val args = JSONObject(); if(request != null) args.put(if(method=="session/list")"_request" else "request",request)
        return rpcArgs(method,args,timeoutSeconds) as? JSONObject ?: JSONObject()
    }
    /** Named wire parameters from dsh's generated Typert metadata (including agentId). */
    suspend fun rpcArgs(method: String, args: JSONObject = JSONObject(), timeoutSeconds: Long = 0): Any? = withContext(Dispatchers.IO) {
        require(method.matches(Regex("[a-zA-Z][a-zA-Z0-9/-]*")))
        val body = JSONObject().put("type","client-request").put("rpcId",UUID.randomUUID().toString()).put("method",method).put("payload",JSONObject().put("args",args))
        val call = http.newCall(Request.Builder().url("$base/api/$method").header("Cookie",cookie).post(body.toString().toRequestBody("application/json".toMediaType())).build())
        call.consume(timeoutSeconds) {
            check(it.isSuccessful) { "内核请求失败 (${it.code})" }
            val result=JSONObject(it.body!!.string()).getJSONObject("result")
            if(!result.optBoolean("ok")){val error=result.optJSONObject("error");throw KernelRpcException(error?.optString("code").orEmpty(),"内核拒绝请求：" + (error?.optString("message")?.takeIf { message->message.isNotBlank() } ?: error?.optString("code","unknown")))}
            result.opt("value").takeUnless { value -> value==JSONObject.NULL }
        }
    }
    private suspend fun <T> Call.consume(timeoutSeconds:Long, parse:(Response)->T):T {
        if(timeoutSeconds<=0)return execute().use(parse)
        timeout().timeout(timeoutSeconds,TimeUnit.SECONDS)
        return suspendCancellableCoroutine{ cont->
            cont.invokeOnCancellation{cancel()}
            enqueue(object:Callback{
                override fun onFailure(call:Call,e:java.io.IOException){cont.resumeWith(Result.failure(e))}
                override fun onResponse(call:Call,response:Response){cont.resumeWith(runCatching{response.use(parse)})}
            })
        }
    }

    /** The first snapshot is the acknowledgement. Do not send a separate HTTP prompt before it. */
    suspend fun followReady(sessionId:String,timeoutMillis:Long=8_000) {
        check(!closed){"本机内核连接已关闭"}
        val gen=socketGeneration.get()
        follow(sessionId)
        if(snapshotGeneration[sessionId]==gen && socketGeneration.get()==gen)return
        val key=sessionId to gen
        val ready=snapshotWaiters.computeIfAbsent(key){CompletableDeferred()}
        if(snapshotGeneration[sessionId]==gen)ready.complete(Unit)
        val ok=withTimeoutOrNull(timeoutMillis){ready.await();true}==true
        check(ok && !closed && socketGeneration.get()==gen){"本机未能确认群成员消息订阅；未发送"}
        snapshotWaiters.remove(key,ready)
    }
    fun follow(sessionId: String) {
        if(!followed.add(sessionId))return
        val request=JSONObject().put("address",JSONObject().put("kind","session").put("sessionId",sessionId)).put("assistantStream",true)
        try {openStream("session:$sessionId","session/follow",request)}catch(failure:Exception){followed.remove(sessionId);throw failure}
    }
    fun openStream(id: String, endpoint: String, request: JSONObject) {
        openNamedStream(id,endpoint,JSONObject().put("request",request))
    }
    fun openNamedStream(id: String,endpoint: String,args: JSONObject) {
        val message=JSONObject().put("type","open").put("streamId",id).put("endpoint",endpoint).put("payload",JSONObject().put("args",args)).toString();streamRequests[id]=message
        check(socket?.send(message) == true)
    }
    fun streamInput(id: String,value: JSONObject) {
        check(socket?.send(JSONObject().put("type","item").put("streamId",id).put("value",value).toString())==true) { "终端连接已断开" }
    }
    fun cancelStream(id: String) {
        streamRequests.remove(id)
        if(id.startsWith("session:")){
            val session=id.removePrefix("session:")
            followed.remove(session)
            snapshotGeneration.remove(session)
            snapshotWaiters.entries.removeIf{(key,waiter)->
                if(key.first==session){waiter.completeExceptionally(IllegalStateException("消息订阅已取消"));true}else false
            }
        }
        socket?.send(JSONObject().put("type","cancel").put("streamId",id).toString())
    }
    suspend fun mobile(method: String, request: JSONObject = JSONObject(), timeoutSeconds:Long = 0): JSONObject = withContext(Dispatchers.IO) {
        require(method.matches(Regex("[a-z][a-z0-9/-]*")))
        http.newCall(Request.Builder().url("$base/mobile/$method").header("Cookie",cookie).post(request.toString().toRequestBody("application/json".toMediaType())).build()).consume(timeoutSeconds) {
            val body=it.body!!.string()
            check(it.isSuccessful) { runCatching{JSONObject(body).optString("error")}.getOrDefault("").ifBlank{"手机插件请求失败 (${it.code})"} }
            JSONObject(body)
        }
    }
    suspend fun prompt(sessionId: String, text: String) = rpc("session/prompt", JSONObject().put("sessionId",sessionId).put("requestId",UUID.randomUUID().toString()).put("mode","queue").put("content",JSONArray().put(JSONObject().put("type","text").put("text",text))))
    suspend fun uploadFile(sessionId:String,file:java.io.File,name:String):String=withContext(Dispatchers.IO) {
        val url=(base+"/api/session/uploadFileBinary").toHttpUrl().newBuilder().addQueryParameter("sessionId",sessionId).addQueryParameter("name",name).build()
        http.newCall(Request.Builder().url(url).header("Cookie",cookie).post(file.asRequestBody("application/octet-stream".toMediaType())).build()).execute().use {
            check(it.isSuccessful){"附件上传失败 (${it.code})"};val result=JSONObject(it.body!!.string());check(result.getBoolean("ok")){"内核未接受附件"};result.getJSONObject("value").getString("receiptId")
        }
    }
    suspend fun select(sessionId: String, provider: String, model: String) = rpc("session/selectModel", JSONObject().put("sessionId",sessionId).put("provider",provider).put("model",model))
    suspend fun reloadProviders(timeoutSeconds:Long = 0) = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url("$base/mobile/providers").header("Cookie",cookie).post("{}".toRequestBody("application/json".toMediaType())).build()).consume(timeoutSeconds) { check(it.isSuccessful) { "模型配置未生效" } }
    }
    override fun close() { closed=true;scope.cancel();streamRequests.clear();followed.clear();snapshotGeneration.clear();snapshotWaiters.values.forEach{it.cancel()};snapshotWaiters.clear();socket?.cancel();socket=null;http.dispatcher.cancelAll();http.dispatcher.executorService.shutdown();http.connectionPool.evictAll() }
}

/** dsh 拒绝了一次 RPC（`result.ok=false`）。[code] 是 dsh 的 RemoteError code（如 `session/queue-item-not-found`），消息与旧的 check() 一致。 */
class KernelRpcException(val code: String, message: String) : IllegalStateException(message)
