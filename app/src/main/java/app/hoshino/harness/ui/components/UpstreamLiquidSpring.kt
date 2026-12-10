package app.hoshino.harness.ui.components

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Exact closed-form step of Liquid Glass controls/glass/physics.ts (MIT, Bilal Abdullah Gürşen). */
internal class UpstreamLiquidSpring(initial: Double) {
    var x = initial
        private set
    var velocity = 0.0
        private set

    fun snap(target: Double) {
        x = target
        velocity = 0.0
    }

    fun step(target: Double, omega: Double, zeta: Double, dt: Double): Boolean {
        val d = x - target
        if (zeta > 0.9995) {
            val b = velocity + omega * d
            val e = exp(-omega * dt)
            x = target + (d + b * dt) * e
            velocity = (velocity - omega * b * dt) * e
        } else {
            val wd = omega * sqrt(1.0 - zeta * zeta)
            val b = (velocity + zeta * omega * d) / wd
            val e = exp(-zeta * omega * dt)
            val c = cos(wd * dt)
            val s = sin(wd * dt)
            val value = (d * c + b * s) * e
            x = target + value
            velocity = e * wd * (b * c - d * s) - zeta * omega * value
        }
        val settled = abs(x - target) < 5e-4 * max(1.0, abs(target)) && abs(velocity) < 0.005
        if (settled) snap(target)
        return !settled
    }
}

/** RangeSlider.tsx velocity response in 32-unit track coordinates. */
internal fun sliderStretch(previous: Double, fractionVelocity: Double, length: Double, dt: Double): Double {
    val goal = (fractionVelocity * length * 3e-5 * 3).coerceIn(-0.04, 0.04)
    return previous + (goal - previous) * minOf(1.0, dt * 18)
}
