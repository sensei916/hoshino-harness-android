package app.hoshino.harness.market

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * App 侧下载器（OkHttp）：走 Android 网络栈（系统 DNS、系统代理/VPN、应用内代理），不受 proot 里 musl DNS / 无 npm 的影响。
 * - 测速：并发 HEAD，按首包时间排序；
 * - 下载：按候选顺序逐个试，每个源超时重试 2 次，`.part` 断点续传（Range + If-Range），下载后 SRI 校验，失败换下一个源；
 * - 安全：只 https、不跟随 https→http、任何一跳解析到局域网/回环地址都拒绝（禁 mDNS / LAN）。
 */
class MarketDownloader(val client: OkHttpClient, private val enforcePublic: Boolean = true) {

    data class Probe(val url: String, val host: String, val millis: Long?, val error: String?)
    data class Result(val file: File, val url: String, val host: String, val bytes: Long, val resumed: Boolean)
    fun interface Progress { fun update(bytes: Long, total: Long, host: String) }

    /** 并发测速（HEAD，失败再 GET 0-0），成功的按耗时升序，失败的排最后。 */
    suspend fun probe(urls: List<String>, timeoutMs: Long = 4000): List<Probe> = coroutineScope {
        urls.distinct().map { url ->
            async(Dispatchers.IO) {
                val host = runCatching { URI(url).host }.getOrDefault(url)
                val started = System.nanoTime()
                val ok = withTimeoutOrNull(timeoutMs) {
                    runCatching {
                        val quick = client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
                        quick.newCall(Request.Builder().url(url).head().header("User-Agent", UA).build()).execute().use { r ->
                            if (r.code in 200..399 || r.code == 405) null else "HTTP ${r.code}"
                        }
                    }.getOrElse { marketReason(it) }
                }
                val ms = (System.nanoTime() - started) / 1_000_000
                if (ok == null && ms < timeoutMs) Probe(url, host, ms, null) else Probe(url, host, null, ok ?: "超时")
            }
        }.awaitAll().sortedWith(compareBy({ it.millis == null }, { it.millis ?: Long.MAX_VALUE }))
    }

    /** 同一份 JSON 向多个源同时要，谁先回成功用谁（这本身就是测速）。返回 (url, body)；全失败抛带逐源记录的异常。 */
    suspend fun raceText(step: String, urls: List<String>, timeoutMs: Long = 15000): Pair<String, String> = coroutineScope {
        val results = Channel<Pair<String, kotlin.Result<String>>>(urls.size)
        val jobs = urls.map { url -> launch(Dispatchers.IO) { results.send(url to runCatching { getText(url) }) } }
        val attempts = mutableListOf<MarketAttempt>()
        try {
            withTimeoutOrNull(timeoutMs) {
                repeat(urls.size) {
                    val (url, r) = results.receive()
                    r.onSuccess { body -> return@withTimeoutOrNull url to body }
                    r.onFailure { e -> attempts += attempt(step, url, e) }
                }
                null
            } ?: throw MarketException(step, attempts + urls.filter { u -> attempts.none { it.host == hostOf(u) } }.map { MarketAttempt(step, hostOf(it), null, "超时") })
        } finally { jobs.forEach { it.cancel() } }
    }

    fun getText(url: String, maxBytes: Long = 16L * 1024 * 1024): String {
        if (enforcePublic) MarketUrls.checkPublicHttps(url)
        client.newCall(Request.Builder().url(url).header("User-Agent", UA).header("Accept", "application/json").build()).execute().use { r ->
            if (!r.isSuccessful) throw HttpError(r.code)
            val body = r.body ?: throw IOException("空响应")
            if (body.contentLength() > maxBytes) throw IOException("响应过大")
            val bytes = body.byteStream().use { it.readNBytesCompat(maxBytes + 1) }
            if (bytes.size > maxBytes) throw IOException("响应过大")
            return String(bytes, Charsets.UTF_8)
        }
    }

    /**
     * 依次试 [candidates]，写到 [dest]（先写 dest.part，校验通过才改名）。[expected] 为空时只看 HTTP 成功。
     * 同一源遇到超时/5xx/连接重置重试 [retries] 次（0.6s、1.8s 退避），断点续传接着已有的 .part。
     */
    suspend fun download(step: String, candidates: List<String>, dest: File, expected: Integrity?, maxBytes: Long = 256L * 1024 * 1024, retries: Int = 2, progress: Progress? = null): Result = withContext(Dispatchers.IO) {
        val attempts = mutableListOf<MarketAttempt>()
        val part = File(dest.path + ".part")
        dest.parentFile?.mkdirs()
        for (url in candidates.distinct()) {
            try { if (enforcePublic) MarketUrls.checkPublicHttps(url, step) } catch (e: MarketException) { attempts += MarketAttempt(step, hostOf(url), null, e.message.orEmpty()); continue }
            var tryNo = 0
            while (true) {
                try {
                    val r = fetchTo(url, part, maxBytes, progress)
                    if (expected != null && !expected.verify(part)) {
                        part.delete()
                        attempts += MarketAttempt("校验", hostOf(url), null, "${expected.algorithm} 校验不一致（文件可能被篡改或下载不完整）")
                        break
                    }
                    if (dest.exists()) dest.delete()
                    if (!part.renameTo(dest)) throw IOException("无法写入 ${dest.name}")
                    return@withContext r.copy(file = dest)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val retryable = e is HttpError && e.code >= 500 || e is java.net.SocketTimeoutException || (e is IOException && e !is HttpError && e !is MarketException && e !is java.net.UnknownHostException)
                    if (e is HttpError && e.code == 416) part.delete()
                    if (retryable && tryNo < retries) { tryNo++; delay(if (tryNo == 1) 600 else 1800); continue }
                    attempts += attempt(step, url, e)
                    if (e is HttpError || e is java.net.UnknownHostException) part.delete()
                    break
                }
            }
        }
        part.delete()
        throw MarketException(step, attempts)
    }

    private fun fetchTo(url: String, part: File, maxBytes: Long, progress: Progress?): Result {
        val have = if (part.isFile) part.length() else 0L
        val req = Request.Builder().url(url).header("User-Agent", UA).apply {
            if (have > 0) header("Range", "bytes=$have-")
            part.takeIf { have > 0 }?.let { File(it.path + ".etag") }?.takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() }?.let { header("If-Range", it) }
        }.build()
        client.newCall(req).execute().use { r ->
            if (r.code == 416 && have > 0) throw HttpError(416)
            if (!r.isSuccessful) throw HttpError(r.code)
            val body = r.body ?: throw IOException("空响应")
            val resumed = r.code == 206 && have > 0
            val host = r.request.url.host
            r.header("ETag")?.let { File(part.path + ".etag").writeText(it) } ?: File(part.path + ".etag").delete()
            val total = if (resumed) have + body.contentLength() else body.contentLength()
            if (total > maxBytes) throw MarketException("下载", summary = "文件超过 ${maxBytes / 1024 / 1024} MiB 上限")
            var written = if (resumed) have else 0L
            java.io.FileOutputStream(part, resumed).use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var last = 0L
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        written += n
                        if (written > maxBytes) throw MarketException("下载", summary = "文件超过 ${maxBytes / 1024 / 1024} MiB 上限")
                        out.write(buf, 0, n)
                        val now = System.nanoTime()
                        if (progress != null && now - last > 80_000_000) { last = now; progress.update(written, total, host) }
                    }
                }
            }
            progress?.update(written, if (total > 0) total else written, host)
            File(part.path + ".etag").delete()
            return Result(part, url, host, written, resumed)
        }
    }

    class HttpError(val code: Int) : IOException("HTTP $code")

    companion object {
        const val UA = "Hoshino-Harness/0.2 (+plugin-market; Android)"

        fun hostOf(url: String) = runCatching { URI(url).host }.getOrNull() ?: url
        fun attempt(step: String, url: String, e: Throwable) = MarketAttempt(step, hostOf(url), (e as? HttpError)?.code, if (e is HttpError) "" else marketReason(e))

        /** 拒绝解析到局域网/回环的 DNS（防 DNS rebinding 到内网）。 */
        val PublicDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                if (MarketUrls.isPrivateHost(hostname)) throw java.net.UnknownHostException("拒绝访问局域网地址 $hostname")
                val all = Dns.SYSTEM.lookup(hostname)
                val public = all.filterNot { MarketUrls.isPrivateAddress(it) }
                if (public.isEmpty()) throw java.net.UnknownHostException("$hostname 解析到局域网地址，已拒绝")
                // 很多国内网络有 AAAA 记录但 IPv6 不通：IPv4 在前。
                return public.sortedBy { if (it is java.net.Inet4Address) 0 else 1 }
            }
        }

        /** 每一跳都检查：只 https、主机不是局域网（字面 IP 不经过 Dns，所以这里也要拦）。 */
        val HopGuard = Interceptor { chain ->
            val url = chain.request().url
            if (!url.isHttps) throw IOException("拒绝非 https 地址：${url.host}")
            if (MarketUrls.isPrivateHost(url.host)) throw IOException("拒绝访问局域网地址：${url.host}")
            chain.proceed(chain.request())
        }

        fun client(proxy: String? = null, enforcePublic: Boolean = true): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true).followSslRedirects(false)
            .apply { if (enforcePublic) dns(PublicDns).addNetworkInterceptor(HopGuard) }
            .retryOnConnectionFailure(true)
            .apply { proxyOf(proxy)?.let { proxy(it) } }
            .build()

        /** 应用内代理 http://host:port（SOCKS 也支持）；为空时 OkHttp 用系统代理（ProxySelector）。 */
        internal fun proxyOf(raw: String?): Proxy? {
            val p = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val u = runCatching { URI(if (p.contains("://")) p else "http://$p") }.getOrNull() ?: return null
            if (u.host.isNullOrBlank() || u.port <= 0) return null
            val type = if (u.scheme.startsWith("socks")) Proxy.Type.SOCKS else Proxy.Type.HTTP
            return Proxy(type, InetSocketAddress.createUnresolved(u.host, u.port))
        }
    }
}

private fun java.io.InputStream.readNBytesCompat(limit: Long): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (out.size() <= limit) { val n = read(buf); if (n < 0) break; out.write(buf, 0, n) }
    return out.toByteArray()
}
