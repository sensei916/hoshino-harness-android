package app.hoshino.harness.phone

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path

/** Preview only. Never composited into an ImageReader, OCR input or tool attachment. */
internal class GuideScene(val display: Int, val generation: Long, val x: Int, val y: Int, val teaching: Boolean, val dispatch: Boolean = false) {
    fun draw(canvas: Canvas, d: AgentDisplay, transform: PreviewTransform, density: Float, track: CursorTrack): Boolean {
        if (d.displayId != display || d.generation != generation) return false
        val (cx,cy) = transform.toView(x,y)
        val frame = track.frame(this,transform,density,android.os.SystemClock.uptimeMillis(),
            android.animation.ValueAnimator.areAnimatorsEnabled())
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val save = canvas.save()
        try {
            val v = transform.viewport
            canvas.clipRect(v.x,v.y,v.x+v.w,v.y+v.h)
            canvas.translate(cx,cy)
            canvas.scale(density,density)
            p.color = if (teaching) 0xffffbc45.toInt() else 0xff3ce3ce.toInt()
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2.5f
            canvas.drawCircle(0f,0f,if (teaching) 22f else 11f,p)
            frame.pulse?.let { p.alpha = ((1f-it)*220).toInt(); canvas.drawCircle(0f,0f,11f+14f*it,p) }
            canvas.translate((frame.x-cx)/density,(frame.y-cy)/density)
            canvas.scale(14f/22f,14f/22f)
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
        return frame.moving
    }
}
