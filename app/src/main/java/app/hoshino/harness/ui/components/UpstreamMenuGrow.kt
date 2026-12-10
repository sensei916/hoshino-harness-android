package app.hoshino.harness.ui.components

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Liquid Glass (MIT) · upstream 54339a38f2c8df4fd52243ece1e813cc4eeeaa86.
 * Native port of the single-body GlassMenu ("grow"), not the two-body stretch or popover.
 * engine.ts:647–654,833–869; glass-popup.tsx:350–357,665–689,768–785,1064–1081.
 * The upstream QUICK preset is selected here for frequently opened phone menus.
 */
internal object MenuGrow {
    data class Box(val l: Double, val t: Double, val r: Double, val b: Double)
    data class Frame(val box: Box, val radius: Double)
    fun smooth(a: Double, b: Double, p: Double): Double {
        val t = ((p - a) / (b - a)).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
    }
    private fun mix(a: Double, b: Double, p: Double): Double = a + (b - a) * p

    // Coordinates may be device pixels; halfCssPx and panel radius are scaled with the display.
    fun frame(a: Box, c: Box, radius: Double, density: Double, p: Double): Frame {
        val aw = a.r - a.l; val ah = a.b - a.t; val w = c.r - c.l; val h = c.b - c.t
        val ax = (a.l + a.r) / 2; val ay = (a.t + a.b) / 2
        val cx = (c.l + c.r) / 2; val cy = (c.t + c.b) / 2
        val halfCssPx = .5 * density
        val apartY = c.t >= a.b - halfCssPx || c.b <= a.t + halfCssPx
        val apartX = c.l >= a.r - halfCssPx || c.r <= a.l + halfCssPx
        val alongY = if (apartY == apartX) abs(cy - ay) / max(h, density) >= abs(cx - ax) / max(w, density) else apartY
        fun ease(leads: Boolean) = when {
            p >= 1.0 -> p // Deliberately not clamped: the spring overshoots before settling.
            leads -> 1.0 - (1.0 - max(p, 0.0)).pow(1.6)
            else -> max(p, 0.0).pow(1.4)
        }
        val x = ease(!alongY); val y = ease(alongY)
        val hx = max(mix(aw / 2, w / 2, x), halfCssPx)
        val hy = max(mix(ah / 2, h / 2, y), halfCssPx)
        val ex = mix(ax, cx, x); val ey = mix(ay, cy, y)
        val half = min(hx, hy); val far = p.coerceIn(0.0, 1.0)
        val own = mix(min(aw, ah) / 2, min(radius, half), far)
        val round = min(half, max(own, 2.0 * .34 * half))
        return Frame(Box(ex-hx, ey-hy, ex+hx, ey+hy), min(half, mix(own, round, 1.0 - smooth(.35, .8, far))))
    }

    class Clock {
        private val body = UpstreamLiquidSpring(0.0)
        val position get() = body.x
        val velocity get() = body.velocity
        var ink: Double = 0.0
            private set
        fun snap(open: Boolean) {
            val goal = if (open) 1.0 else 0.0
            body.snap(goal); ink = goal
        }
        fun step(open: Boolean, dt: Double): Boolean {
            val moving = body.step(if (open) 1.0 else 0.0, 2.0 * PI / (if (open) .4 else .27), if (open) .82 else .9, dt)
            val follows = smooth(.4, .9, body.x.coerceIn(0.0, 1.0))
            ink = if (open) follows else min(follows, max(0.0, ink - dt / .12))
            if (!open && body.x <= .012 && abs(body.velocity) <= .15) { snap(false); return false }
            return moving
        }
    }
}
