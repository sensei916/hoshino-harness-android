package app.hoshino.harness.appearance

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.min

/*
 * Optical profile port from Liquid Glass, MIT.
 * Copyright (c) 2026 Bilal Abdullah Gürşen.
 * https://github.com/bilalgursen/liquid-glass — engine.ts, controls/glass/runtime.ts.
 * The upstream bevel, displacement, inner shading, Fresnel and caustic formulas
 * are retained here in Android coordinates. See the distributed MIT notice.
 */
internal data class LensCorners(val tl: Float, val tr: Float, val br: Float, val bl: Float) {
    companion object {
        fun uniform(radius: Float) = LensCorners(radius, radius, radius, radius)
    }
}

/** A real control's own track field, in its lens-local normalized coordinates. */
internal data class LensUnderlay(
    val activeArgb: Int,
    val inactiveArgb: Int,
    /** Where the left active track changes to inactive, from left (0) to right (1). */
    val split: Float,
    val thickness: Float = .29f,
    val centerY: Float = .5f,
    val opacity: Float = .68f,
)

internal data class LiquidMaterial(
    val face: Int,
    val frostedEdge: Int,
    val neutral: Boolean,
    val pageDark: Boolean,
    val darkFace: Boolean,
    val raised: Boolean,
    val underlay: LensUnderlay? = null,
    val translucentTint: Boolean = false,
    val edgeWidthPx: Float = 0f,
    val edgeReflectionGain: Float = 1f,
) {
    // Keep semantic fills and real embedded track content unaltered. Plain neutral
    // glass transmits the already drawn background in its face; the rim still
    // carries the original asymmetric highlights and the text stays fully opaque.
    val centerCoverage: Float get() = when {
        edgeWidthPx > 0f -> 0f
        underlay != null -> 1f
        !neutral && !translucentTint -> 1f
        !neutral && darkFace -> .68f
        !neutral -> .74f
        raised && darkFace -> .62f
        raised -> .68f
        darkFace -> .52f
        else -> .58f
    }
    val frost: Float get() = if (underlay != null) .16f else if (!neutral) .14f else if (raised) .43f else .31f
    val inner: Float get() = if (neutral) .10f else .032f
    val rim: Float get() = (if (neutral) .55f else .30f) * edgeReflectionGain
    val caustic: Float get() = (if (neutral) .08f else .063f) * edgeReflectionGain
    val topRefl: Float get() = if (neutral) .30f else .072f
    val darkOutline: Float get() = if (pageDark && darkFace) 0f else if (neutral) .13f else .08f

    companion object {
        fun create(
            face: Int, edge: Int, pageDark: Boolean, darkFace: Boolean, raised: Boolean, underlay: LensUnderlay? = null,
            translucentTint: Boolean = false,
        ): LiquidMaterial {
            // Keep semantic colors and high-contrast inverted controls intact.
            val maxChannel = maxOf(face.channel(16), face.channel(8), face.channel(0))
            val minChannel = minOf(face.channel(16), face.channel(8), face.channel(0))
            val neutral = maxChannel - minChannel < .095f && pageDark == darkFace
            return LiquidMaterial(face, if (neutral) edge else face, neutral, pageDark, darkFace, raised, underlay, translucentTint && pageDark == darkFace)
        }
    }
}

internal data class LensGeometry(
    val width: Float,
    val height: Float,
    val corners: LensCorners,
) {
    val unit get() = (min(width, height) / 120f).coerceAtLeast(.1f)
    val halfX get() = width / (2f * unit)
    val halfY get() = height / (2f * unit)
    // Actual radius is supplied per quadrant. Keep sharp corners' optical band shallow.
    val bevel get() = travelBevel(0f)

    fun travelBevel(progress: Float): Float {
        // glass-lens.tsx: OPTION_UNITS * .42 -> 62 * OPTICS, in a 120-unit native lens.
        val width = lerpNumber(50.4f, 83.7f, progress)
        return min(width, (maxOf(corners.tl, corners.tr, corners.br, corners.bl) / unit * 1.2f)
            .coerceAtLeast(10f))
    }
}

/*
 * API 33+ draws through a RuntimeShader; no bitmap, no View capture, no animation clock.
 * The SDK 29–32 and software canvas route uses a bounded shared cache of the same lens
 * profile evaluated on a small software grid. No capture or per-frame allocation in steady state.
 */
internal object LiquidLens {
    private val caches = ThreadLocal.withInitial { SoftwareLensCache() }

    @JvmOverloads fun draw(canvas: Canvas, g: LensGeometry, material: LiquidMaterial, opticalMix: Float = 0f, aim: GlassAim = GlassAim.Rest) {
        if (g.width < 1f || g.height < 1f) return
        val progress = if (opticalMix.isFinite()) opticalMix.coerceIn(0f, 1f) else 0f
        if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated &&
            Api33Lens.draw(canvas, g, material, progress, aim)
        ) return
        caches.get()!!.draw(canvas, g, material, progress)
    }
}

@RequiresApi(33)
private object Api33Lens {
    private class Painter {
        val shader = runCatching { RuntimeShader(LIQUID_AGSL) }.getOrNull()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    }
    private val painters = ThreadLocal.withInitial(::Painter)

    fun draw(canvas: Canvas, g: LensGeometry, m: LiquidMaterial, progress: Float, aim: GlassAim): Boolean {
        val p = painters.get() ?: return false
        val shader = p.shader ?: return false
        shader.setFloatUniform("uPointerAim", aim.x, aim.y, aim.mix)
        shader.setFloatUniform("uHalf", g.halfX, g.halfY)
        shader.setFloatUniform("uUnit", g.unit)
        shader.setFloatUniform("uCorners", g.corners.tl / g.unit, g.corners.tr / g.unit, g.corners.br / g.unit, g.corners.bl / g.unit)
        shader.setFloatUniform("uBevel", g.materialBevel(m, progress))
        shader.setFloatUniform("uTravel", progress)
        shader.setFloatUniform("uCoverage", m.face.channel(24))
        shader.setFloatUniform("uCenterCoverage", m.centerCoverage)
        shader.setFloatUniform("uBase", m.face.channel(16), m.face.channel(8), m.face.channel(0))
        shader.setFloatUniform("uEdge", m.frostedEdge.channel(16), m.frostedEdge.channel(8), m.frostedEdge.channel(0))
        shader.setFloatUniform("uOptics", m.frost, m.inner, m.rim, m.caustic)
        shader.setFloatUniform("uLight", m.topRefl, if (m.darkFace) 1f else 0f, m.darkOutline, if (m.raised) 1f else 0f)
        val track = m.underlay
        shader.setFloatUniform("uTrack", track?.split ?: 0f, track?.thickness ?: 0f, track?.centerY ?: .5f, track?.opacity ?: 0f)
        val active = track?.activeArgb ?: 0
        val inactive = track?.inactiveArgb ?: 0
        shader.setFloatUniform("uActive", active.channel(16), active.channel(8), active.channel(0), active.channel(24))
        shader.setFloatUniform("uInactive", inactive.channel(16), inactive.channel(8), inactive.channel(0), inactive.channel(24))
        // Canvas records each draw with a snapshot of the current immutable native shader instance.
        p.paint.shader = null
        p.paint.shader = shader
        canvas.drawRect(0f, 0f, g.width, g.height, p.paint)
        return true
    }
}
