package app.hoshino.harness.core

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The Android Keystore key never leaves the device. Legacy JSON is rewritten atomically after validation. */
internal class DeviceEncryptedFile(file: File, private val alias: String) {
    private val storage = AtomicFile(file)

    fun read(validateLegacy: (ByteArray) -> Unit): ByteArray? {
        val bytes = try { storage.readFully() } catch (_: FileNotFoundException) { return null }
        if (!bytes.take(Magic.size).toByteArray().contentEquals(Magic)) {
            validateLegacy(bytes)
            write(bytes)
            return bytes
        }
        require(bytes.size >= Magic.size + 12 + 16) { "设备本地记录不完整" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val nonce = bytes.copyOfRange(Magic.size, Magic.size + 12)
        cipher.init(Cipher.DECRYPT_MODE, key(alias), GCMParameterSpec(128, nonce))
        cipher.updateAAD(Magic)
        return cipher.doFinal(bytes, Magic.size + 12, bytes.size - Magic.size - 12)
    }

    fun write(bytes: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(alias))
        cipher.updateAAD(Magic)
        val encoded = Magic + cipher.iv + cipher.doFinal(bytes)
        val stream = storage.startWrite()
        try {
            stream.write(encoded)
            storage.finishWrite(stream)
        } catch (failure: Exception) {
            storage.failWrite(stream)
            throw failure
        }
    }

    companion object {
        private val Magic = "HOSHINO-LOCAL1".encodeToByteArray()

        @Synchronized private fun key(alias: String): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            return (store.getKey(alias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
        }
    }
}
