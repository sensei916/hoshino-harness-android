package app.hoshino.harness.core

import android.content.Context
import android.net.Uri
import app.hoshino.harness.connectors.ConnectorStore
import app.hoshino.harness.mcp.McpStore
import app.hoshino.harness.workbench.LocalTriggers
import app.hoshino.harness.workbench.LocalWorkbench
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.OutputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer

internal object PortableCapsule {
    private const val MAX_METADATA = 12 * 1024 * 1024
    private val snapshotPrefs = listOf("tweak-batches", "component_changes", "tuning_profile")

    private fun snapshot(context: Context): JSONObject = JSONObject()
        .put("memory", LocalWorkbench.of(context).capsuleData())
        .put("mcp", McpStore.of(context).capsuleData())
        .put("connectors", ConnectorStore.of(context).capsuleData())
        .put("automation", LocalTriggers.of(context).capsuleData())
        .put("firewall", app.hoshino.harness.phone.LocalFirewall.prefs(context).getString("rules", "[]"))
        .put("tweaks", JSONObject().apply {
            snapshotPrefs.forEach { name ->
                put(name, context.getSharedPreferences(name, Context.MODE_PRIVATE).getString("snapshot", null) ?: JSONObject.NULL)
            }
        })

    private fun apply(context: Context, data: JSONObject) {
        LocalWorkbench.of(context).restoreCapsule(data.getJSONObject("memory"))
        McpStore.of(context).restoreCapsule(data.getJSONObject("mcp"))
        ConnectorStore.of(context).restoreCapsule(data.getJSONObject("connectors"))
        LocalTriggers.of(context).restoreCapsule(data.getJSONArray("automation"))
        data.optString("firewall").takeIf { it.isNotBlank() }?.let { rules ->
            require(rules.length <= 32_768)
            check(app.hoshino.harness.phone.LocalFirewall.prefs(context).edit().putString("rules", rules).commit())
        }
        val tweaks = data.getJSONObject("tweaks")
        for (name in snapshotPrefs) {
            val edit = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            if (tweaks.isNull(name)) edit.remove("snapshot") else edit.putString("snapshot", tweaks.getString(name))
            check(edit.commit()) { "调整记录未恢复" }
        }
    }

    private suspend fun backup(context: Context, client: DshHarnessClient): File {
        val result = client.m2Control("backup", JSONObject().put("private", true))
        val name = result.getString("path").substringAfterLast('/')
        require(name.matches(Regex("Hoshino-backup-[0-9]+\\.zip")))
        return File(context.filesDir, "hoshino/.capsule-cache/$name").also { check(it.isFile) }
    }

    suspend fun export(context: Context, client: DshHarnessClient, uri: Uri, password: CharArray) {
        check(client.sessions.value.none { it.running }) { "请先暂停运行中的会话" }
        val archive = backup(context, client)
        try {
            withContext(Dispatchers.IO) {
                val metadata = snapshot(context).toString().toByteArray(Charsets.UTF_8)
                try {
                    require(metadata.size in 1..MAX_METADATA)
                    val length = ByteBuffer.allocate(4).putInt(metadata.size).array()
                    val source = SequenceInputStream(ByteArrayInputStream(length), ByteArrayInputStream(metadata))
                    SequenceInputStream(source, archive.inputStream().buffered()).use { input ->
                        requireNotNull(context.contentResolver.openOutputStream(uri, "w")).use { output ->
                            CapsuleCodec.seal(input, output, password)
                        }
                    }
                } finally { metadata.fill(0) }
            }
        } finally { archive.delete() }
    }

    suspend fun restore(context: Context, client: DshHarnessClient, uri: Uri, password: CharArray) {
        check(client.sessions.value.none { it.running }) { "请先暂停运行中的会话" }
        val staged = File.createTempFile("hoshino-capsule-", ".zip", context.cacheDir)
        try {
            val data = withContext(Dispatchers.IO) {
                staged.outputStream().buffered().use { archive ->
                    val collector = CapsulePayload(archive)
                    try {
                        requireNotNull(context.contentResolver.openInputStream(uri)).buffered().use { input ->
                            CapsuleCodec.open(input, collector, password)
                        }
                        collector.metadata()
                    } finally { collector.clear() }
                }
            }
            val before = withContext(Dispatchers.IO) { snapshot(context) }
            val safety = backup(context, client)
            withContext(NonCancellable) {
                client.closeForRestore()
                try {
                    client.m2.restoreArchive(staged)
                    withContext(Dispatchers.IO) { apply(context, data) }
                } catch (issue: Exception) {
                    val recovered = runCatching {
                        client.m2.restoreArchive(safety)
                        withContext(Dispatchers.IO) { apply(context, before) }
                    }.isSuccess
                    client.startKernel()
                    if (recovered) safety.delete()
                    throw IllegalStateException(if (recovered) "恢复失败，已重新载入原有备份" else "恢复失败，已保留原有备份", issue)
                }
                safety.delete()
                client.disposeAfterRestore()
                Hoshino.client = DshHarnessClient(context.applicationContext)
                Hoshino.resetStore()
                (Hoshino.client as DshHarnessClient).startKernel()
            }
        } finally { staged.delete() }
    }

    private class CapsulePayload(private val archive: OutputStream) : OutputStream() {
        private val length = ByteArray(4)
        private var position = 0
        private var body: ByteArray? = null

        override fun write(value: Int) = write(byteArrayOf(value.toByte()))

        override fun write(source: ByteArray, offset: Int, count: Int) {
            var start = offset
            val end = start + count
            if (position < length.size) {
                val take = minOf(length.size - position, end - start)
                source.copyInto(length, position, start, start + take)
                start += take
                position += take
                if (position == length.size) {
                    val amount = ByteBuffer.wrap(length).int
                    require(amount in 1..MAX_METADATA) { "配置数据超出大小限制" }
                    body = ByteArray(amount)
                }
            }
            body?.let { metadata ->
                val relative = position - length.size
                val take = minOf(metadata.size - relative, end - start)
                source.copyInto(metadata, relative, start, start + take)
                start += take
                position += take
            }
            if (start < end) archive.write(source, start, end - start)
        }

        fun metadata(): JSONObject {
            val data = requireNotNull(body)
            require(position == length.size + data.size) { "配置胶囊不完整" }
            return JSONObject(data.decodeToString())
        }

        fun clear() { body?.fill(0) }
    }
}
