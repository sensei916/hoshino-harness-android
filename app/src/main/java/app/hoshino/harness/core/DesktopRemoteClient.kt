package app.hoshino.harness.core

import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionSpec
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.Closeable
import java.io.IOException
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class DesktopRemoteStatus(val status: Int) : IOException("PC returned HTTP $status")

internal interface DesktopRemotePeer : Closeable {
    suspend fun pair(): Boolean
    suspend fun frame(): ByteArray
    suspend fun framePacket(since: Long?): DesktopFramePacket = DesktopFramePacket.Full(null, frame())
    suspend fun tap(x: Double, y: Double)
    suspend fun revoke()
}

/**
 * Short-lived, owner-authorized demo client. No general-purpose URL/method/input functions are exposed.
 * No process service, automatic reconnect, cookies, caches, clipboard, saved credentials or agent tool.
 */
internal class DesktopRemoteClient(private val pairing: DesktopRemotePairing) : DesktopRemotePeer {
    private val origin = "https://${pairing.host}:${pairing.port}"
    private val trust = DesktopRemotePinnedTrust(pairing.pin)
    private val http = OkHttpClient.Builder()
        .sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory, trust)
        // Deliberately leave hostnameVerifier at OkHttp's standard SAN/IP verifier.
        .connectionSpecs(listOf(ConnectionSpec.RESTRICTED_TLS)).protocols(listOf(Protocol.HTTP_1_1))
        .dns(object : Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> {
                if (hostname != pairing.host) throw UnknownHostException("Only the paired address is permitted")
                return listOf(pairing.address())
            }
        })
        .proxy(Proxy.NO_PROXY).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
        .cookieJar(CookieJar.NO_COOKIES).cache(null)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(3, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).writeTimeout(3, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS).build()

    private val lock = Any()
    private val liveCalls = mutableSetOf<Call>()
    private var token: String? = null
    private var canInput = false
    private var closed = false
    private val frameLock = Mutex()
    private var previousFrameStart: Long? = null
    private var legacyFrames = false
    private enum class Mode { Pair, Live, Revoke }

    override suspend fun pair(): Boolean {
        val code = synchronized(lock) { check(!closed); pairing.takeCode() }
        val request = base("pair").post(json("""{"code":"$code"}""")).build()
        return execute(request, Mode.Pair) { response ->
            expect(response, 200)
            val (newToken, manual) = DesktopRemoteProtocol.readLease(read(response, 512, "application/json").toString(Charsets.UTF_8))
            val accepted = synchronized(lock) {
                if (closed) false else { token = newToken; canInput = manual; true }
            }
            // The phone may have deactivated the panel while the PC was issuing its one-time response.
            // Retire a late lease rather than letting it silently remain active on the PC.
            if (!accepted) { bestEffortRevoke(newToken); throw IOException("Pairing was closed") }
            manual
        }
    }

    override suspend fun frame(): ByteArray = frameLock.withLock { legacyFrame() }

    override suspend fun framePacket(since: Long?): DesktopFramePacket = frameLock.withLock {
        if (legacyFrames) return@withLock DesktopFramePacket.Full(null, legacyFrame())
        require(since == null || since in 0..DesktopFrameEnvelope.MaxSequence)
        throttleFrame(160)
        val path = if (since == null) "v2/frame" else "v2/frame?since=$since"
        val request = authorized("frame", input = false).url("$origin/$path").get().build()
        val packet = execute(request, Mode.Live) { response ->
            if (response.code == 404 || response.code == 501) return@execute null
            if (response.code != 200 && response.code != 304) throw DesktopRemoteStatus(response.code)
            if (!response.cacheControl.noStore) throw IOException("PC did not mark the frame private")
            fun one(name: String): String? {
                val values = response.headers(name)
                if (values.size > 1) throw IOException("Duplicate frame header")
                return values.singleOrNull()
            }
            val bytes = if (response.code == 304) {
                if (one("Content-Length")?.let { it != "0" } == true ||
                    one("Transfer-Encoding") != null || response.body?.source()?.request(1) == true)
                    throw IOException("Unexpected idle payload")
                null
            } else read(response, DesktopRemoteProtocol.maxFrameBytes, "image/png")
                .also(DesktopRemoteProtocol::validatePng)
            DesktopFrameEnvelope.read(since, one("X-Frame-Id"), one("X-Frame-Mode"),
                one("X-Frame-Base"), one("X-Frame-Rect"), bytes)
        }
        if (packet != null) return@withLock packet
        // Capability fallback only. Authentication, pinning, body or network errors never retry v1.
        legacyFrames = true
        DesktopFramePacket.Full(null, legacyFrame())
    }

    private suspend fun throttleFrame(minMs: Long) {
        previousFrameStart?.let { previous ->
            val wait = minMs - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - previous)
            if (wait > 0) delay(wait)
        }
        previousFrameStart = System.nanoTime()
    }

    private suspend fun legacyFrame(): ByteArray {
        throttleFrame(260)
        val request = authorized("frame", input = false).get().build()
        return execute(request, Mode.Live) { response ->
            expect(response, 200)
            if (!response.cacheControl.noStore) throw IOException("PC did not mark the frame private")
            read(response, DesktopRemoteProtocol.maxFrameBytes, "image/png").also(DesktopRemoteProtocol::validatePng)
        }
    }

    override suspend fun tap(x: Double, y: Double) {
        require(x.isFinite() && y.isFinite() && x in 0.0..1.0 && y in 0.0..1.0)
        val request = authorized("input", input = true)
            .post(json("""{"op":"tap","x":$x,"y":$y}""")).build()
        execute(request, Mode.Live) { expect(it, 204) }
    }

    // Used when a caller needs confirmation rather than a lifecycle best effort. Disables local access first.
    override suspend fun revoke() {
        val old = detach() ?: return
        try { execute(revokeRequest(old), Mode.Revoke) { expect(it, 204) } }
        finally { http.connectionPool.evictAll() }
    }

    override fun close() {
        detach()?.let { bestEffortRevoke(it) }
        http.connectionPool.evictAll()
    }

    private fun base(endpoint: String): Request.Builder = Request.Builder().url("$origin/v1/$endpoint")
        .header("Cache-Control", "no-store").header("Accept-Encoding", "identity")

    private fun authorized(endpoint: String, input: Boolean): Request.Builder = synchronized(lock) {
        val current = checkNotNull(token) { "请重新配对" }
        check(!closed && (!input || canInput)) { "电脑未开启手动点按" }
        base(endpoint).header("Authorization", "Bearer $current")
    }

    private fun revokeRequest(old: String) = base("revoke").header("Authorization", "Bearer $old").post(json("{}")).build()

    private fun bestEffortRevoke(old: String) {
        // Runs even if the UI coroutine/activity has already stopped. No retry on failure; PC-side TTL is the fallback.
        http.newCall(revokeRequest(old)).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { http.connectionPool.evictAll() }
            override fun onResponse(call: Call, response: Response) { response.close(); http.connectionPool.evictAll() }
        })
    }

    private fun detach(): String? {
        val (old, calls) = synchronized(lock) {
            closed = true; pairing.discard()
            val value = token; token = null; canInput = false
            value to liveCalls.toList().also { liveCalls.clear() }
        }
        calls.forEach { it.cancel() }
        return old
    }

    private suspend fun <T> execute(request: Request, mode: Mode, parse: (Response) -> T): T =
        suspendCancellableCoroutine { cont ->
            val call = http.newCall(request)
            val permitted = synchronized(lock) {
                if (mode != Mode.Revoke && closed) false
                else { if (mode == Mode.Live) liveCalls.add(call); true }
            }
            if (!permitted) { cont.resumeWithException(IOException("Session closed")); return@suspendCancellableCoroutine }
            cont.invokeOnCancellation {
                when (mode) {
                    Mode.Live -> call.cancel()
                    Mode.Pair -> close() // do not orphan a token already issued but not yet read
                    Mode.Revoke -> Unit
                }
            }
            fun failed(e: Exception) {
                if (cont.isActive) cont.resumeWithException(e)
            }
            fun finished() { synchronized(lock) { liveCalls.remove(call) } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { finished(); failed(e) }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val value = response.use(parse)
                        if (mode != Mode.Revoke && synchronized(lock) { closed }) throw IOException("Session closed")
                        if (cont.isActive) cont.resume(value)
                    } catch (e: Exception) { failed(e) }
                    finally { finished() }
                }
            })
        }

    private fun expect(response: Response, code: Int) {
        if (response.code != code) throw DesktopRemoteStatus(response.code)
    }

    private fun read(response: Response, limit: Int, type: String): ByteArray {
        val body = response.body ?: throw IOException("Empty response")
        val media = body.contentType()
        val encoding = response.header("Content-Encoding")
        if (media == null || "${media.type}/${media.subtype}" != type ||
            encoding != null && !encoding.equals("identity", ignoreCase = true) || body.contentLength() > limit)
            throw IOException("Invalid response envelope")
        val source = body.source()
        if (source.request((limit + 1).toLong())) throw IOException("Response exceeds size limit")
        return source.buffer.readByteArray()
    }

    // Mark every request body as one-shot, including input. A follow-up response must never cause a POST replay.
    private fun json(value: String): RequestBody {
        val body = value.toRequestBody("application/json; charset=utf-8".toMediaType())
        return object : RequestBody() {
            override fun isOneShot() = true
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        }
    }
}
