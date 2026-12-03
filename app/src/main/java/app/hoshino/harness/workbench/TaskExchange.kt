package app.hoshino.harness.workbench

import android.content.Context
import dev.hoshino.bridge.ProviderStore
import org.json.JSONObject
import java.io.InputStream
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal data class PairedTask(val id: String, val prompt: String, val expiresAt: Long)

/** A user can carry these files between their own devices using any shared folder or file transfer. */
internal class TaskExchange(context: Context) {
    private val vault = ProviderStore(context)
    private val settings = context.getSharedPreferences("paired-files", Context.MODE_PRIVATE)
    fun paired(): Boolean = vault.hasSecret(KeyName)

    fun generatePairingKey(): String {
        val pairing = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        vault.putSecret(KeyName, pairing)
        return pairing
    }

    fun unpair() = vault.removeSecret(KeyName)

    fun read(input: InputStream): PairedTask {
        val json = open(input.capped(MaxPacket), key())
        require(json.optString("kind") == "task") { "这个文件不是发给手机的任务" }
        val task = PairedTask(json.getString("id"), json.getString("text"), json.getLong("expiresAt"))
        require(UUID.fromString(task.id).toString() == task.id && task.prompt.isNotBlank() && task.prompt.length <= 8_000)
        validate(task)
        return task
    }

    private fun validate(task: PairedTask) {
        val now = System.currentTimeMillis()
        require(task.expiresAt > now && task.expiresAt - now <= MaxLifetimeMillis) { "任务已过期或有效期不正确" }
        require(settings.getLong("received.${task.id}", 0L) <= now) { "这个任务已导入过" }
    }

    fun accept(task: PairedTask, receipt: String? = null) = synchronized(replayLock) {
        validate(task)
        val now = System.currentTimeMillis()
        val received = settings.all.filterKeys { it.startsWith("received.") }.mapValues { (_, value) -> value as? Long ?: 0L }
        require(received.values.count { it > now } < 256) { "待过期的任务记录已满" }
        val edit = settings.edit().putLong("received.${task.id}", task.expiresAt).putString("last", task.id)
        if (receipt != null) {
            require(receipt.matches(Regex("[a-f0-9]{64}")))
            edit.putString("mailbox-ack", receipt)
        }
        received.filterValues { it <= now }.keys.forEach(edit::remove)
        check(edit.commit())
    }

    fun pendingMailboxAck(): String = settings.getString("mailbox-ack", "").orEmpty()
    fun clearMailboxAck(id: String) = synchronized(replayLock) {
        if (pendingMailboxAck() == id) check(settings.edit().remove("mailbox-ack").commit())
    }

    fun latestTask(): String = settings.getString("last", "").orEmpty()

    fun result(id: String, text: String, image: ByteArray?, mime: String?): ByteArray {
        require(UUID.fromString(id).toString() == id && text.length <= 60_000 && (text.isNotBlank() || image != null))
        val payload = JSONObject().put("kind", "result").put("id", id).put("text", vault.redact(text))
        if (image != null) {
            require(image.isNotEmpty() && image.size <= MaxImage && mime in setOf("image/png", "image/jpeg", "image/webp"))
            payload.put("image", JSONObject().put("mime", mime).put("data", Base64.getEncoder().encodeToString(image)))
        }
        return seal(payload, key())
    }

    private fun key(): ByteArray {
        val value = requireNotNull(vault.resolve(KeyName)) { "请先创建配对密钥" }
        return Base64.getUrlDecoder().decode(value).also { require(it.size == 32) }
    }

    companion object {
        private const val KeyName = "PAIRED_TASK_FILE_KEY"
        private const val MaxLifetimeMillis = 24 * 60 * 60 * 1_000L
        private const val MaxPacket = 3 * 1024 * 1024
        const val MaxImage = 2 * 1024 * 1024
        private val magic = "HOSHINO1".toByteArray(Charsets.US_ASCII)
        private val random = SecureRandom()
        private val replayLock = Any()

        internal fun seal(json: JSONObject, key: ByteArray): ByteArray {
            val nonce = ByteArray(12).also(random::nextBytes)
            val cipher = cipher(Cipher.ENCRYPT_MODE, nonce, key)
            return magic + nonce + cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
        }

        internal fun open(packet: ByteArray, key: ByteArray): JSONObject {
            require(packet.size in 36..MaxPacket && packet.copyOfRange(0, 8).contentEquals(magic))
            val cipher = cipher(Cipher.DECRYPT_MODE, packet.copyOfRange(8, 20), key)
            return JSONObject(cipher.doFinal(packet, 20, packet.size - 20).toString(Charsets.UTF_8))
        }

        private fun cipher(mode: Int, nonce: ByteArray, key: ByteArray): Cipher =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                updateAAD(magic)
            }
    }
}

internal fun InputStream.capped(maximum: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(out.size() + count <= maximum) { "文件过大" }
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}
