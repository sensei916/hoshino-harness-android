package app.hoshino.harness.appearance

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.os.Build
import android.util.LruCache
import androidx.annotation.RequiresApi
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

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

internal const val LIQUID_AGSL = STUDIO_EDGE_AGSL + """
uniform float2 uHalf;
uniform float uUnit;
uniform float4 uCorners;
uniform float uBevel;
uniform float uTravel;
uniform float uCoverage;
uniform float uCenterCoverage;
uniform float3 uBase;
uniform float3 uEdge;
uniform float4 uOptics;
uniform float4 uLight;
uniform float4 uTrack;
uniform float4 uActive;
uniform float4 uInactive;

float roundRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

float shape(float2 p) {
    float r = p.x < 0.0 ? (p.y < 0.0 ? uCorners.x : uCorners.w) :
                          (p.y < 0.0 ? uCorners.y : uCorners.z);
    return roundRect(p, uHalf, min(r, min(uHalf.x, uHalf.y)));
}

float height(float distance) {
    float t = pow(clamp(-distance / uBevel, 0.0, 1.0), 1.0 / 1.4);
    return sqrt(max(0.0, 1.0 - (1.0 - t) * (1.0 - t)));
}

float dim(float k) { return pow(clamp(k, 0.0, 1.0), 1.0 / 2.2); }

// Neutral studio material or the caller's actual local track/polarity.
// Nothing here samples screen, text, or pixels beyond the control.
float3 materialAt(float2 p) {
    float d = shape(p);
    float edge = 1.0 - smoothstep(0.0, uBevel * 0.35, -d);
    float3 shade = mix(uBase, uEdge, edge * (0.23 + 0.14 * uLight.w));
    float panel = smoothstep(-0.93, 0.96, p.y / max(uHalf.y, 1.0));
    shade *= 1.0 - (0.021 + uLight.y * 0.045) * panel;
    if (uTrack.w > 0.0) {
        float2 pos = 0.5 + 0.5 * p / uHalf;
        float side = smoothstep(uTrack.x - 0.012, uTrack.x + 0.012, pos.x);
        float4 track = mix(uActive, uInactive, side);
        float lane = 1.0 - smoothstep(uTrack.y * 0.5, uTrack.y * 0.5 + 0.026, abs(pos.y - uTrack.z));
        shade = mix(shade, track.rgb, clamp(track.a * lane * uTrack.w, 0.0, 1.0));
    }
    return shade;
}

half4 main(float2 xy) {
    float2 local = xy / uUnit - uHalf;
    float dist = shape(local);
    float aa = max(0.80 / uUnit, 0.20);
    float centerBlend = smoothstep(0.08, 0.67, -dist / uBevel);
    float mask = (1.0 - smoothstep(-aa, aa, dist)) * uCoverage * mix(1.0, uCenterCoverage, centerBlend);
    if (mask <= 0.0) return half4(0.0);
    float2 deriv = float2(shape(local + float2(1.25, 0.0)), shape(local + float2(0.0, 1.25)));
    float h = height(dist);
    float2 grad = (float2(height(deriv.x), height(deriv.y)) - h) / 1.25;
    float3 normal = normalize(float3(-grad * 42.0, 1.0));
    float depth = clamp(1.0 - h, 0.0, 1.0);
    float2 dir0 = deriv - dist;
    float2 dir = dir0 / max(length(dir0), 0.0001);
    float edge = 1.0 - smoothstep(0.0, uBevel * 0.35, -dist);
    // The upstream traveling highlight (glass-lens.tsx) clears as press grows.
    // Map its bend curve onto the native settled bend so progress 0 is pixel-stable.
    float travelBend = mix(6.0, 37.0, uTravel) * 0.9 * mix(0.06, 1.0, uTravel);
    float travelWeight = (travelBend - 0.324) / 32.976;
    float2 magnified = local / (mix(0.092, 0.12, uTravel) * h + 1.0);
    float2 bend = -dir * mix(4.5 + uLight.w * 3.1, 33.3, travelWeight) * pow(edge, 1.6);
    float split = 0.35 * mix(0.11, 0.12, uTravel);
    float3 glass = float3(
        materialAt(magnified + bend * (1.0 + split)).r,
        materialAt(magnified + bend).g,
        materialAt(magnified + bend * (1.0 - split)).b
    );

    float ny = local.y / max(uHalf.y, 1.0);
    float nx = local.x / max(uHalf.x, 1.0);
    // Top reflection and frosted resting state.
    float top = ((1.0 - smoothstep(-0.05, 0.75, ny)) * (1.0 - nx * 0.12) * uLight.x * 0.6 + 0.02);
    glass *= pow(clamp(1.0 - float3(1.0, 1.0, 0.72) * top, 0.0, 1.0), float3(1.0 / 2.2));
    glass = mix(glass, mix(uBase, uEdge, pow(depth, 1.6)), uOptics.x * (1.0 - uTravel));

    float up = max(0.0, -dir.y), left = max(0.0, -dir.x);
    float right = max(0.0, dir.x), down = max(0.0, dir.y);
    // Inner shading: narrow rim, wider left band and Gaussian deep ring from engine.ts.
    float innerBand = smoothstep(uBevel * -0.19, uBevel * -0.024, dist);
    float deepBand = smoothstep(uBevel * -0.73, uBevel * -0.13, dist);
    float gx = (dist + uBevel * 0.45) / (uBevel * 0.26);
    glass *= dim(1.0 - innerBand * (up + left * 0.6 + right * 0.3 + down * 0.15) * uOptics.y * 2.2);
    glass *= dim(1.0 - deepBand * left * uOptics.y * 2.0);
    glass *= dim(1.0 - exp(-gx * gx) * (right * 0.9 + up * 0.5 + left * 0.4 + down * 0.3) * uOptics.y * 1.5);

    // Same source lobe and cool far-side bounce as the verified track. Facets,
    // frost and authored tint remain local; text is composited by the control.
    float rimW = max(1.1 / uUnit, 1.0);
    float rimLine = 1.0 - smoothstep(0.0, rimW * 1.6, abs(dist + rimW * 1.8));
    glass += studioEdge(dir, nx, local.y / 30.0, depth, normal.z, rimLine, uOptics.z, 0.02, uOptics.w);
    glass *= 1.0 - uLight.z * smoothstep(-rimW * 0.76, -rimW * 0.16, dist);

    return half4(half3(clamp(glass, 0.0, 1.0) * mask), half(mask));
}
"""

internal object LiquidLensProfile {
    fun distance(x: Float, y: Float, halfX: Float, halfY: Float, corner: Float): Float {
        val r = corner.coerceIn(0f, min(halfX, halfY))
        val xq = abs(x) - halfX + r
        val yq = abs(y) - halfY + r
        return hypot(maxOf(xq, 0f), maxOf(yq, 0f)) + min(max(xq, yq), 0f) - r
    }

    fun height(distance: Float, bevel: Float): Float {
        val t = (-distance / bevel).coerceIn(0f, 1f).pow(1f / 1.4f)
        return sqrt(max(0f, 1f - (1f - t) * (1f - t)))
    }

    fun bendWeight(distance: Float, bevel: Float): Float =
        (1f - smoothStep(0f, bevel * .35f, -distance)).pow(1.6f)

    fun edgeLight(dist: Float, rimWidth: Float): Float =
        1f - smoothStep(0f, rimWidth * 1.6f, abs(dist + rimWidth * 1.8f))

    private fun smoothStep(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / max(.0001f, b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun dim(x: Float) = x.coerceIn(0f, 1f).pow(1f / 2.2f)
    private fun sampleDistance(x: Float, y: Float, k: SoftwareKey): Float = distance(
        x = x,
        y = y,
        halfX = k.halfX,
        halfY = k.halfY,
        corner = if (x < 0f) (if (y < 0f) k.tl else k.bl) else (if (y < 0f) k.tr else k.br),
    )

    private fun mix(a: Float, b: Float, w: Float): Float = a + (b - a) * w

    internal fun rgba(x: Float, y: Float, k: SoftwareKey): Int {
        val d = sampleDistance(x, y, k)
        val centerBlend = smoothStep(.08f, .67f, -d / k.bevel)
        val mask = (1f - smoothStep(-k.aa, k.aa, d)) * k.material.face.channel(24) *
            mix(1f, k.material.centerCoverage, centerBlend)
        if (mask <= 0f) return 0
        val dx = sampleDistance(x + 1.25f, y, k)
        val dy = sampleDistance(x, y + 1.25f, k)
        val h = height(d, k.bevel)
        val depth = 1f - h
        val gradX = (height(dx, k.bevel) - h) * 42f / 1.25f
        val gradY = (height(dy, k.bevel) - h) * 42f / 1.25f
        val nz = 1f / sqrt(1f + gradX * gradX + gradY * gradY)
        val normal = hypot(dx - d, dy - d).coerceAtLeast(.0001f)
        val vx = (dx - d) / normal
        val vy = (dy - d) / normal
        val up = max(0f, -vy)
        val left = max(0f, -vx)
        val right = max(0f, vx)
        val down = max(0f, vy)
        val m = k.material
        val edge = bendWeight(d, k.bevel)
        val p = k.travel
        val upstreamBend = mix(6f, 37f, p) * .9f * mix(.06f, 1f, p)
        val bend = mix(if (m.raised) 7.6f else 4.5f, 33.3f, (upstreamBend - .324f) / 32.976f) * edge
        val magnification = 1f + mix(.092f, .12f, p) * h
        val sampledX = x / magnification - vx * bend
        val sampledY = y / magnification - vy * bend
        val sampleEdge = 1f - smoothStep(0f, k.bevel * .35f, -sampleDistance(sampledX, sampledY, k))
        val field = sampleEdge * (if (m.raised) .37f else .23f)
        val panel = 1f - (if (m.darkFace) .066f else .021f) * smoothStep(-.93f, .96f, sampledY / k.halfY)
        val track = m.underlay
        var side = 0f
        var lane = 0f
        if (track != null) {
            val sx = .5f + .5f * sampledX / k.halfX
            val sy = .5f + .5f * sampledY / k.halfY
            side = smoothStep(track.split - .012f, track.split + .012f, sx)
            lane = (1f - smoothStep(track.thickness * .5f, track.thickness * .5f + .026f, abs(sy - track.centerY))) *
                track.opacity * mix(track.activeArgb.channel(24), track.inactiveArgb.channel(24), side)
        }
        val ny = y / k.halfY
        val top = (1f - smoothStep(-.05f, .75f, ny)) * (1f - x / k.halfX * .12f) * m.topRefl * .6f + .02f

        val band = smoothStep(k.bevel * -.19f, k.bevel * -.024f, d)
        val deep = smoothStep(k.bevel * -.73f, k.bevel * -.13f, d)
        val gx = (d + k.bevel * .45f) / (k.bevel * .26f)
        val shade = dim(1f - band * (up + left * .6f + right * .3f + down * .15f) * m.inner * 2.2f) *
            dim(1f - deep * left * m.inner * 2f) *
            dim(1f - exp(-gx * gx) * (right * .9f + up * .5f + left * .4f + down * .3f) * m.inner * 1.5f)
        // Static counterpart of STUDIO_EDGE_AGSL for software rendering / API 29–32.
        // No new cache key, bitmap, or frame clock is created for touch.
        val fy = y / 30f
        val studio = right * right * exp(-fy * fy) * .9f + down * down * .2f + left * left * .55f
        val shine = edgeLight(d, k.rim) * studio * m.rim + (1f - nz).pow(6f) * right * .02f
        val caustic = smoothStep(.72f, .98f, depth) * down * m.caustic
        val coolWarm = 1f - smoothStep(-.5f,.1f,x/k.halfX)
        val outline = 1f - m.darkOutline * smoothStep(-k.rim * .76f, -k.rim * .16f, d)
        val frostDepth = depth.pow(1.6f)
        val alphaBits = (mask * 255f).roundToInt() shl 24
        fun channel(shift: Int, reflection: Float, causticFactor: Float, cool: Float, warm: Float, far: Float): Int {
            val initial = m.face.channel(shift)
            val rim = m.frostedEdge.channel(shift)
            var localColor = mix(initial, rim, field) * panel
            if (track != null) localColor = mix(
                localColor,
                mix(track.activeArgb.channel(shift), track.inactiveArgb.channel(shift), side),
                lane.coerceIn(0f, 1f),
            )
            val optical = localColor * dim(1f - top * reflection)
            val frosted = mix(optical, mix(initial, rim, frostDepth), m.frost * (1f - p))
            val bounce = mix(mix(1f, mix(cool, warm, coolWarm), down * .6f), far, left * .85f)
            val value = ((frosted * shade + shine * bounce + caustic * causticFactor) * outline).coerceIn(0f, 1f)
            return (value * 255f).roundToInt() shl shift
        }
        return alphaBits or channel(16, 1f, 1f, .82f, 1.2f, .12f) or channel(8, 1f, .92f, .9f, .95f, .6f) or channel(0, .72f, .86f, 1.08f, .78f, 1.2f)
    }
}

private fun Int.channel(shift: Int): Float = ((this ushr shift) and 255) / 255f

/** A selective rim uses the same upstream field but cannot spread across the control. */
private fun LensGeometry.materialBevel(m: LiquidMaterial, progress: Float): Float =
    if (m.edgeWidthPx > 0f) min(travelBevel(progress), m.edgeWidthPx / unit).coerceAtLeast(1f)
    else travelBevel(progress)

private fun lerpNumber(start: Float, end: Float, fraction: Float): Float =
    start + (end - start) * fraction

internal data class SoftwareKey(
    val halfX: Float,
    val halfY: Float,
    val bevel: Float,
    val aa: Float,
    val rim: Float,
    val tl: Float,
    val tr: Float,
    val br: Float,
    val bl: Float,
    val material: LiquidMaterial,
    val travel: Float = 0f,
) {
    companion object {
        private fun bucket(value: Float, bins: Float) = (value * bins).roundToInt() / bins

        fun of(g: LensGeometry, m: LiquidMaterial, travel: Float = 0f) = SoftwareKey(
            bucket(g.halfX, .5f).coerceAtLeast(2f), bucket(g.halfY, .5f).coerceAtLeast(2f),
            bucket(g.materialBevel(m, travel), .5f).coerceAtLeast(2f),
            bucket(.80f / g.unit, .25f).coerceAtLeast(1f),
            bucket(1.10f / g.unit, 2f).coerceAtLeast(1f),
            bucket(g.corners.tl / g.unit, .5f), bucket(g.corners.tr / g.unit, .5f),
            bucket(g.corners.br / g.unit, .5f), bucket(g.corners.bl / g.unit, .5f),
            material = m,
            travel = travel,
        )
    }
}

private class SoftwareLensCache {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dest = RectF()
    private val cache = object : LruCache<SoftwareKey, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: SoftwareKey, value: Bitmap): Int = value.allocationByteCount
    }

    fun draw(canvas: Canvas, g: LensGeometry, m: LiquidMaterial, progress: Float) {
        dest.set(0f, 0f, g.width, g.height)
        // Old Android blends the same two cached optical endpoints; a moving dial never
        // uploads a freshly rasterized bitmap for every intermediate motion value.
        when {
            progress <= 0f -> drawEndpoint(canvas, SoftwareKey.of(g, m), 255)
            progress >= 1f -> drawEndpoint(canvas, SoftwareKey.of(g, m, travel = 1f), 255)
            m.centerCoverage == 1f && m.face.channel(24) == 1f -> {
                drawEndpoint(canvas, SoftwareKey.of(g, m), 255)
                drawEndpoint(canvas, SoftwareKey.of(g, m, travel = 1f), (progress * 255f).roundToInt())
            }
            else -> {
                // Interpolate premultiplied endpoints inside this control. Drawing
                // translucent endpoints over each other would cause a foggy flash.
                val pass = canvas.saveLayer(dest, null)
                val moving = (progress * 255f).roundToInt()
                try {
                    drawEndpoint(canvas, SoftwareKey.of(g, m), 255 - moving)
                    paint.blendMode = BlendMode.PLUS
                    drawEndpoint(canvas, SoftwareKey.of(g, m, travel = 1f), moving)
                } finally {
                    paint.blendMode = BlendMode.SRC_OVER
                    canvas.restoreToCount(pass)
                }
            }
        }
    }

    private fun drawEndpoint(canvas: Canvas, key: SoftwareKey, alpha: Int) {
        if (alpha == 0) return
        val image = cache.get(key) ?: render(key).also { cache.put(key, it) }
        paint.alpha = alpha
        canvas.drawBitmap(image, null, dest, paint)
    }

    private fun render(key: SoftwareKey): Bitmap {
        val ratio = key.halfX / key.halfY
        val width = (58f * ratio).roundToInt().coerceIn(32, 148)
        val height = (width / ratio).roundToInt().coerceIn(32, 112)
        val pixels = IntArray(width * height)
        val unitX = key.halfX * 2f / width
        val unitY = key.halfY * 2f / height
        for (j in 0 until height) {
            val y = (j + .5f) * unitY - key.halfY
            for (i in 0 until width) {
                val x = (i + .5f) * unitX - key.halfX
                pixels[j * width + i] = LiquidLensProfile.rgba(x, y, key)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}
