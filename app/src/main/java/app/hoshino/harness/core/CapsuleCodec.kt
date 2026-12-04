package app.hoshino.harness.core

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Versioned, password-protected stream. Every record and the end marker are authenticated. */
internal object CapsuleCodec {
    private val magic = "HOSHCAP1".toByteArray(Charsets.US_ASCII)
    private const val HEADER_BYTES = 32
    private const val BLOCK_BYTES = 64 * 1024
    private const val TAG_BYTES = 16
    private const val LIMIT = 512L * 1024 * 1024
    private const val ROUNDS = 600_000

    fun seal(source: InputStream, target: OutputStream, password: CharArray) {
        val header = ByteArray(HEADER_BYTES)
        SecureRandom().nextBytes(header)
        magic.copyInto(header)
        val key = key(password, header)
        val output = DataOutputStream(target)
        output.write(header)
        val buffer = ByteArray(BLOCK_BYTES)
        var index = 0
        var total = 0L
        try {
            while (true) {
                val read = source.read(buffer)
                if (read == 0) continue
                val size = read.coerceAtLeast(0)
                total += size
                require(total <= LIMIT) { "备份超过 512 MiB" }
                output.writeInt(size)
                val encrypted = cipher(Cipher.ENCRYPT_MODE, header, key, index++, size).doFinal(buffer, 0, size)
                output.write(encrypted)
                if (size == 0) break
            }
            output.flush()
        } finally { buffer.fill(0) }
    }

    /** The caller must stage output and only apply it after this function returns successfully. */
    fun open(source: InputStream, staging: OutputStream, password: CharArray) {
        val input = DataInputStream(source)
        val header = ByteArray(HEADER_BYTES).also(input::readFully)
        require(header.copyOfRange(0, magic.size).contentEquals(magic)) { "无法识别这个配置胶囊" }
        val key = key(password, header)
        var index = 0
        var total = 0L
        while (true) {
            val size = input.readInt()
            require(size in 0..BLOCK_BYTES)
            total += size
            require(total <= LIMIT) { "备份超过 512 MiB" }
            val record = ByteArray(size + TAG_BYTES).also(input::readFully)
            val bytes = cipher(Cipher.DECRYPT_MODE, header, key, index++, size).doFinal(record)
            try {
                if (size == 0) {
                    require(input.read() == -1) { "配置胶囊包含多余数据" }
                    staging.flush()
                    return
                }
                staging.write(bytes)
            } finally { bytes.fill(0) }
        }
    }

    private fun key(password: CharArray, header: ByteArray): SecretKeySpec {
        require(password.size in 8..128) { "口令需要 8 到 128 个字符" }
        val spec = PBEKeySpec(password, header.copyOfRange(8, 24), ROUNDS, 256)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return try { SecretKeySpec(bytes, "AES") } finally { bytes.fill(0) }
        } finally { spec.clearPassword() }
    }

    private fun cipher(mode: Int, header: ByteArray, key: SecretKeySpec, index: Int, size: Int): Cipher {
        val nonce = ByteBuffer.allocate(12).put(header, 24, 8).putInt(index).array()
        val record = ByteBuffer.allocate(8).putInt(index).putInt(size).array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, nonce))
            updateAAD(header)
            updateAAD(record)
        }
    }
}
