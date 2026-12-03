package app.hoshino.harness.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

internal data class McpPreviewSource(val title: String, val server: String, val uri: String, val tool: String, val interactive: Boolean) {
    fun request() = JSONObject().put("server", server).put("uri", uri).put("tool", tool)
}

internal object McpPreview {
    val pinned = MutableStateFlow<McpPreviewSource?>(null)

    suspend fun request(operation: String, body: JSONObject): JSONObject {
        val client = Hoshino.client as? DshHarnessClient ?: error("内核未连接")
        return client.m2Control("mcp", body.put("op", operation))
    }

    fun decodeImage(frame: JSONObject, maxSide: Int = 2048): Bitmap? {
        if (frame.optString("kind") != "image" || frame.optString("mime") !in setOf("image/png","image/jpeg","image/webp")) return null
        val encoded = frame.optString("data")
        if (encoded.length !in 1..1_400_000) return null
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
