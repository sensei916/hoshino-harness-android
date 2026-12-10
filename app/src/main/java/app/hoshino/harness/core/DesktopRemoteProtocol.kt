package app.hoshino.harness.core

import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.zip.CRC32
import javax.net.ssl.X509TrustManager

/** Local, owner-displayed pairing string, *never* a navigable URL. No data class/toString with secrets. */
internal class DesktopRemotePairing private constructor(
    val host: String,
    val port: Int,
    internal val pin: String,
    private var code: String?,
) {
    @Synchronized internal fun takeCode(): String = checkNotNull(code) { "配对串已使用" }.also { code = null }
    @Synchronized internal fun discard() { code = null }

    // getByAddress constructs an address from four bytes. It does not contact a resolver.
    internal fun address(): InetAddress = InetAddress.getByAddress(host.split('.').map { it.toInt().toByte() }.toByteArray())

    companion object {
        private const val prefix = "hoshino-pc://pair?"
        private val fields = setOf("v", "host", "port", "pin", "code")
        private val octet = Regex("0|[1-9][0-9]{0,2}")
        private val portFormat = Regex("[1-9][0-9]{0,4}")
        private val fingerprint = Regex("[0-9a-f]{64}")
        private val secret = Regex("[A-Za-z0-9_-]{43}")

        fun parse(raw: String): DesktopRemotePairing {
            // No URI normalization: reject encoded slashes, multiple authorities, Unicode lookalikes and aliases.
            require(raw.length <= 256 && raw.startsWith(prefix) && raw.all { it.code in 33..126 })
            val query = mutableMapOf<String,String>()
            raw.substring(prefix.length).split('&').forEach {
                val pair = it.split('=')
                require(pair.size == 2 && pair[0] in fields && query.put(pair[0], pair[1]) == null)
            }
            require(query.keys == fields && query["v"] == "1")
            val host = query.getValue("host")
            val parts = host.split('.')
            require(parts.size == 4 && parts.all { octet.matches(it) && it.toInt() <= 255 })
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            require(a == 127 || a == 10 || a == 172 && b in 16..31 ||
                    a == 192 && b == 168 || a == 100 && b in 64..127)
            val p = query.getValue("port")
            require(portFormat.matches(p) && p.toInt() in 1..65535)
            val pin = query.getValue("pin")
            val code = query.getValue("code")
            require(fingerprint.matches(pin) && secret.matches(code))
            return DesktopRemotePairing(host, p.toInt(), pin, code)
        }
    }
}

/** The owner-displayed SHA-256 of the exact leaf DER is the sole trust anchor, not an SPKI or a CA.
 * OkHttp's untouched standard hostname verifier independently checks the literal address against the IP SAN. */
internal class DesktopRemotePinnedTrust(pin: String) : X509TrustManager {
    private val expected = pin.also { require(it.matches(Regex("[0-9a-f]{64}"))) }
        .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        throw CertificateException("Client certificates are not supported")
    }
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("Missing peer certificate")
        if (authType.isNullOrBlank()) throw CertificateException("Missing authentication type")
        leaf.checkValidity()
        if (!MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(leaf.encoded)))
            throw CertificateException("PC identity did not match the pairing string")
    }
}

internal object DesktopRemoteProtocol {
    const val maxFrameBytes = 2 * 1024 * 1024
    const val maxWidth = 1600
    const val maxHeight = 1000
    private val signature = byteArrayOf(0x89.toByte(),80,78,71,13,10,26,10)
    private val jsonToken = """"token"\s*:\s*"([A-Za-z0-9_-]{43})"""".trimIndent()
    private val jsonInput = """"canInput"\s*:\s*(true|false)"""
    private val tokenFirst = Regex("""\s*\{\s*${jsonToken}\s*,\s*${jsonInput}\s*\}\s*""")
    private val inputFirst = Regex("""\s*\{\s*${jsonInput}\s*,\s*${jsonToken}\s*\}\s*""")

    /** A deliberately tiny allowlist of the *two* accepted, exact JSON field orderings. No unknown or duplicate keys. */
    fun readLease(text: String): Pair<String,Boolean> {
        tokenFirst.matchEntire(text)?.let { return it.groupValues[1] to (it.groupValues[2] == "true") }
        inputFirst.matchEntire(text)?.let { return it.groupValues[2] to (it.groupValues[1] == "true") }
        throw IOException("Invalid pairing reply")
    }

    /** Bound memory BEFORE bitmap decoding. Walk chunks to reject truncation, animation or trailing second images. */
    fun validatePng(bytes: ByteArray) {
        fun invalid(): Nothing = throw IOException("Invalid or oversized PNG")
        fun u32(i: Int): Long = ((bytes[i].toLong() and 255) shl 24) or
            ((bytes[i+1].toLong() and 255) shl 16) or ((bytes[i+2].toLong() and 255) shl 8) or (bytes[i+3].toLong() and 255)
        if (bytes.size !in 57..maxFrameBytes || !signature.indices.all { bytes[it] == signature[it] }) invalid()
        var cursor = 8
        var chunks = 0
        var seenPixels = false
        var endOfPixels = false
        var seenPalette = false
        var colour = -1
        while (bytes.size - cursor >= 12) {
            if (++chunks > 4096) invalid()
            val n = u32(cursor)
            if (n > bytes.size - cursor - 12) invalid()
            val size = n.toInt()
            val tag = u32(cursor + 4)
            val d = cursor + 8
            val next = cursor + size + 12
            val crc = CRC32().apply { update(bytes, cursor + 4, 4 + size) }.value
            if (crc != u32(d + size)) invalid()
            if (cursor == 8 && tag != 0x49484452L) invalid()
            // Only IHDR, IDAT, PLTE, tRNS and IEND are needed for this private PNG transport.
            // In particular, no arbitrarily compressed ICC profiles, text, EXIF or animated frame controls.
            when(tag) {
                0x49484452L -> { // IHDR
                    if (cursor != 8 || size != 13 || u32(d) !in 1L..maxWidth.toLong() || u32(d+4) !in 1L..maxHeight.toLong()) invalid()
                    val depth = bytes[d+8].toInt() and 255
                    colour = bytes[d+9].toInt() and 255
                    val depths = when(colour) { 0 -> setOf(1,2,4,8,16); 2,4,6 -> setOf(8,16); 3 -> setOf(1,2,4,8); else -> emptySet() }
                    if (depth !in depths || bytes[d+10] != 0.toByte() || bytes[d+11] != 0.toByte() || bytes[d+12].toInt() !in 0..1) invalid()
                }
                0x504c5445L -> { // PLTE
                    if (seenPalette || seenPixels || colour !in setOf(2,3,6) || size !in 3..768 || size % 3 != 0) invalid()
                    seenPalette = true
                }
                0x74524e53L -> if (seenPixels || size !in 1..256 || colour !in setOf(0,2,3)) invalid() // tRNS
                0x49444154L -> { // IDAT
                    if (endOfPixels || colour == 3 && !seenPalette) invalid()
                    seenPixels = true
                }
                0x49454e44L -> { // IEND
                    if (!seenPixels || size != 0 || next != bytes.size) invalid()
                    return
                }
                else -> invalid()
            }
            if (seenPixels && tag != 0x49444154L) endOfPixels = true
            cursor = next
        }
        invalid()
    }
}
