package app.hoshino.harness.workbench

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.hoshino.harness.core.DshHarnessClient
import app.hoshino.harness.core.Hoshino
import app.hoshino.harness.core.KernelKeepAlive
import app.hoshino.harness.core.M2Notifications
import dev.hoshino.bridge.ProviderStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.TimeUnit

internal data class MailboxOffer(val task: PairedTask, val receipt: String)

/** Exchanges encrypted packets with an endpoint owned and explicitly enabled by the user. */
internal class PeerMailbox(private val context: Context) {
    private val settings = context.getSharedPreferences("peer-mailbox", Context.MODE_PRIVATE)
    private val vault = ProviderStore(context)
    fun address(): String = settings.getString("address", "").orEmpty()
    fun automatic(): Boolean = settings.getBoolean("automatic", false)

    fun configure(rawAddress: String, token: String, automatic: Boolean) {
        val address = rawAddress.trim().trimEnd('/')
        if (address.isNotEmpty()) endpoint(address)
        require(token.isEmpty() || token.matches(Regex("[A-Za-z0-9._~-]{24,512}"))) { "访问令牌格式不正确" }
        val previousAddress = address()
        if (token.isNotEmpty() && address.isNotBlank()) vault.putSecret(secret(address), token)
        check(settings.edit().putString("address", address).putBoolean("automatic", automatic && address.isNotEmpty()).commit())
        if (previousAddress.isNotEmpty() && previousAddress != address) vault.removeSecret(secret(previousAddress))
        val work = WorkManager.getInstance(context)
        if (automatic()) {
            val request = PeriodicWorkRequestBuilder<PeerMailboxWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            work.enqueueUniquePeriodicWork(WorkerName, ExistingPeriodicWorkPolicy.UPDATE, request)
        } else work.cancelUniqueWork(WorkerName)
    }

    fun clear() {
        configure("", "", false)
    }

    suspend fun getTask(exchange: TaskExchange): MailboxOffer? = withContext(Dispatchers.IO) {
        request("GET", "task") { connection ->
            when (connection.responseCode) {
                204 -> null
                200 -> {
                    val receipt = connection.getHeaderField("X-Hoshino-Receipt")
                    require(receipt?.matches(Receipt) == true) { "收件凭证不正确" }
                    MailboxOffer(connection.inputStream.use(exchange::read), receipt)
                }
                else -> error("无法读取配对收件箱")
            }
        }
    }

    suspend fun acknowledge(receipt: String) = withContext(Dispatchers.IO) {
        require(receipt.matches(Receipt))
        request("DELETE", "task/$receipt") { check(it.responseCode in listOf(204, 404, 409)) { "无法确认收件" } }
    }

    suspend fun returnResult(packet: ByteArray) = withContext(Dispatchers.IO) {
        request("POST", "result") { connection ->
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/octet-stream")
            connection.setFixedLengthStreamingMode(packet.size)
            connection.outputStream.use { it.write(packet) }
            check(connection.responseCode in 200..299) { "对端未接受结果" }
        }
    }

    private fun <T> request(method: String, path: String, perform: (HttpURLConnection) -> T): T {
        val root = endpoint(address())
        val connection = URI(root.toString().trimEnd('/') + "/" + path).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 6_000
            connection.readTimeout = 12_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            vault.resolve(secret(root.toString()))?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
            return perform(connection)
        } finally { connection.disconnect() }
    }

    companion object {
        private const val WorkerName = "paired-peer-mailbox"
        private val Receipt = Regex("[a-f0-9]{64}")
        private fun secret(address: String): String {
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(address.encodeToByteArray())
            return "HOSHINO_PAIRED_MAILBOX_" + hash.take(12).joinToString("") { "%02X".format(it) }
        }
        internal fun endpoint(value: String): URI = URI(value).also {
            val loopback = it.host in setOf("127.0.0.1", "::1", "[::1]", "localhost")
            require((it.scheme == "https" || loopback && it.scheme == "http") &&
                it.host != null && it.userInfo == null && it.rawQuery == null && it.rawFragment == null) {
                "请使用自己的 HTTPS 地址，或用 SSH 隧道连接本机地址"
            }
        }
    }
}

class PeerMailboxWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        val mailbox = PeerMailbox(context)
        val exchange = TaskExchange(context)
        if (!mailbox.automatic() || !exchange.paired() || KernelKeepAlive.userStopped(context)) return Result.success()
        return try {
            val retryAck = exchange.pendingMailboxAck()
            if (retryAck.isNotBlank()) {
                mailbox.acknowledge(retryAck)
                exchange.clearMailboxAck(retryAck)
            }
            val offered = mailbox.getTask(exchange) ?: return Result.success()
            val incoming = offered.task
            val client = Hoshino.client as? DshHarnessClient ?: return Result.retry()
            val model = client.routing.value.main ?: return Result.retry()
            if (!mailbox.automatic()) return Result.success()
            val rule = LocalTrigger(name = "电脑发来的任务", prompt = incoming.prompt, model = model)
            client.dispatchLocalRule(rule, incoming.id)
            exchange.accept(incoming, offered.receipt)
            mailbox.acknowledge(offered.receipt)
            exchange.clearMailboxAck(offered.receipt)
            Result.success()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (runAttemptCount < 2) Result.retry() else {
                M2Notifications.post(context, "配对收件箱未处理", "可打开跨设备派单检查电脑连接。")
                Result.success()
            }
        }
    }
}
