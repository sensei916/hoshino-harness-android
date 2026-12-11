package dev.hoshino.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/** Explicit Settings action, with bounded responses and no authentication redirects. */
class ProviderProbe(
    private val http: OkHttpClient = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).followRedirects(false)
        .connectTimeout(6,TimeUnit.SECONDS).readTimeout(12,TimeUnit.SECONDS).callTimeout(20,TimeUnit.SECONDS).build(),
    private val now: () -> Long = android.os.SystemClock::elapsedRealtime,
) {
    companion object{private val cached=java.util.concurrent.ConcurrentHashMap<String,Pair<Long,String>>()}
    suspend fun models(provider: Provider,key: String,headers: Map<String,String>): JSONArray=withContext(Dispatchers.IO) {
        val cacheKey=java.security.MessageDigest.getInstance("SHA-256").digest((provider.id+provider.type+provider.baseURL+key+headers.toString()).toByteArray()).joinToString(""){"%02x".format(it)}
        cached[cacheKey]?.takeIf{it.first>now()}?.let{return@withContext JSONArray(it.second)}
        val input=normalizeProviderInput(provider.baseURL)
        val uri=runCatching{java.net.URI(input)}.getOrNull()
        require(uri!=null && uri.scheme in listOf("http","https") && uri.host!=null && uri.userInfo==null && uri.query==null && uri.fragment==null) { "Base URL 格式不对，应类似 http://192.168.1.5:11434/v1" }
        val rows=try { fetch(provider.copy(baseURL=input),uri,key,headers) } catch(e: java.io.IOException) { throw IllegalStateException(describeNetworkError(e,uri),e) }
        rows.also{if(cached.size>128)cached.clear();cached[cacheKey]=now()+300000 to it.toString()}
    }

    private fun fetch(provider: Provider,uri: java.net.URI,key: String,headers: Map<String,String>): JSONArray {
        val base=providerBaseURL(provider.type,provider.baseURL)
        if (provider.type == GEMINI_NATIVE) return geminiModels(base, key, headers)
        val url=base+if(provider.type=="anthropic")"/v1/models" else "/models"
        val request=Request.Builder().url(url)
        headers.forEach { (name,value) -> request.header(name,value) }
        val credential=normalizeApiKey(key)
        if(provider.type=="anthropic")request.header("x-api-key",credential).header("anthropic-version","2023-06-01")
        else if(credential.isNotEmpty())request.header("Authorization","Bearer $credential")
        return http.newCall(request.build()).execute().use { response ->
            // Ollama addressed without /v1 (or an old Ollama without the OpenAI API): fall back to its native /api/tags.
            if(response.code==404 && provider.type=="openai-compatible") return@use ollamaTags(uri,headers) ?: error("模型列表接口返回 HTTP 404，请检查 Base URL（Ollama 应为 http://电脑IP:11434/v1）")
            check(response.code!=401 && response.code!=403) { "接口拒绝了凭据（HTTP ${response.code}），请检查 API Key" }
            check(response.isSuccessful) { "模型列表接口返回 HTTP ${response.code}" }
            val page = readList(response)
            val data=runCatching{page.getJSONArray("data")}.getOrElse{error("接口返回的不是模型列表，请检查 Base URL 是否以 /v1 结尾")}
            require(data.length()<=10000)
            JSONArray((0 until data.length()).map { index ->
                val row=data.getJSONObject(index);val id=row.getString("id");require(id.length in 1..512)
                JSONObject().put("id",id).put("name",row.optString("display_name",id)).apply {
                    val context = row.optInt("context_length")
                    val output = row.optInt("max_output_tokens")
                    if (context > 0) put("contextLength", context)
                    if (output > 0) put("maxOutput", output)
                    if (row.opt("reasoning") is Boolean) put("reasoning", row.optBoolean("reasoning"))
                    if (row.opt("vision") is Boolean) put("vision", row.optBoolean("vision"))
                    row.optJSONArray("supported_reasoning_levels")?.let { advertised ->
                        val accepted = setOf("off", "none", "minimal", "low", "medium", "high", "xhigh", "max")
                        val levels = (0 until advertised.length()).mapNotNull { i ->
                            val item = advertised.opt(i)
                            ((item as? String) ?: (item as? JSONObject)?.optString("effort"))
                                ?.trim()?.lowercase(java.util.Locale.ROOT)?.takeIf { it in accepted }
                        }
                        put("reasoningLevels", JSONArray(levels.distinct()))
                    }
                }
            })
        }
    }

    private fun readList(response: okhttp3.Response): JSONObject {
        val body = response.body ?: error("接口没有返回模型列表")
        val cap = 1024 * 1024
        require(body.contentLength() <= cap) { "模型列表过大" }
        val bytes = body.byteStream().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                check(output.size() + count <= cap) { "模型列表过大" }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        return JSONObject(String(bytes, Charsets.UTF_8))
    }

    // Google returns resource names ("models/…"). Only list models usable for generateContent, and
    // keep pagination on the exact configured origin; never follow a server-supplied URL.
    private fun geminiModels(base: String, key: String, headers: Map<String, String>): JSONArray {
        val models = linkedMapOf<String, JSONObject>()
        val seenTokens = mutableSetOf<String>()
        var token: String? = null
        repeat(5) {
            val url = "$base/models".toHttpUrl().newBuilder()
            token?.let { url.addQueryParameter("pageToken", it) }
            val request = Request.Builder().url(url.build())
            headers.forEach { (name, value) -> request.header(name, value) }
            normalizeApiKey(key).takeIf { it.isNotEmpty() }?.let { request.header("x-goog-api-key", it) }
            val page = http.newCall(request.build()).execute().use { response ->
                check(response.code != 401 && response.code != 403) { "接口拒绝了凭据（HTTP ${response.code}），请检查 API Key" }
                check(response.isSuccessful) { "Gemini 模型列表接口返回 HTTP ${response.code}，请检查原生 API 地址" }
                readList(response)
            }
            val data = page.getJSONArray("models")
            require(data.length() <= 1000) { "Gemini 模型列表过大" }
            for (index in 0 until data.length()) {
                val row = data.getJSONObject(index)
                val name = row.optString("name")
                val id = name.removePrefix("models/")
                if (id == name || !isGeminiModelId(id)) continue
                val methods = row.optJSONArray("supportedGenerationMethods") ?: continue
                if ((0 until methods.length()).none { methods.optString(it) == "generateContent" }) continue
                models.putIfAbsent(id, JSONObject().put("id", id).put("name", row.optString("displayName", id)).apply {
                    val context = row.optInt("inputTokenLimit")
                    val output = row.optInt("outputTokenLimit")
                    if (context > 0) put("contextLength", context)
                    if (output > 0) put("maxOutput", output)
                    if (row.has("thinking")) put("reasoning", row.optBoolean("thinking"))
                })
            }
            val next = page.optString("nextPageToken").takeIf { it.isNotBlank() } ?: return JSONArray(models.values.toList())
            check(next.length <= 4096 && seenTokens.add(next)) { "Gemini 模型列表分页无效" }
            token = next
        }
        error("Gemini 模型列表分页过多，请手动添加模型")
    }

    /** Ollama native model list: GET {scheme}://{host}:{port}/api/tags → {"models":[{"name":"qwen3:8b"}]}. */
    private fun ollamaTags(uri: java.net.URI,headers: Map<String,String>): JSONArray? {
        val url=java.net.URI(uri.scheme,null,uri.host,uri.port,"/api/tags",null,null).toString()
        val request=Request.Builder().url(url);headers.forEach{(n,v)->request.header(n,v)}
        return http.newCall(request.build()).execute().use { r ->
            if(!r.isSuccessful) return@use null
            val text=r.body?.string()?.take(1024*1024) ?: return@use null
            val models=runCatching{JSONObject(text).getJSONArray("models")}.getOrNull() ?: return@use null
            JSONArray((0 until models.length()).mapNotNull { i -> models.optJSONObject(i)?.optString("name")?.takeIf{it.isNotBlank()}?.let{JSONObject().put("id",it).put("name",it)} })
        }
    }
}

/** A readable Chinese reason for a failed provider request, with the usual Ollama-on-LAN fixes. */
internal fun describeNetworkError(e: Throwable,uri: java.net.URI): String {
    val host=uri.host.orEmpty();val port=if(uri.port>0)uri.port else if(uri.scheme=="https")443 else 80
    val target="$host:$port"
    val loopback=host=="127.0.0.1"||host=="localhost"||host=="::1"
    val loopbackHint=if(loopback)"127.0.0.1 指的是手机自己；局域网电脑上的 Ollama 请填电脑的局域网 IP（如 http://192.168.1.5:11434/v1）。" else ""
    val ollamaHint="若是电脑上的 Ollama：它默认只监听本机，请在电脑设置环境变量 OLLAMA_HOST=0.0.0.0 并重启 Ollama，同时在防火墙放行 $port 端口，手机和电脑连同一个 Wi-Fi。"
    return when(e) {
        is java.net.ConnectException -> "连不上 $target（连接被拒绝）。$loopbackHint$ollamaHint"
        is java.net.SocketTimeoutException, is java.io.InterruptedIOException -> "连接 $target 超时。$loopbackHint$ollamaHint"
        is java.net.UnknownHostException -> "找不到主机 $host，请检查地址。"
        is java.net.NoRouteToHostException -> "到 $target 没有路由：手机和电脑不在同一网络，或开了 VPN。"
        is javax.net.ssl.SSLException -> "TLS 握手失败：局域网 Ollama 请用 http:// 而不是 https://。"
        else -> "连接 $target 失败：${e.message ?: e.javaClass.simpleName}"
    }
}
