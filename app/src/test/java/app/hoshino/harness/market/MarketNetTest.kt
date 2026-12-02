package app.hoshino.harness.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPOutputStream

/** m2.29：地址规则、多源候选、SRI 校验、tgz 读取。 */
class MarketNetTest {
    @Test fun privateHostsAreRefused() {
        listOf("localhost", "127.0.0.1", "10.0.0.8", "192.168.31.1", "172.16.5.4", "169.254.0.9", "router.lan", "nas.local", "printer", "::1", "fd12::3", "fe80::1", "100.64.1.1", "224.0.0.251")
            .forEach { assertTrue(it, MarketUrls.isPrivateHost(it)) }
        listOf("registry.npmmirror.com", "cdn.jsdelivr.net", "1.1.1.1", "172.32.0.1", "2400:3200::1")
            .forEach { assertFalse(it, MarketUrls.isPrivateHost(it)) }
        assertThrows(MarketException::class.java) { MarketUrls.checkPublicHttps("http://registry.npmjs.org/x") }
        assertThrows(MarketException::class.java) { MarketUrls.checkPublicHttps("https://192.168.1.1/index.json") }
        assertThrows(MarketException::class.java) { MarketUrls.checkPublicHttps("https://u:p@example.com/i.json") }
        assertEquals("example.com", MarketUrls.checkPublicHttps("https://example.com/i.json").host)
    }

    @Test fun jsdelivrIndexFallsBackToSiblingCdnsUnpkgAndNpmmirrorPackage() {
        val c = MarketUrls.indexCandidates("https://cdn.jsdelivr.net/npm/dsh-plugin-catalog/index.json")
        val direct = c.filterIsInstance<MarketUrls.Direct>().map { it.url }
        assertEquals(
            listOf(
                "https://fastly.jsdelivr.net/npm/dsh-plugin-catalog/index.json", "https://gcore.jsdelivr.net/npm/dsh-plugin-catalog/index.json",
                "https://testingcf.jsdelivr.net/npm/dsh-plugin-catalog/index.json", "https://cdn.jsdelivr.net/npm/dsh-plugin-catalog/index.json",
                "https://unpkg.com/dsh-plugin-catalog/index.json",
            ), direct,
        )
        assertEquals(MarketUrls.FromNpmPackage("dsh-plugin-catalog", null, "index.json"), c.last())
        val scoped = MarketUrls.indexCandidates("https://unpkg.com/@scope/cat@1.2.3/dist/index.json").last() as MarketUrls.FromNpmPackage
        assertEquals("@scope/cat", scoped.pkg); assertEquals("1.2.3", scoped.version); assertEquals("dist/index.json", scoped.path)
        assertEquals(listOf(MarketUrls.Direct("https://dshopen.org/index.json")), MarketUrls.indexCandidates("https://dshopen.org/index.json"))
    }

    @Test fun tarballCandidatesFollowRankedRegistries() {
        val ranked = listOf(MarketUrls.REGISTRIES[0], MarketUrls.REGISTRIES[1])
        val c = MarketUrls.tarballCandidates("@demo/dsh-x", "1.0.0", ranked, "https://registry.npmjs.org/@demo/dsh-x/-/dsh-x-1.0.0.tgz")
        assertEquals("https://cdn.npmmirror.com/packages/@demo/dsh-x/1.0.0/dsh-x-1.0.0.tgz", c[0])
        assertEquals("https://registry.npmmirror.com/@demo/dsh-x/-/dsh-x-1.0.0.tgz", c[1])
        assertEquals("https://registry.npmjs.org/@demo/dsh-x/-/dsh-x-1.0.0.tgz", c[2])
        assertEquals(3, c.size) // 重复的 packument 地址去重
        val lan = MarketUrls.tarballCandidates("x", "1.0.0", listOf(MarketUrls.REGISTRIES[1]), "https://10.0.0.2/x.tgz")
        assertFalse(lan.any { it.contains("10.0.0.2") })
    }

    @Test fun githubSourcesUseCodeloadAndOptionalPrefix() {
        val sha = "a".repeat(40)
        assertEquals(listOf("https://codeload.github.com/o/r/tar.gz/$sha", "https://github.com/o/r/archive/$sha.tar.gz"), MarketUrls.githubCandidates("https://github.com/o/r.git", sha, null))
        assertEquals("https://gh.example/https://github.com/o/r/archive/$sha.tar.gz", MarketUrls.githubCandidates("https://github.com/o/r", sha, "https://gh.example")[0])
        assertTrue(MarketUrls.githubCandidates("https://gitlab.com/o/r", sha, null).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { MarketUrls.githubCandidates("https://github.com/o/r", "main", null) }
    }

    @Test fun integrityPrefersStrongestAndVerifies() {
        val data = "hello plugin".toByteArray()
        val sha512 = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-512").digest(data))
        val sha1 = MessageDigest.getInstance("SHA-1").digest(data).joinToString("") { "%02x".format(it) }
        val i = Integrity.parse("sha1-xxxx sha512-$sha512", sha1)!!
        assertEquals("SHA-512", i.algorithm)
        assertTrue(i.verify(data.inputStream()))
        assertFalse(i.verify("tampered".toByteArray().inputStream()))
        val legacy = Integrity.parse(null, sha1)!!
        assertEquals("SHA-1", legacy.algorithm); assertTrue(legacy.verify(data.inputStream()))
        assertNull(Integrity.parse("", "nothex"))
        assertEquals("sha512-$sha512", i.text)
    }

    @Test fun tarGzExtractsNpmPackageFile() {
        val f = File.createTempFile("pkg", ".tgz")
        f.writeBytes(tgz(mapOf("package/package.json" to "{\"name\":\"x\"}", "package/index.json" to "{\"format\":1,\"plugins\":[]}")))
        assertEquals("{\"format\":1,\"plugins\":[]}", String(TarGz.extract(f, "index.json")!!))
        assertNull(TarGz.extract(f, "missing.json"))
        assertEquals("package/package.json", TarGz.firstName(f))
        f.delete()
    }

    @Test fun reasonsAreReadable() {
        assertEquals("域名解析失败（DNS）", marketReason(java.net.UnknownHostException("x")))
        assertEquals("超时", marketReason(java.net.SocketTimeoutException()))
        val e = MarketException("下载插件包", listOf(MarketAttempt("下载插件包", "cdn.npmmirror.com", 404, ""), MarketAttempt("下载插件包", "registry.npmjs.org", null, "超时")))
        assertEquals("下载插件包失败\n· cdn.npmmirror.com：HTTP 404\n· registry.npmjs.org：超时", e.message)
    }

    companion object {
        fun tgz(files: Map<String, String>): ByteArray {
            val raw = ByteArrayOutputStream()
            for ((name, body) in files) {
                val bytes = body.toByteArray()
                val h = ByteArray(512)
                name.toByteArray().copyInto(h, 0)
                "0000644".toByteArray().copyInto(h, 100)
                String.format("%011o", bytes.size).toByteArray().copyInto(h, 124)
                h[156] = '0'.code.toByte()
                "ustar".toByteArray().copyInto(h, 257)
                raw.write(h); raw.write(bytes); raw.write(ByteArray(((bytes.size + 511) / 512 * 512) - bytes.size))
            }
            raw.write(ByteArray(1024))
            val out = ByteArrayOutputStream()
            GZIPOutputStream(out).use { it.write(raw.toByteArray()) }
            return out.toByteArray()
        }
    }
}
