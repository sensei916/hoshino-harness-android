package app.hoshino.harness.appearance

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.LruCache
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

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

internal fun Int.channel(shift: Int): Float = ((this ushr shift) and 255) / 255f

/** A selective rim uses the same upstream field but cannot spread across the control. */
internal fun LensGeometry.materialBevel(m: LiquidMaterial, progress: Float): Float =
    if (m.edgeWidthPx > 0f) min(travelBevel(progress), m.edgeWidthPx / unit).coerceAtLeast(1f)
    else travelBevel(progress)

internal fun lerpNumber(start: Float, end: Float, fraction: Float): Float =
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

internal class SoftwareLensCache {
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
