package app.hoshino.harness.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

internal data class McpPreviewSource(val title: String, val server: String, val uri: String, val tool: String, val interactive: Boolean) {
    fun request() = JSONObject().put("server", server).put("uri", uri).put("tool", tool)
}

internal object McpPreview {
    val pinned = MutableStateFlow<McpPreviewSource?>(null)
    val liveSource = MutableStateFlow<McpPreviewSource?>(null)
    const val WAKE_PROFILE = "lifecycle.profile"
    data class WakeProgress(val phase: String, val startedAt: Long)
    val waking = MutableStateFlow<Map<String, WakeProgress>>(emptyMap())

    fun wakeProgress(server: String, phase: String) {
        waking.update { all ->
            if (phase !in setOf("probing", "waking", "connecting", "sleeping")) all - server
            else all + (server to WakeProgress(phase, all[server]?.startedAt ?: android.os.SystemClock.elapsedRealtime()))
        }
    }

    fun receiveSource(value: JSONObject) {
        val tool = value.getString("tool")
        val server = value.getString("server")
        val uri = value.getString("uri")
        require(tool.length in 1..64 && server.length in 1..32 && uri.length in 1..2048)
        liveSource.value = McpPreviewSource(value.optString("title").take(80).ifBlank { server }, server, uri, tool, value.optBoolean("interactive"))
    }

    suspend fun request(operation: String, body: JSONObject): JSONObject {
        val client = Hoshino.client as? DshHarnessClient ?: error("内核未连接")
        return client.m2Control("mcp", body.put("op", operation))
    }

    data class CanvasImage(val bitmap: Bitmap, val width: Int, val height: Int)

    fun decodeImage(frame: JSONObject, maxSide: Int = 2048): Bitmap? = decodeCanvasImage(frame, maxSide)?.bitmap

    fun decodeCanvasImage(frame: JSONObject, maxSide: Int): CanvasImage? {
        if (frame.optString("kind") != "image" || frame.optString("mime") !in setOf("image/png","image/jpeg","image/webp")) return null
        val encoded = frame.optString("data")
        if (encoded.length !in 1..1_400_000) return null
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        return CanvasImage(bitmap, bounds.outWidth, bounds.outHeight)
    }
}
