package app.hoshino.harness.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Paths
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

class DesktopRemoteProtocolTest {
    private val pin = "b5".repeat(32)
    private val code = "8".repeat(43)
    private fun uri(host: String = "192.168.2.7", port: String = "8742") =
        "hoshino-pc://pair?v=1&host=$host&port=$port&pin=$pin&code=$code"

    @Test fun privateLiteralAddressesOnlyIncludingTailnetAndLoopback() {
        for (host in listOf("127.0.0.1", "10.4.5.6", "172.16.0.1", "172.31.255.250", "192.168.1.9", "100.64.0.2", "100.127.9.8")) {
            val parsed = DesktopRemotePairing.parse(uri(host))
            assertEquals(host, parsed.address().hostAddress); assertEquals(8742, parsed.port)
        }
        for (host in listOf("0.0.0.0","8.8.8.8","224.0.0.1","169.254.1.2","172.15.9.1","172.32.0.1",
            "100.63.128.2","100.128.1.4","127.1","[::1]","localhost","192.168.01.2","192.168.1.256","192.168.1.%32","127.0.0.1@evil"))
            assertThrows(IllegalArgumentException::class.java) { DesktopRemotePairing.parse(uri(host)) }
    }

    @Test fun rejectsMalformedDuplicateEncodedAndAmbiguousPairingStrings() {
        val normal = uri()
        val variants = listOf(normal+"#x", "$normal&v=1", "$normal&user=abc", normal.replace("host=", "h%6fst="),
            normal.replace("pair?", "pair/?"), normal.replace("pair?", "user@pair?"), normal.replace("hoshino-pc:", "https:"),
            normal.replace("v=1", "v=2"), normal.replace("v=1&", ""), normal.replace("v=1", "v=1&v=1"),
            normal.replace("code=$code", "code="+"8".repeat(42)), normal.replace("code=$code", "code="+code+"="),
            normal.replace(pin, pin.uppercase()), normal+"\n", " "+normal, normal.replace("port=8742", "port=0"),
            uri(port="65536"), uri(port="08742"), normal.replace("port=", "port=+"), normal.replace("host=192", "host=１９２"))
        variants.forEach { assertThrows(IllegalArgumentException::class.java) { DesktopRemotePairing.parse(it) } }
    }

    @Test fun codeCanBeConsumedOnceAndIsNeverPrinted() {
        val p = DesktopRemotePairing.parse(uri())
        assertFalse(p.toString().contains(code)); assertFalse(p.toString().contains(pin))
        assertEquals(code, p.takeCode()); assertThrows(IllegalStateException::class.java) { p.takeCode() }
        val discarded = DesktopRemotePairing.parse(uri()); discarded.discard()
        assertThrows(IllegalStateException::class.java) { discarded.takeCode() }
    }

    @Test fun authorizationReplyRequiresExactFieldsAndTypes() {
        val t = "_".repeat(43)
        val ok = """{"token":"$t","canInput":true}"""
        assertEquals(t to true, DesktopRemoteProtocol.readLease(ok))
        assertEquals(t to false, DesktopRemoteProtocol.readLease("""{ "canInput" : false, "token": "$t" }"""))
        for (bad in listOf(ok+"x",ok.replace(t,t+"A"),ok.replace("true","1"),ok.replace("true","\"true\""),
            ok.replace("true","true,\"shell\":true"), ok.replace("true","true,\"canInput\":false")))
            assertThrows(IOException::class.java) { DesktopRemoteProtocol.readLease(bad) }
    }

    private fun certificate(b64: String) = CertificateFactory.getInstance("X.509")
        .generateCertificate(Base64.getDecoder().decode(b64).inputStream()) as X509Certificate
    private fun fingerprint(cert: X509Certificate) = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    @Test fun onlyExactValidLeafIsTrustedNotLastChainElementOrAnyCertificate() {
        val good = certificate(CURRENT)
        val old = certificate(EXPIRED)
        val trust = DesktopRemotePinnedTrust(fingerprint(good))
        trust.checkServerTrusted(arrayOf(good), "ECDHE_ECDSA")
        assertThrows(CertificateException::class.java) { DesktopRemotePinnedTrust(pin).checkServerTrusted(arrayOf(good), "EC") }
        assertThrows(CertificateException::class.java) { trust.checkServerTrusted(arrayOf(old,good), "EC") }
        assertThrows(CertificateException::class.java) { DesktopRemotePinnedTrust(fingerprint(old)).checkServerTrusted(arrayOf(old), "EC") }
        assertThrows(CertificateException::class.java) { trust.checkServerTrusted(emptyArray(), "EC") }
        assertThrows(CertificateException::class.java) { trust.checkServerTrusted(arrayOf(good), "") }
        assertThrows(CertificateException::class.java) { trust.checkClientTrusted(arrayOf(good), "EC") }
    }

    @Test fun evenCorrectlyPinnedLivePeerCannotReceivePairCodeWithWrongIpSan() {
        // Generate a fresh disposable local keypair with this JDK; no private keys travel in source or fixtures.
        val dir = Files.createTempDirectory("hoshino-wrong-san-")
        val file = dir.resolve("fixture.p12")
        val pw = "local-fixture"
        try {
            val command = Paths.get(System.getProperty("java.home"), "bin",
                if (System.getProperty("os.name").startsWith("Windows")) "keytool.exe" else "keytool").toString()
            val process = ProcessBuilder(command, "-genkeypair", "-noprompt", "-alias", "fixture", "-keyalg", "EC",
                "-groupname", "secp256r1", "-validity", "1", "-dname", "CN=127.0.0.1", "-ext", "SAN=ip:127.0.0.2",
                "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", pw)
                .redirectErrorStream(true).start()
            try {
                check(process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0) { "Ephemeral IP SAN fixture unavailable" }
            } finally { process.destroyForcibly(); process.inputStream.close() }
            val store = KeyStore.getInstance("PKCS12").apply { Files.newInputStream(file).use { load(it, pw.toCharArray()) } }
            val exactPin = fingerprint(store.getCertificate("fixture") as X509Certificate)
            val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, pw.toCharArray()) }
            val ssl = SSLContext.getInstance("TLS").apply { init(km.keyManagers,null,null) }
            val loopback = InetAddress.getByAddress(byteArrayOf(127,0,0,1))
            ssl.serverSocketFactory.createServerSocket(0,1,loopback).use { server ->
                val sawApplicationBytes = AtomicBoolean(false)
                server.soTimeout = 10_000
                val serving = Thread {
                    try {
                        (server.accept() as SSLSocket).use { socket ->
                            socket.soTimeout = 4000
                            socket.startHandshake()
                            sawApplicationBytes.set(socket.inputStream.read() >= 0)
                        }
                    } catch (_: IOException) { /* client closed or aborted handshake */ }
                }.apply { isDaemon = true; start() }
                val peer = DesktopRemoteClient(DesktopRemotePairing.parse(uri("127.0.0.1", server.localPort.toString()).replace(pin, exactPin)))
                try {
                    assertThrows(SSLPeerUnverifiedException::class.java) { runBlocking { peer.pair() } }
                } finally { peer.close(); server.close(); serving.join(5_000) }
                assertFalse("Mismatched SAN must not receive even one HTTP byte", sawApplicationBytes.get())
            }
        } finally { Files.deleteIfExists(file); Files.deleteIfExists(dir) }
    }

    private fun bytes(block: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().also { DataOutputStream(it).use(block) }.toByteArray()
    private fun chunk(name: String, payload: ByteArray): ByteArray = bytes {
        val t = name.toByteArray(Charsets.US_ASCII); writeInt(payload.size); write(t); write(payload)
        writeInt(CRC32().apply { update(t); update(payload) }.value.toInt())
    }
    private fun png(width: Int, height: Int, extra: ByteArray = byteArrayOf()): ByteArray {
        val ihdr = bytes { writeInt(width); writeInt(height); write(byteArrayOf(8,2,0,0,0)) }
        val pixels = ByteArrayOutputStream().also { DeflaterOutputStream(it).use { d -> d.write(byteArrayOf(0,20,30,40)) } }.toByteArray()
        return byteArrayOf(0x89.toByte(),80,78,71,13,10,26,10) + chunk("IHDR", ihdr) + extra + chunk("IDAT",pixels) + chunk("IEND",byteArrayOf())
    }
    @Test fun frameIsSmallSinglePngBeforeNativeDecode() {
        val image = png(1,1)
        DesktopRemoteProtocol.validatePng(image)
        val bad = listOf(png(0,1),png(1601,1),png(1,1001),png(-1,1),image+image,image.copyOf(image.size-10),
            image.clone().also { it[16] = 0x55 },png(1,1,chunk("acTL",ByteArray(8))),
            ByteArray(DesktopRemoteProtocol.maxFrameBytes+1),image.clone().also{it[it.lastIndex]=1})
        bad.forEach { assertThrows(IOException::class.java) { DesktopRemoteProtocol.validatePng(it) } }
    }

    @Test fun staleClientCannotStartNetworkOrSendInput() {
        val peer = DesktopRemoteClient(DesktopRemotePairing.parse(uri()))
        assertThrows(IllegalStateException::class.java) { runBlocking { peer.frame() } }
        assertThrows(IllegalStateException::class.java) { runBlocking { peer.tap(0.5, 0.5) } }
        peer.close()
        assertThrows(IllegalStateException::class.java) { runBlocking { peer.pair() } }
        for (x in listOf(Double.NaN,Double.POSITIVE_INFINITY,-0.0001,1.0001))
            assertThrows(IllegalArgumentException::class.java) { runBlocking { peer.tap(x,0.5) } }
    }

    companion object {
        // Synthetic public ECDSA certificates, with no private keys in the fixture or project.
        private const val CURRENT = "MIIBVjCB/KADAgECAgEBMAoGCCqGSM49BAMCMCkxJzAlBgNVBAMMHkhvc2hpbm8gcHVibGljIGZpeHR1cmUgQ1VSUkVOVDAgFw0yMDAxMDEwMDAwMDBaGA8yMDkwMDEwMTAwMDAwMFowKTEnMCUGA1UEAwweSG9zaGlubyBwdWJsaWMgZml4dHVyZSBDVVJSRU5UMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEShCDJdLnj4l3k0oeiA3pVpJVUcGY2lKwcvJK9B4C8lGII/BlsFpchZpJE0y3EECuSx3WkkqZ65p5zrQMfDE2AKMTMBEwDwYDVR0RBAgwBocEfwAAATAKBggqhkjOPQQDAgNJADBGAiEA/KCE0RMrq/TjMpEqEnGd5G6kzUGC/SzUs+QmSrQrTWQCIQCJtLSg2C/GOIAflK4D67BwQEsDe8uMWixht1StQ/NYnw=="
        private const val EXPIRED = "MIIBUjCB+qADAgECAgEBMAoGCCqGSM49BAMCMCkxJzAlBgNVBAMMHkhvc2hpbm8gcHVibGljIGZpeHR1cmUgRVhQSVJFRDAeFw0wMDAxMDEwMDAwMDBaFw0xMDAxMDEwMDAwMDBaMCkxJzAlBgNVBAMMHkhvc2hpbm8gcHVibGljIGZpeHR1cmUgRVhQSVJFRDBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABAvL+cAQy1fpY8OUR7T6O1tE32FBQiumpiBN1+zrf2Y1Bq81KwD3sx//zMz4gWc5zvxhEq6qFtGMoTTX8Km3EnCjEzARMA8GA1UdEQQIMAaHBH8AAAEwCgYIKoZIzj0EAwIDRwAwRAIgNcQkzEPGPJ4fnaCCvghzfFjB201Tei3zXgVrRimz+QUCICEDGRH1eOMwBl8QhtJlT7dHFqKJwyZPGI5fX2xxetKs"
    }
}
