package app.hoshino.harness.ui.components

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Native port of Liquid Glass UI's MIT sources:
 * src/engine.ts (stepSpring, SPRINGS, LIGHT, PULL), src/glass-layer.tsx (press/hover geometry),
 * and src/controls/glass/physics.ts (bounded press interpolation). See THIRD_PARTY_NOTICES.md.
 * Use Double as the source does; only convert when handing positions to Compose drawings.
 */
internal object LiquidPhysics {
    data class Spring(var x: Double = 0.0, var v: Double = 0.0)
    data class Tuning(val omega: Double, val zeta: Double)
    data class Scale(val x: Float, val y: Float)

    val Press = Tuning(16.0, 0.6)
    val HoverX = Tuning(17.0, 0.42)
    val HoverY = Tuning(12.0, 0.34)
    val Slide = Tuning(14.0, 0.75)
    val Drag = Tuning(40.0, 0.999)
    val LightRise = Tuning(2.0 * PI / 0.24, 0.8)
    val LightFade = Tuning(2.0 * PI / 0.42, 1.0)

    /** engine.ts GLOW_BRIEF: lens arrival cue, not a second geometry spring. */
    class TabLanding {
        private val glow = Spring()
        private var hold = 0.0
        val amount: Float get() = glow.x.coerceIn(0.0, 1.0).toFloat()

        fun reset() { hold = 0.0; glow.x = 0.0; glow.v = 0.0 }

        fun step(arrived: Boolean, dt: Double): Boolean {
            if (arrived) hold = 0.05
            val lit = hold > 0.0
            hold = (hold - dt).coerceAtLeast(0.0)
            val moving = stepSpring(glow, if (lit) 1.0 else 0.0, Tuning(if (lit) 90.0 else 11.0, 1.0), dt)
            if (!lit && glow.x <= 0.004 && glow.v <= 0.0) { reset(); return false }
            return lit || moving
        }
    }

    /** Exact engine.ts closed form, including its target-scaled settled test. */
    fun stepSpring(s: Spring, target: Double, tuning: Tuning, dt: Double): Boolean {
        val (omega, zeta) = tuning
        val d = s.x - target
        if (zeta > 0.9995) {
            val b = s.v + omega * d
            val decay = exp(-omega * dt)
            s.x = target + (d + b * dt) * decay
            s.v = (s.v - omega * b * dt) * decay
        } else {
            val wd = omega * sqrt(1.0 - zeta * zeta)
            val b = (s.v + zeta * omega * d) / wd
            val decay = exp(-zeta * omega * dt)
            val cosine = cos(wd * dt)
            val sine = sin(wd * dt)
            val x = (d * cosine + b * sine) * decay
            s.x = target + x
            s.v = decay * wd * (b * cosine - d * sine) - zeta * omega * x
        }
        val scale = maxOf(1.0, abs(target))
        val settled = abs(s.x - target) < 5e-4 * scale && abs(s.v) < 0.005 * scale
        if (settled) {
            s.x = target
            s.v = 0.0
        }
        return !settled
    }

    /**
     * The upstream lens half-extents, with its host-scale transform already multiplied back in:
     * w/2 * lerp(1, pressScale, p) + h * HOVER_GROW * growX, and similarly for height.
     * Width/height are in dp, corresponding to the source's design CSS px.
     */
    fun lensScale(width: Float, height: Float, press: Double, hoverX: Double, hoverY: Double): Scale {
        val w = width.coerceAtLeast(1f).toDouble()
        val h = height.coerceAtLeast(1f).toDouble()
        val pressScale = minOf(1.08, 1.0 + 2.0 * 6.0 / w)
        val p = press.coerceIn(-0.12, 1.15)
        val k = 1.0 + (pressScale - 1.0) * p
        val grow = h * 0.08
        return Scale(
            x = (k + 2.0 * grow * hoverX / w).toFloat(),
            y = (k + 2.0 * grow * hoverY / h).toFloat(),
        )
    }

    /** glass-lens.tsx: a moving tab lens opens in two axes until it reaches its option. */
    fun tabScale(press: Double): Scale {
        val p = press.coerceIn(-0.12, 1.15)
        return Scale((1.0 + 0.12 * p).toFloat(), (1.0 + 0.35 * p).toFloat())
    }

    fun isTabTraveling(position: Double, target: Double, optionWidth: Float): Boolean =
        abs(position - target) > optionWidth.coerceAtLeast(0f) * 0.06

    /** glass-lens.tsx moves after 4 design pixels and clamps to first/last option centres. */
    fun tabTouchGoal(start: Float, x: Float, width: Float, count: Int, selectedAtDown: Boolean, moved: Boolean): Float? {
        if (!start.isFinite() || !x.isFinite() || !width.isFinite() || width <= 0f || count < 1) return null
        if (!moved) return if (selectedAtDown) width * (start / width).toInt().coerceIn(0, count - 1) else null
        return (x - width * 0.5f).coerceIn(0f, width * (count - 1))
    }

    fun tabMoved(start: Float, x: Float, hadMoved: Boolean): Boolean = hadMoved || abs(x - start) >= 4f

    /** Engine rubberBand, in paired CSS px / Android dp design units. */
    fun rubberBand(offset: Double, limit: Double, resistance: Double = 0.55): Double =
        if (limit <= 0.0) 0.0 else sign(offset) * limit * (1.0 - 1.0 / (abs(offset) * resistance / limit + 1.0))

    fun pullReach(longSide: Double): Double = if (longSide <= 72.0) {
        4.0 + 0.15 * longSide
    } else minOf(10.0, 3.0 + 0.04 * longSide)

    fun pullTuning(longSide: Double, held: Boolean): Tuning = if (held) {
        Tuning(2.0 * PI / (0.18 + 5e-4 * longSide), 1.0)
    } else Tuning(2.0 * PI / 0.5, 1.0 - 0.42)

    /** Source anisotropy; drift is zero because native drawing does not move the measured host. */
    fun pullScale(width: Double, height: Double, x: Spring, y: Spring): Scale {
        val cap = if (maxOf(width, height) <= 72.0) 0.20 else 0.12
        val kx = minOf(cap, 0.5 * abs(x.x) / width.coerceAtLeast(1.0) + 7e-5 * abs(x.v))
        val ky = minOf(cap, 0.5 * abs(y.x) / height.coerceAtLeast(1.0) + 7e-5 * abs(y.v))
        return Scale(((1.0 + kx) / sqrt(1.0 + ky)).toFloat(), ((1.0 + ky) / sqrt(1.0 + kx)).toFloat())
    }

    /** Source LIGHT radius and backdrop-dependent white mix. */
    fun lightRadiusDp(longSideDp: Float): Float = (0.9f * longSideDp).coerceIn(36f, 180f)

    fun lightStrength(pageLuminance: Float): Float {
        val t = ((pageLuminance - 0.25f) / 0.35f).coerceIn(0f, 1f)
        return 0.16f + (0.30f - 0.16f) * (t * t * (3f - 2f * t))
    }
}
