package app.hoshino.harness.appearance

import android.animation.ValueAnimator
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/** The native View already forwards its pointer location to the background Drawable.
 * No OnTouchListener, no secondary dispatch, no Window readback; stock ripple and clicks stay intact. */
internal class GlassNativeLight {
    var aim = GlassAim.Rest
        private set
    private var x = Float.NaN
    private var y = Float.NaN
    private var last = -1L
    private var exposure = 0f
    private var pressed = false

    fun setPoint(px: Float, py: Float): Boolean {
        if (!px.isFinite() || !py.isFinite() || (px == x && py == y)) return false
        x = px; y = py
        return pressed || exposure > 0f
    }
    fun state(values: IntArray): Boolean {
        if (android.R.attr.state_enabled !in values) {
            val changed = pressed || exposure != 0f
            pressed = false; clear(); x = Float.NaN; y = Float.NaN
            return changed
        }
        return setActive(android.R.attr.state_pressed in values || android.R.attr.state_hovered in values)
    }
    fun setActive(next: Boolean): Boolean {
        if (next == pressed) return false
        pressed = next
        return true
    }
    fun clear() { aim = GlassAim.Rest; exposure = 0f; last = -1L }
    fun sample(cx: Float, cy: Float, now: Long, allow: Boolean): Boolean {
        if (!allow || !x.isFinite() || !y.isFinite()) { clear(); return false }
        val target = if (pressed) 1f else 0f
        if (exposure != target) {
            val dt = if (last < 0) 1f / 60f else (now - last).coerceAtLeast(0L) / 1000f
            exposure = GlassAim.advance(exposure, pressed, dt)
        }
        aim = GlassAim.from(x - cx, y - cy, exposure)
        val running = exposure != target
        last = if (running) now else -1L
        if (!running && !pressed) { x = Float.NaN; y = Float.NaN }
        return running
    }
}

internal fun nativeGlassMotion(prefs: SharedPreferences): Boolean =
    !prefs.getString("motion", "standard").equals("off", ignoreCase = true)

internal class GlassHotspotBackground(
    child: Drawable,
    private val light: GlassNativeLight,
    private val allowed: () -> Boolean,
) : DrawableWrapper(child) {
    private val frame = Runnable { invalidateSelf() }
    override fun isStateful() = true
    override fun setHotspot(x: Float, y: Float) {
        super.setHotspot(x, y)
        if (light.setPoint(x, y)) invalidateSelf()
    }
    override fun onStateChange(state: IntArray): Boolean {
        val delegated = super.onStateChange(state)
        val changed = light.state(state)
        if (changed) invalidateSelf()
        return delegated || changed
    }
    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        if (!visible) { unscheduleSelf(frame); light.clear() }
        return super.setVisible(visible, restart)
    }
    override fun draw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val active = isVisible && Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated &&
            allowed() && ValueAnimator.areAnimatorsEnabled()
        val another = light.sample(bounds.exactCenterX(), bounds.exactCenterY(), now, active)
        super.draw(canvas)
        unscheduleSelf(frame)
        if (another && callback != null) scheduleSelf(frame, now + 16L)
    }
}

/** App-drawn capsule shell/ball/glyphs have no material background drawable.
 * Their own dispatch forwards the original event unchanged, including to existing drag/voice listeners.
 * This stores just one normalized-at-draw-time local contact; no view tree registration. */
internal class GlassViewLight(private val view: View, private val allowed: () -> Boolean) {
    private val field = GlassNativeLight()
    private var id = -1
    fun observe(e: MotionEvent) {
        if (!view.isEnabled || !allowed()) { reset(); return }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                id = e.getPointerId(0)
                field.setPoint(e.x, e.y)
                field.setActive(true)
                view.invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(id)
                if (i >= 0 && field.setPoint(e.getX(i), e.getY(i))) view.invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> if (e.getPointerId(e.actionIndex) == id) {
                val next = if (e.actionIndex == 0) 1 else 0
                id = e.getPointerId(next); field.setPoint(e.getX(next), e.getY(next)); view.invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                id = -1
                if (field.setActive(false)) view.invalidate()
            }
        }
    }
    fun reset() { id = -1; field.setActive(false); field.clear() }
    fun aim(canvas: Canvas, rect: RectF): GlassAim {
        val allow = view.isEnabled && view.visibility == View.VISIBLE && allowed() &&
            canvas.isHardwareAccelerated && Build.VERSION.SDK_INT >= 33 && ValueAnimator.areAnimatorsEnabled()
        if (field.sample(rect.centerX(), rect.centerY(), SystemClock.uptimeMillis(), allow) && view.isAttachedToWindow) {
            view.postInvalidateOnAnimation()
        }
        return field.aim
    }
}
