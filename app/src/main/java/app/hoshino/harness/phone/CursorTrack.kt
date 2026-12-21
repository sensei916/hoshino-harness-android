package app.hoshino.harness.phone

import kotlin.math.hypot

/** View-local clock. The input path never waits for a draw, frame callback or animator. */
internal class CursorTrack {
    data class Frame(val x: Float, val y: Float, val pulse: Float?, val moving: Boolean)
    private var last: GuideScene? = null
    private var transform: PreviewTransform? = null
    private var start = 0L
    private var duration = 0f
    private var x = 0f
    private var y = 0f
    private var fromX = 0f
    private var fromY = 0f

    fun frame(mark: GuideScene, view: PreviewTransform, density: Float, ms: Long, animate: Boolean): Frame {
        val (tx,ty) = view.toView(mark.x,mark.y)
        if (mark !== last || transform != view) {
            val old = last
            val resume = transform == view && old?.display == mark.display && old.generation == mark.generation
            fromX = if (resume) x else view.viewW/2f
            fromY = if (resume) y else view.viewH/2f
            start = ms
            duration = (40f + 0.14f*hypot(tx-fromX,ty-fromY)/density.coerceAtLeast(0.1f)).coerceIn(32f,180f)
            transform = view
            last = mark
        }
        val elapsed = (ms-start).coerceAtLeast(0)
        val t = if (animate && !mark.dispatch) (elapsed/duration).coerceIn(0f,1f) else 1f
        val rest = (1f-t)*(1f-t)*(1f-t)
        x = tx+(fromX-tx)*rest
        y = ty+(fromY-ty)*rest
        val pulse = if (animate && mark.dispatch && elapsed < 120) elapsed/120f else null
        return Frame(x,y,pulse,t < 1 || pulse != null)
    }
}
