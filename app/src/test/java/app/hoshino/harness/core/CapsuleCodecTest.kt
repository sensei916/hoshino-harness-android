package app.hoshino.harness.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CapsuleCodecTest {
    private val password = "test capsule phrase".toCharArray()

    @Test fun authenticatedRecordsRestoreAcrossMultipleBlocks() {
        val original = ByteArray(131_077) { (it % 251).toByte() }
        val encoded = ByteArrayOutputStream()
        CapsuleCodec.seal(ByteArrayInputStream(original), encoded, password)
        val restored = ByteArrayOutputStream()
        CapsuleCodec.open(ByteArrayInputStream(encoded.toByteArray()), restored, password)
        assertArrayEquals(original, restored.toByteArray())
    }

    @Test fun refusesWrongPasswordDamagedRecordAndMissingTerminator() {
        val encoded = ByteArrayOutputStream()
        CapsuleCodec.seal(ByteArrayInputStream("protected".toByteArray()), encoded, password)
        val original = encoded.toByteArray()
        val damaged = original.clone().apply { this[38] = (this[38].toInt() xor 1).toByte() }
        fun reject(data: ByteArray, secret: CharArray) {
            assertThrows(Exception::class.java) {
                CapsuleCodec.open(ByteArrayInputStream(data), ByteArrayOutputStream(), secret)
            }
        }
        reject(original, "a different phrase".toCharArray())
        reject(damaged, password)
        reject(original.copyOf(original.size - 1), password)
    }
}
