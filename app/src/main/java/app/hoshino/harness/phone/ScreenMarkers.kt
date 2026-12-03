package app.hoshino.harness.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/** The same element references used by the semantic view, painted only on the requested screenshot. */
internal object ScreenMarkers {
    fun draw(image: Bitmap, snapshot: ScreenSnapshot): Bitmap {
        val nodes = snapshot.elements.filter { it.enabled && (it.interactive || it.ocr) && it.ref.isNotBlank() }.take(24)
        if (nodes.isEmpty()) return image
        val annotated = image.copy(Bitmap.Config.ARGB_8888, true) ?: return image
        val canvas = Canvas(annotated)
        val height = (minOf(image.width, image.height) / 20f).coerceIn(16f, 34f)
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(16, 31, 64) }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = height * 0.63f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        for (node in nodes) {
            val width = text.measureText(node.ref) + height * 0.55f
            val x = (node.cx / 999f * image.width - width / 2).coerceIn(0f, (image.width - width).coerceAtLeast(0f))
            val y = (node.cy / 999f * image.height - height / 2).coerceIn(0f, (image.height - height).coerceAtLeast(0f))
            canvas.drawRoundRect(x, y, x + width, y + height, 4f, 4f, background)
            canvas.drawText(node.ref, x + height * 0.27f, y + height * 0.73f, text)
        }
        return annotated
    }
}
