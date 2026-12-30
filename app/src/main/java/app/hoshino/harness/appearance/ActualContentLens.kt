package app.hoshino.harness.appearance

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Bounded input pass adapted from Liquid Glass (MIT).
 * Copyright (c) 2026 Bilal Abdullah Gürşen.
 * https://github.com/bilalgursen/liquid-glass
 * engine.ts: roundRect, height, shape normal, bend and RGB split.
 * glass-lens.tsx: travel force, magnification and dispersion.
 * Distribute with the upstream MIT notice; this is not a screen-capture effect.
 */

/**
 * Author two local layers of an app-owned control using its real layout and styles.
 * Cache this stage until size, colors, font scale, or labels change, not per frame.
 *
 * Source callbacks paint in the original local pixel coordinates. The optional
 * label layer is transparent, so crisp labels can stay out of the outer fold.
 * A caller must not give these callbacks chat, screen, window, or service captures.
 */
internal class ActualLensStage private constructor(
    val widthPx: Int,
    val heightPx: Int,
    internal val matte: Int,
    internal val sampleWidth: Int,
    internal val sampleHeight: Int,
    internal val backdrop: BitmapShader,
    internal val labels: BitmapShader?,
) {
    companion object {
        private const val MAX_WIDTH = 1024
        private const val MAX_HEIGHT = 192

        fun paint(
            widthPx: Int,
            heightPx: Int,
            matte: Int,
            paintBackdrop: (Canvas) -> Unit,
            paintLabels: ((Canvas) -> Unit)? = null,
        ): ActualLensStage? {
            if (Build.VERSION.SDK_INT < 33 || widthPx < 1 || heightPx < 1) return null
            val scale = minOf(1f, MAX_WIDTH.toFloat() / widthPx, MAX_HEIGHT.toFloat() / heightPx)
            val w = (widthPx * scale).roundToInt().coerceIn(1, MAX_WIDTH)
            val h = (heightPx * scale).roundToInt().coerceIn(1, MAX_HEIGHT)
            fun layer(background: Int, draw: (Canvas) -> Unit): BitmapShader {
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.drawColor(background)
                canvas.scale(w.toFloat() / widthPx, h.toFloat() / heightPx)
                draw(canvas)
                return BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            return ActualLensStage(
                widthPx, heightPx, matte, w, h,
                layer(matte, paintBackdrop),
                paintLabels?.let { layer(0, it) },
            )
        }
    }
}

/**
 * API 33 hardware Canvas only. Draw after the unmodified local widget so the lens
 * covers the real glyphs it transmits. Leave touch/semantics/focus on that widget.
 * Return false to continue drawing the existing native lens on unsupported paths.
 */
/** Parameters shared with the ordinary paint for exactly this one control. */
internal data class ActualTrackTicks(
    val count: Int, val first: Float, val last: Float, val radius: Float,
    val split: Float, val active: Int, val inactive: Int, val rtl: Boolean = false,
)

internal data class ActualTrackTint(
    val kind: Int = 0, // 0 solid, 1 rainbow, 2 Max shimmer.
    val shift: Float = 0f,
    val shimmer: Float = -1f,
    val highlight: Int = 0,
)

internal data class ActualLensTrack(
    val matte: Int, val track: Int, val active: Int,
    val left: Float, val width: Float, val fillLeft: Float, val fillWidth: Float,
    val y: Float, val height: Float, val magnification: Float,
    val switch: Boolean = false,
    val ticks: ActualTrackTicks? = null,
    val tint: ActualTrackTint = ActualTrackTint(),
    val clearThumb: Boolean = false,
    val rich: Boolean = false,
    val thumbPressure: Float = 1f,
)

internal object ActualContentLens {
    @JvmOverloads fun drawTrack(canvas: Canvas, track: ActualLensTrack, bounds: RectF, radius: Float, progress: Float, aim: GlassAim = GlassAim.Rest, rimWidthPx: Float = 0f): Boolean {
        if (Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated ||
            !progress.isFinite() || progress <= 0f || !radius.isFinite() ||
            bounds.width() < 1f || bounds.height() < 1f) return false
        return Api33ContentLens.draw(canvas, null, bounds, radius, progress.coerceAtMost(1f), track, aim, rimWidthPx, 1f)
    }

    @JvmOverloads fun draw(
        canvas: Canvas,
        stage: ActualLensStage?,
        bounds: RectF,
        radiusPx: Float,
        progress: Float,
        aim: GlassAim = GlassAim.Rest,
        rimWidthPx: Float = 0f,
        rimReflectionGain: Float = 1f,
    ): Boolean {
        if (Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated ||
            stage == null || !progress.isFinite() || progress <= 0f ||
            !radiusPx.isFinite() || bounds.width() < 1f || bounds.height() < 1f
        ) return false
        return Api33ContentLens.draw(canvas, stage, bounds, radiusPx, progress.coerceAtMost(1f), null, aim, rimWidthPx, rimReflectionGain)
    }
}

@RequiresApi(33)
private object Api33ContentLens {
    private class Painter {
        val shader = runCatching { RuntimeShader(ACTUAL_CONTENT_AGSL) }.getOrNull()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val empty = BitmapShader(
            Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
            Shader.TileMode.CLAMP,
            Shader.TileMode.CLAMP,
        )
    }
    private val painters = ThreadLocal.withInitial(::Painter)

    fun draw(canvas: Canvas, stage: ActualLensStage?, bounds: RectF, radius: Float, p: Float, track: ActualLensTrack?, aim: GlassAim, rimWidthPx: Float, rimReflectionGain: Float): Boolean {
        val left = max(0f, bounds.left)
        val top = max(0f, bounds.top)
        val right = min(stage?.widthPx?.toFloat() ?: bounds.right, bounds.right)
        val bottom = min(stage?.heightPx?.toFloat() ?: bounds.bottom, bounds.bottom)
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite() ||
            left >= right || top >= bottom
        ) return false

        val painter = painters.get() ?: return false
        val shader = painter.shader ?: return false
        val short = min(bounds.width(), bounds.height())
        val unit = (track?.let { it.height / (if (it.switch) 60f else 32f) } ?: (short / 120f)).coerceAtLeast(.12f)
        val clippedRadius = radius.coerceIn(0f, short * .5f)
        val nativeRadius = clippedRadius / unit
        val thumb = track?.takeIf { it.clearThumb }
        val pressure = thumb?.thumbPressure?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
        val travel = if (thumb == null) p else lerp(.29f, 1f, pressure)
        val unrestrictedBevel = lerp(50.4f, 83.7f, p)
        val pill = clippedRadius >= short * .5f - .1f
        val bevel = if (pill) unrestrictedBevel else min(unrestrictedBevel, max(10f, nativeRadius * 1.2f))
        // glass-lens.tsx designs the traveling options in 80 units; the native lens uses 120.
        val bend = if (track == null) lerp(6f, 37f, p) * .9f * lerp(.06f, 1f, p) * 1.5f
            else lerp(if (track.switch) 6f * .65875f else 6f, if (track.switch) 26f else 37f, travel) * lerp(.06f, 1f, travel)
        shader.setFloatUniform("uPointerAim", aim.x, aim.y, aim.mix)
        shader.setFloatUniform("centerPx", bounds.centerX(), bounds.centerY())
        shader.setFloatUniform("halfSize", bounds.width() / (2f * unit), bounds.height() / (2f * unit))
        shader.setFloatUniform("radius", nativeRadius)
        shader.setFloatUniform("unit", unit)
        val shallowRim = if (rimWidthPx.isFinite() && rimWidthPx > 0f) rimWidthPx / unit else 0f
        shader.setFloatUniform("shallowRim", shallowRim)
        val fullBevel = when {
            track == null -> bevel
            track.switch -> lerp(51f * .42f, 62f * .65875f, travel)
            else -> lerp(68f * .42f, 62f, travel)
        }
        shader.setFloatUniform("bevel", if (shallowRim > 0f) min(fullBevel, shallowRim * 1.35f) else fullBevel)
        shader.setFloatUniform("uRefract", if (shallowRim > 0f) min(bend, shallowRim * .69f) else bend)
        shader.setFloatUniform("magnitude", when {
            shallowRim > 0f -> .026f * p
            thumb != null -> thumb.magnification * lerp(.49f, 1f, pressure)
            else -> (track?.magnification ?: .12f) * p
        })
        // The approved directional track proof uses .12, not a separately painted spectrum.
        // The RGB rims come from sampling the widget and disappear as the compact lens settles.
        shader.setFloatUniform("dispersion", if (thumb != null) .12f * pressure
            else (if (shallowRim > 0f) .045f else .12f) * p)
        shader.setFloatUniform("clearThumb", if (thumb != null) 1f - pressure else 0f)
        shader.setFloatUniform("edgeGain", if (thumb != null) lerp(.88f, 1f, pressure)
            else rimReflectionGain.coerceIn(1f, 1.40f))
        shader.setFloatUniform("cover", p)
        shader.setFloatUniform("vectorTrack", if (track != null) 1f else 0f)
        if (track != null) {
            shader.setFloatUniform("trackRect", track.left, track.width, track.y, track.height)
            shader.setFloatUniform("fillRect", track.fillLeft, track.fillWidth)
            shader.setColorUniform("trackTone", track.track)
            shader.setColorUniform("fillTone", track.active)
            val marks = track.ticks
            shader.setFloatUniform("tickGeom", (marks?.count ?: 0).toFloat(), marks?.first ?: 0f, marks?.last ?: 0f, marks?.radius ?: 0f)
            shader.setFloatUniform("tickSide", marks?.split ?: 0f, if (marks?.rtl == true) -1f else 1f)
            shader.setColorUniform("tickActive", marks?.active ?: 0)
            shader.setColorUniform("tickRest", marks?.inactive ?: 0)
            shader.setFloatUniform("tintStyle", track.tint.kind.toFloat(), track.tint.shift, track.tint.shimmer)
            shader.setColorUniform("hotTint", track.tint.highlight)
        }
        shader.setFloatUniform("sampleScale",
            stage?.let { it.sampleWidth.toFloat() / it.widthPx } ?: 1f,
            stage?.let { it.sampleHeight.toFloat() / it.heightPx } ?: 1f)
        shader.setColorUniform("matte", track?.matte ?: stage?.matte ?: 0)
        stage?.backdrop?.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        stage?.labels?.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        shader.setInputShader("back", stage?.backdrop ?: painter.empty)
        shader.setInputShader("labels", stage?.labels ?: painter.empty)
        return try {
            painter.paint.shader = shader
            canvas.drawRect(left, top, right, bottom, painter.paint)
            true
        } finally {
            // The recorded draw has an immutable native shader snapshot. The shared
            // builder does not retain a control's input after its owner's stage is gone.
            painter.paint.shader = null
            shader.setInputShader("back", painter.empty)
            shader.setInputShader("labels", painter.empty)
        }
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
}
