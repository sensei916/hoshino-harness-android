package app.hoshino.harness.core

import dev.hoshino.bridge.SessionClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class DesktopSession(val id: String, val title: String, val path: String, val running: Boolean)
internal data class DesktopMessage(val sequence: Int, val fromUser: Boolean, val text: String)

/** A separate view of the user's desktop host. Host data never enters the phone's local session cache. */
internal class DesktopSessions : AutoCloseable {
    private val visibleMessages = MutableStateFlow<List<DesktopMessage>>(emptyList())
    val messages = visibleMessages.asStateFlow()
    private val visibleStream = MutableStateFlow("")
    val stream = visibleStream.asStateFlow()
    private val disconnectState = MutableStateFlow(false)
    val disconnected = disconnectState.asStateFlow()
    private val streamLock = Any()
    private var selectedStream: String? = null
    private val client = SessionClient({}, { error ->
        if (error == "disconnected") disconnectState.value = true
    }, ::onFrame)

    suspend fun connect(origin: String, token: String) {
        client.connectDesktop(origin, token)
    }

    suspend fun sessions(): List<DesktopSession> {
        val items = rpc("session/list", JSONObject(), parameter = "_request").getJSONArray("items")
        return (0 until items.length()).map { index ->
            val row = items.getJSONObject(index)
            val id = row.getString("sessionId")
            val title = row.optJSONObject("projections")?.optJSONObject("values")?.optString("title").orEmpty()
            DesktopSession(id, title.ifBlank { id.take(8) }, row.optString("cwd"), row.optBoolean("running"))
        }
    }

    suspend fun create(path: String): String {
        require(path.startsWith('/') && path.length <= 2048 && path.none(Char::isISOControl)) { "请填写电脑上的绝对工作目录" }
        val id = UUID.randomUUID().toString()
        val value = rpc("session/create", JSONObject().put("cwd", path).put("sessionId", id))
        return value.optString("sessionId", id).ifBlank { id }
    }

    fun follow(id: String) = synchronized(streamLock) {
        selectedStream?.let(client::cancelStream)
        visibleMessages.value = emptyList()
        visibleStream.value = ""
        // A fresh stream ID separates late events from a previous view, including reopening the same session.
        val key = "desk:${UUID.randomUUID()}"
        selectedStream = key
        val request = JSONObject()
            .put("address", JSONObject().put("kind", "session").put("sessionId", id))
            .put("assistantStream", true)
        client.openStream(key, "session/follow", request)
    }

    suspend fun prompt(id: String, text: String) {
        require(text.isNotBlank() && text.length <= 16_000)
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", text))
        rpc("session/prompt", JSONObject().put("sessionId", id).put("requestId", UUID.randomUUID().toString())
            .put("mode", "queue").put("content", content))
    }

    private suspend fun rpc(method: String, request: JSONObject, parameter: String = "request"): JSONObject =
        client.rpcArgs(method, JSONObject().put(parameter, request), timeoutSeconds = 20) as? JSONObject ?: JSONObject()

    private fun onFrame(key: String, frame: JSONObject): Unit = synchronized(streamLock) {
        if (key != selectedStream) return@synchronized
        when (frame.optString("type")) {
            "snapshot" -> {
                val records = frame.optJSONArray("records") ?: return@synchronized
                visibleMessages.value = (0 until records.length()).asSequence()
                    .mapNotNull { records.optJSONObject(it)?.optJSONObject("event")?.let(::message) }
                    .distinctBy { it.sequence }.sortedBy { it.sequence }.toList().takeLast(120)
                visibleStream.value = ""
            }
            "event" -> {
                val event = frame.optJSONObject("event") ?: return@synchronized
                message(event)?.let { new ->
                    visibleMessages.value = (visibleMessages.value.filterNot { it.sequence == new.sequence } + new)
                        .sortedBy { it.sequence }.takeLast(120)
                }
                if (event.optString("type") in setOf("assistant/message", "assistant/attempt", "turn/end")) {
                    visibleStream.value = ""
                }
            }
            "assistant-stream" -> {
                val streamFrame = frame.optJSONObject("frame") ?: return@synchronized
                when (streamFrame.optString("type")) {
                    "start" -> visibleStream.value = ""
                    "chunk" -> streamFrame.optJSONObject("chunk")?.takeIf { it.optString("type") == "text-delta" }?.let {
                        visibleStream.value = (visibleStream.value + it.optString("text").take(32_000)).takeLast(32_000)
                    }
                }
            }
        }
        Unit
    }

    private fun message(event: JSONObject): DesktopMessage? {
        val data = event.optJSONObject("data") ?: return null
        val sequence = event.optInt("seq", -1)
        if (sequence < 0) return null
        val fromUser = when (event.optString("type")) {
            "user/message" -> true
            "assistant/message" -> false
            else -> return null
        }
        if (fromUser && data.optJSONObject("source")?.optString("kind") != "user") return null
        val content = (if (fromUser) data else data.optJSONObject("message"))?.optJSONArray("content") ?: return null
        val text = (0 until content.length()).asSequence()
            .mapNotNull { content.optJSONObject(it)?.takeIf { block -> block.optString("type") == "text" }?.optString("text") }
            .joinToString("\n\n").take(32_000).takeIf { it.isNotBlank() } ?: return null
        return DesktopMessage(sequence, fromUser, text)
    }

    override fun close() = client.close()
}
