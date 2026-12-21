package app.hoshino.harness.phone

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/** Preview only. Never composited into an ImageReader, OCR input or tool attachment. */
internal class GuideScene(val display: Int, val generation: Long, val x: Int, val y: Int, val teaching: Boolean) {
    fun draw(canvas: Canvas, d: AgentDisplay, transform: PreviewTransform, density: Float) {
        if (d.displayId != display || d.generation != generation) return
        val (cx,cy) = transform.toView(x,y)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val save = canvas.save()
        try {
            canvas.translate(cx,cy)
            canvas.scale(density,density)
            p.color = if (teaching) 0xffffbc45.toInt() else 0xff3ce3ce.toInt()
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2.5f
            canvas.drawCircle(0f,0f,if (teaching) 22f else 11f,p)
            val arrow = Path().apply {
                moveTo(0f,0f); lineTo(3f,20f); lineTo(8f,14f)
                lineTo(13f,22f); lineTo(17f,19f); lineTo(12f,11f); lineTo(20f,10f); close()
            }
            p.color = android.graphics.Color.BLACK
            canvas.drawPath(arrow,p)
            p.color = android.graphics.Color.WHITE
            p.style = Paint.Style.FILL
            canvas.drawPath(arrow,p)
        } finally { canvas.restoreToCount(save) }
    }
}
