package app.hoshino.harness.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF

/** The same element references used by the semantic view, painted only on the requested screenshot. */
internal object ScreenMarkers {
    fun draw(image: Bitmap, snapshot: ScreenSnapshot): Bitmap {
        val nodes = snapshot.elements.filter { it.enabled && (it.interactive || it.ocr) && it.ref.isNotBlank() }.take(24)
        if (nodes.isEmpty()) return image
        val annotated = image.copy(Bitmap.Config.ARGB_8888, true) ?: return image
        val canvas = Canvas(annotated)
        val height = (minOf(image.width, image.height) / 26f).coerceIn(14f, 20f)
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 16, 31, 48) }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = height * 0.72f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val centres = nodes.map { node ->
            val (x, y) = TapGeometry.center(node, snapshot.width, snapshot.height) ?: return@map null
            (x + .5f) * image.width / snapshot.width to (y + .5f) * image.height / snapshot.height
        }
        val occupied = mutableListOf<RectF>()
        for ((i, node) in nodes.withIndex()) {
            val (cx, cy) = centres[i] ?: continue
            val width = text.measureText(node.ref) + height * 0.46f
            val gap = height * 0.55f
            fun badge(x: Float, y: Float) = RectF(x, y, x + width, y + height)
            val box = listOf(
                badge(cx - width / 2, cy - height - gap), badge(cx + gap, cy - height / 2),
                badge(cx - width - gap, cy - height / 2), badge(cx - width / 2, cy + gap),
            ).firstOrNull { b ->
                b.left >= 0 && b.top >= 0 && b.right <= image.width && b.bottom <= image.height &&
                    occupied.none { RectF.intersects(it, b) } && centres.none { it != null && b.contains(it.first, it.second) }
            } ?: continue
            occupied += box
            canvas.drawRoundRect(box, 3f, 3f, background)
            canvas.drawText(node.ref, box.left + height * 0.23f, box.top + height * 0.76f, text)
        }
        return annotated
    }
}
