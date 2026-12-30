package app.hoshino.harness.phone

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/** Preview only. Never composited into an ImageReader, OCR input or tool attachment. */
internal class GuideScene(val display: Int, val generation: Long, val x: Int, val y: Int, val teaching: Boolean, val dispatch: Boolean = false) {
    fun draw(canvas: Canvas, d: AgentDisplay, transform: PreviewTransform, density: Float, track: CursorTrack): Boolean {
        if (d.displayId != display || d.generation != generation) return false
        val animate = android.animation.ValueAnimator.areAnimatorsEnabled()
        val frame = track.frame(this, transform, density, android.os.SystemClock.uptimeMillis(), animate)
        paint(canvas, transform.viewport, density, frame, !animate)
        return frame.moving
    }

    internal fun paint(canvas: Canvas, v: PxRect, density: Float, frame: CursorTrack.Frame, reduced: Boolean) {
        val save = canvas.save()
        try {
            canvas.clipRect(v.x, v.y, v.x + v.w, v.y + v.h)
            val clip = canvas.clipBounds
            canvas.translate(frame.x, frame.y)
            canvas.scale(density, density)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xff14202b.toInt()
                strokeJoin = Paint.Join.ROUND
                style = Paint.Style.STROKE
            }
            if (teaching) {
                p.strokeWidth = 2.5f
                canvas.drawCircle(0f, 0f, 7f, p)
                p.color = 0xffffc354.toInt()
                p.strokeWidth = 1.5f
                canvas.drawCircle(0f, 0f, 7f, p)
                return
            }
            // The tip stays on the injected pixel, even at a cropped preview's right or bottom edge.
            val pressed = frame.pulse != null || reduced && dispatch
            val size = if (pressed && !reduced) 0.82f else 1f
            canvas.scale(
                if (clip.right - frame.x < 10 * density) -size else size,
                if (clip.bottom - frame.y < 12 * density) -size else size,
            )
            p.strokeWidth = 1.8f
            canvas.drawPath(arrow, p)
            p.color = if (pressed) 0xff49e3c5.toInt() else android.graphics.Color.WHITE
            p.style = Paint.Style.FILL
            canvas.drawPath(arrow, p)
        } finally { canvas.restoreToCount(save) }
    }

    private companion object {
        val arrow by lazy {
            Path().apply {
                moveTo(0f, 0f)
                lineTo(1.2f, 9.6f)
                lineTo(3.9f, 7.2f)
                lineTo(6f, 11f)
                lineTo(7.8f, 10f)
                lineTo(5.7f, 6.3f)
                lineTo(9f, 6f)
                close()
            }
        }
    }
}
