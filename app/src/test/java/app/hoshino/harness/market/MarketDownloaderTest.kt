package app.hoshino.harness.market

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

/** m2.29：多源回退、断点续传、校验失败换源、竞速、逐源报错。（测试用本机 MockWebServer，所以关掉公网限制） */
class MarketDownloaderTest {
    private lateinit var a: MockWebServer
    private lateinit var b: MockWebServer
    private val body = ByteArray(200_000) { (it % 251).toByte() }
    private val sri get() = Integrity("SHA-512", MessageDigest.getInstance("SHA-512").digest(body))
    private val dl = MarketDownloader(MarketDownloader.client(enforcePublic = false).newBuilder().readTimeout(2, TimeUnit.SECONDS).build(), enforcePublic = false)
    private val dir = File(System.getProperty("java.io.tmpdir"), "mkt-" + System.nanoTime()).also { it.mkdirs() }

    @Before fun setUp() { a = MockWebServer(); b = MockWebServer(); a.start(); b.start() }
    @After fun tearDown() { a.shutdown(); b.shutdown(); dir.deleteRecursively() }

    private fun ok(bytes: ByteArray = body) = MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))

    @Test fun fallsBackToNextSourceAndVerifies() = runBlocking {
        a.enqueue(MockResponse().setResponseCode(404))
        b.enqueue(ok())
        val dest = File(dir, "p.tgz")
        val r = dl.download("下载插件包", listOf(a.url("/p.tgz").toString(), b.url("/p.tgz").toString()), dest, sri, retries = 0)
        assertEquals(b.url("/").host, r.host)
        assertTrue(dest.readBytes().contentEquals(body))
        assertFalse(File(dest.path + ".part").exists())
    }

    @Test fun integrityMismatchTriesNextSource() = runBlocking {
        a.enqueue(ok("evil".toByteArray()))
        b.enqueue(ok())
        val dest = File(dir, "p.tgz")
        dl.download("下载插件包", listOf(a.url("/p").toString(), b.url("/p").toString()), dest, sri, retries = 0)
        assertTrue(dest.readBytes().contentEquals(body))
    }

    @Test fun resumesPartialDownloadWithRange() = runBlocking {
        val dest = File(dir, "p.tgz")
        File(dest.path + ".part").writeBytes(body.copyOfRange(0, 50_000))
        a.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 50000-199999/200000").setBody(Buffer().write(body.copyOfRange(50_000, body.size))))
        val r = dl.download("下载插件包", listOf(a.url("/p").toString()), dest, sri, retries = 0)
        assertEquals("bytes=50000-", a.takeRequest().getHeader("Range"))
        assertTrue(r.resumed)
        assertTrue(dest.readBytes().contentEquals(body))
    }

    @Test fun retriesServerErrorsOnSameSource() = runBlocking {
        a.enqueue(MockResponse().setResponseCode(503))
        a.enqueue(ok())
        val dest = File(dir, "p.tgz")
        dl.download("下载插件包", listOf(a.url("/p").toString()), dest, sri, retries = 2)
        assertEquals(2, a.requestCount)
    }

    @Test fun failureListsEverySourceWithHttpCodeOrReason() = runBlocking {
        a.enqueue(MockResponse().setResponseCode(404))
        b.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        try {
            dl.download("下载插件包", listOf(a.url("/p").toString(), b.url("/p").toString()), File(dir, "p.tgz"), sri, retries = 0)
            fail("should fail")
        } catch (e: MarketException) {
            assertEquals("下载插件包", e.step)
            assertEquals(2, e.attempts.size)
            assertEquals(404, e.attempts[0].code)
            assertEquals("超时", e.attempts[1].message)
            assertTrue(e.message!!.startsWith("下载插件包失败\n· "))
        }
    }

    @Test fun raceTakesFirstSuccessfulAnswer() = runBlocking {
        a.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse().setBody("slow").setBodyDelay(1500, TimeUnit.MILLISECONDS) }
        b.enqueue(MockResponse().setBody("{\"version\":\"1.0.0\"}"))
        val (url, text) = dl.raceText("解析版本", listOf(a.url("/x").toString(), b.url("/x").toString()))
        assertEquals(b.url("/x").toString(), url)
        assertEquals("{\"version\":\"1.0.0\"}", text)
    }

    @Test fun probeRanksResponsiveSourcesFirst() = runBlocking {
        a.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse().setHeadersDelay(600, TimeUnit.MILLISECONDS) }
        b.enqueue(MockResponse())
        val ranked = dl.probe(listOf(a.url("/").toString(), b.url("/").toString(), "http://127.0.0.1:1/"), timeoutMs = 2000)
        assertEquals(b.url("/").toString(), ranked[0].url)
        assertEquals(null, ranked.last().millis)
    }

    @Test fun publicClientRefusesLanTargets() {
        val strict = MarketDownloader(MarketDownloader.client())
        try { strict.getText("https://192.168.1.10/index.json"); fail() } catch (e: MarketException) { assertTrue(e.message!!.contains("局域网")) }
        try { strict.getText(a.url("/x").toString()); fail() } catch (e: MarketException) { assertTrue(e.message!!.contains("https")) }
    }

    @Suppress("unused") private fun b64(x: ByteArray) = Base64.getEncoder().encodeToString(x)
}
