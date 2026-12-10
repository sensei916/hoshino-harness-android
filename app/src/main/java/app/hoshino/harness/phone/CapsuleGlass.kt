package app.hoshino.harness.phone

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import app.hoshino.harness.appearance.GlassAim
import app.hoshino.harness.appearance.GlassHotspotBackground
import app.hoshino.harness.appearance.GlassNativeLight
import app.hoshino.harness.appearance.LensCorners
import app.hoshino.harness.appearance.LensGeometry
import app.hoshino.harness.appearance.LiquidLens
import app.hoshino.harness.appearance.LiquidMaterial

/** Paint-only alternate material for the native accessibility overlay. */
class CapsuleGlass(var enabled: Boolean = false, private val motionAllowed: () -> Boolean = { true }) {
    internal fun lightingEnabled() = enabled && motionAllowed()

    internal fun background(
        tint: Int,
        corner: Float,
        oval: Boolean = false,
        glassOnly: Boolean = false,
    ): Drawable {
        val light = GlassNativeLight()
        return GlassHotspotBackground(CapsuleGlassBackground(this, tint, corner, oval, glassOnly, light), light) {
            enabled && motionAllowed()
        }
    }

    internal fun refresh(view: View) {
        view.invalidate()
        if (view is ViewGroup) for (i in 0 until view.childCount) refresh(view.getChildAt(i))
    }

    internal companion object {
        fun tint(drawable: Drawable?, color: Int) {
            when (drawable) {
                is GlassHotspotBackground -> tint(drawable.drawable, color)
                is CapsuleGlassBackground -> drawable.setTintColor(color)
                is GradientDrawable -> drawable.setColor(color)
            }
        }
    }
}

/** Use the same upstream-derived optical profile as the rest of the app. */
internal class CapsuleLens {
    fun draw(canvas: Canvas, rect: RectF, corner: Float, tone: Int, oval: Boolean, alpha: Int = 255, aim: GlassAim = GlassAim.Rest, rimWidthPx: Float = 0f) {
        if (rect.width() <= 0f || rect.height() <= 0f || alpha <= 0) return
        val color = tone or 0xFF000000.toInt()
        val dark = ColorUtils.calculateLuminance(color) < .27
        val radius = if (oval) minOf(rect.width(), rect.height()) / 2f else corner
        val edge = if (dark) 0xFF9BA1AA.toInt() else 0xFFFFFFFF.toInt()
        val save = if (alpha < 255) canvas.saveLayerAlpha(rect, alpha) else canvas.save()
        try {
            canvas.translate(rect.left, rect.top)
            val profile = LiquidMaterial.create(color, edge, pageDark = dark, darkFace = dark, raised = false)
            LiquidLens.draw(canvas, LensGeometry(rect.width(), rect.height(), LensCorners.uniform(radius)),
                if (rimWidthPx > 0f) profile.copy(edgeWidthPx = rimWidthPx, edgeReflectionGain = 1.18f) else profile, aim = aim)
        } finally { canvas.restoreToCount(save) }
    }
}

private class CapsuleGlassBackground(
    private val material: CapsuleGlass,
    initialTint: Int,
    private val corner: Float,
    private val oval: Boolean,
    private val glassOnly: Boolean,
    private val light: GlassNativeLight,
) : Drawable() {
    private val plain = GradientDrawable().apply {
        shape = if (oval) GradientDrawable.OVAL else GradientDrawable.RECTANGLE
        cornerRadius = corner
        setColor(initialTint)
    }
    private var paintAlpha = 255
    private var tintColor = initialTint
    private val rect = RectF()
    private val lens = CapsuleLens()

    override fun onBoundsChange(bounds: Rect) {
        plain.bounds = bounds
        rect.set(bounds)
    }
    override fun draw(canvas: Canvas) {
        if (!material.enabled) {
            if (!glassOnly) plain.draw(canvas)
            return
        }
        lens.draw(canvas, rect, corner, tintColor, oval, if (glassOnly) (paintAlpha * .61f).toInt() else paintAlpha, light.aim)
    }
    fun setTintColor(value: Int) {
        if (tintColor == value) return
        tintColor = value
        plain.setColor(value)
        invalidateSelf()
    }
    override fun getOutline(outline: Outline) = plain.getOutline(outline)
    override fun setAlpha(alpha: Int) {
        paintAlpha = alpha
        plain.alpha = alpha
        invalidateSelf()
    }
    override fun getAlpha(): Int = paintAlpha
    override fun setColorFilter(colorFilter: ColorFilter?) {
        plain.colorFilter = colorFilter
        invalidateSelf()
    }
    @Suppress("DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
