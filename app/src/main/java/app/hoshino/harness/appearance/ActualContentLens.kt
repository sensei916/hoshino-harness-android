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

internal const val ACTUAL_CONTENT_AGSL = STUDIO_EDGE_AGSL + """
uniform shader back;
uniform shader labels;
uniform float2 centerPx;
uniform float2 halfSize;
uniform float2 sampleScale;
uniform float radius;
uniform float unit;
uniform float bevel;
uniform float uRefract;
uniform float magnitude;
uniform float dispersion;
uniform float cover;
uniform float shallowRim;
layout(color) uniform half4 matte;
uniform float vectorTrack;
uniform float4 trackRect;
uniform float2 fillRect;
layout(color) uniform half4 trackTone;
layout(color) uniform half4 fillTone;
uniform float clearThumb;
uniform float edgeGain;
uniform float4 tickGeom;
uniform float2 tickSide;
layout(color) uniform half4 tickActive;
layout(color) uniform half4 tickRest;
uniform float3 tintStyle;
layout(color) uniform half4 hotTint;

half3 spectrumStop(float i) {
    if (i < 0.5) return half3(0.898, 0.282, 0.302);
    if (i < 1.5) return half3(0.969, 0.420, 0.082);
    if (i < 2.5) return half3(1.000, 0.773, 0.239);
    if (i < 3.5) return half3(0.188, 0.643, 0.424);
    if (i < 4.5) return half3(0.000, 0.565, 1.000);
    if (i < 5.5) return half3(0.557, 0.306, 0.776);
    return half3(0.898, 0.282, 0.302);
}

half3 activeInk(float x) {
    if (tintStyle.x > 0.5 && tintStyle.x < 1.5) {
        float t = 6.0 * fract((x - trackRect.x) / max(1.0, trackRect.y) + tintStyle.y);
        return mix(spectrumStop(floor(t)), spectrumStop(floor(t)+1.0), half(fract(t)));
    }
    if (tintStyle.x > 1.5 && tintStyle.z >= 0.0) {
        float span = trackRect.y * 0.45;
        float start = trackRect.x - span + tintStyle.z * (fillRect.y + span * 2.0);
        float t = clamp((x - start) / max(1.0, span), 0.0, 1.0);
        float amount = clamp(4.0 * min(t, 1.0 - t), 0.0, 1.0);
        half3 tint = mix(hotTint.rgb, half3(1.0), half(1.0 - clamp(abs(t - 0.5) * 4.0, 0.0, 1.0)));
        return mix(fillTone.rgb, tint, half(amount) * hotTint.a);
    }
    return fillTone.rgb;
}

float trackCoverage(float2 point, float left, float width) {
    float2 halfSize = float2(width, trackRect.w) * 0.5;
    float r = min(halfSize.x, halfSize.y);
    float2 q = abs(point - float2(left + halfSize.x, trackRect.z)) - halfSize + r;
    float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
    return width <= 0.0 ? 0.0 : 1.0 - smoothstep(-0.65, 0.65, d);
}

float shape(float2 local) {
    float2 q = abs(local) - halfSize + radius;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
}
float height(float d) {
    float t = pow(clamp(-d / bevel, 0.0, 1.0), 1.0 / 1.4);
    return sqrt(max(0.0, 1.0 - (1.0 - t) * (1.0 - t)));
}
half3 backdrop(float2 local, float textVisible) {
    // BitmapShader.eval consumes visual-top-left pixels, not normalized GL UV.
    float2 point = (centerPx + local * unit) * sampleScale;
    if (vectorTrack > 0.5) {
        float t = trackCoverage(point, trackRect.x, trackRect.y);
        float f = trackCoverage(point, fillRect.x, fillRect.y);
        half3 live = mix(mix(matte.rgb, trackTone.rgb, half(t) * trackTone.a), activeInk(point.x), half(f) * fillTone.a);
        if (tickGeom.x >= 1.0 && tickGeom.w > 0.0) {
            float stride = max(0.001, (tickGeom.z - tickGeom.y) / max(1.0, tickGeom.x - 1.0));
            float ix = (tickGeom.x < 1.5) ? 0.0 : clamp(floor((point.x-tickGeom.y)/stride+0.5), 0.0, tickGeom.x-1.0);
            float x = tickGeom.y + ix * stride;
            float r = length(point - float2(x, trackRect.z));
            half mask = half(1.0 - smoothstep(tickGeom.w - 0.52, tickGeom.w + 0.52, r));
            half4 ink = (x - tickSide.x) * tickSide.y <= 0.51 ? tickActive : tickRest;
            live = mix(live, ink.rgb, mask * ink.a);
        }
        return live;
    }
    half4 c = back.eval(point);
    half3 base = c.rgb + (1.0 - c.a) * matte.rgb;
    if (textVisible < 0.001) return base;
    half4 label = labels.eval(point) * half(textVisible);
    return base * (1.0 - label.a) + label.rgb;
}
half4 main(float2 xy) {
    float2 local = (xy - centerPx) / unit;
    float d = shape(local);
    float aa = max(0.8 / unit, 0.2);
    float shoulder = shallowRim > 0.0 ? (1.0 - smoothstep(shallowRim * 0.24, shallowRim, -d)) : 1.0;
    float mask = (1.0 - smoothstep(-aa, aa, d)) * cover * shoulder;
    if (mask <= 0.0) return half4(0.0);
    float2 delta = float2(shape(local + float2(1.25, 0.0)), shape(local + float2(0.0, 1.25))) - d;
    float2 dir = delta / max(length(delta), 0.0001);
    float edge = 1.0 - smoothstep(0.0, bevel * 0.35, -d);
    float2 magnified = local / (magnitude * height(d) + 1.0);
    float2 bend = -dir * uRefract * pow(edge, 1.6);
    float split = 0.35 * dispersion;
    // The clear rim still bends tracks, but does not repeat glyphs as rays fold back at the edge.
    float textVisible = smoothstep(15.0, 25.0, -d);
    half3 color = backdrop(magnified + bend, textVisible);
    if (split * edge > 0.001) {
        color.r = backdrop(magnified + bend * (1.0 + split), textVisible).r;
        color.b = backdrop(magnified + bend * (1.0 - split), textVisible).b;
    }
    {
        // controls/glass/runtime.ts, fixed studio branch, top-left coordinate system.
        float h = height(d);
        float2 deltaH = float2(height(d + delta.x), height(d + delta.y)) - h;
        float3 normal = normalize(float3(-deltaH * (42.0 / 1.25), 1.0));
        float up = clamp(-dir.y, 0.0, 1.0), left = clamp(-dir.x, 0.0, 1.0);
        float right = clamp(dir.x, 0.0, 1.0), down = clamp(dir.y, 0.0, 1.0);
        float nx = local.x / halfSize.x;
        // The compact thumb shields its optical axis. The expanded lens restores the
        // verified studio highlights and directional inner shading, not a painted overlay.
        float clearDepth = min(bevel * 0.60, min(halfSize.x, halfSize.y) * 0.58);
        float edgeExposure = 1.0 - smoothstep(0.0, clearDepth, -d);
        float clearEdge = mix(1.0, edgeExposure, clearThumb);
        float top = ((1.0 - smoothstep(-0.05, 0.75, local.y / halfSize.y)) * (1.0 - nx * 0.12) * 0.3 * 0.6 * cover + 0.02) * clearEdge;
        float inner = 0.10 * cover * mix(1.0, 0.78 * edgeExposure, clearThumb);
        float a = 1.0 - smoothstep(-0.19 * bevel, -0.024 * bevel, d) * (up + left * 0.6 + right * 0.3 + down * 0.15) * inner * 2.2;
        float b = 1.0 - smoothstep(-0.73 * bevel, -0.13 * bevel, d) * left * inner * 2.0;
        float band = (d + bevel * 0.45) / (bevel * 0.26);
        float c = 1.0 - exp(-band * band) * (right * 0.9 + up * 0.5 + left * 0.4 + down * 0.3) * inner * 1.5;
        float3 shaded = float3(color) * pow(clamp((1.0 - float3(1.0, 1.0, 0.72) * top) * a * b * c, 0.0, 1.0), float3(1.0 / 2.2));
        float rimW = max(1.1 / unit, 1.0);
        float rim = 1.0 - smoothstep(0.0, rimW * 1.6, abs(d + rimW * 1.8));
        float ly = local.y / 30.0;
        float3 shine = studioEdge(dir, nx, ly, 1.0 - h, normal.z, rim, mix(0.55, 0.68, clearThumb) * edgeGain, 0.02 * edgeGain, 0.08 * edgeGain);
        shine += float3(1.0, 0.965, 0.92) * up * rim * clearThumb * 0.14 * edgeGain;
        color = half3(clamp(shaded + shine * cover, 0.0, 1.0));
        return half4(color * half(mask), half(mask));
    }
}
"""
