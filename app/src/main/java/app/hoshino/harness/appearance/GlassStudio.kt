package app.hoshino.harness.appearance

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Liquid Glass, MIT, Copyright (c) 2026 Bilal Abdullah Gürşen.
 * src/controls/glass/runtime.ts:307–330 (edge lighting), 648–667 (half-degree aim),
 * 789–799 (one-pole exposure). Source 54339a38f2c8df4fd52243ece1e813cc4eeeaa86.
 * This optical profile is studio lighting, not a projection of the user's window.
 */
internal data class GlassAim(val x: Float, val y: Float, val mix: Float) {
    companion object {
        val Rest = GlassAim(0f, -1f, 0f)
        fun from(dx: Float, dy: Float, mix: Float): GlassAim {
            if (!dx.isFinite() || !dy.isFinite() || !mix.isFinite() || mix <= 0f) return Rest
            val k = if (hypot(dx, dy) > .5f) (atan2(dy.toDouble(), dx.toDouble()) * (360 / PI)).roundToInt() else -180
            val angle = k * PI / 360
            return GlassAim(cos(angle).toFloat(), sin(angle).toFloat(), mix.coerceAtMost(1f))
        }
        fun advance(current: Float, active: Boolean, dt: Float): Float {
            val target = if (active) 1f else 0f
            val next = current + (target - current) * (dt.coerceIn(0f, 1f / 30) * 6f).coerceAtMost(1f)
            return if (kotlin.math.abs(next - target) < .002f) target else next
        }
    }
}

// Use the same point light and cool/warm bounce for actual track content, shaped labels
// and general glass material. The owned track or text still supplies transmission.
internal const val STUDIO_EDGE_AGSL = """
uniform float3 uPointerAim;
float3 studioEdge(float2 dir, float nx, float ly, float depth, float normalZ,
                  float rim, float rimStrength, float fresnelStrength, float causticStrength) {
    float right = clamp(dir.x, 0.0, 1.0), left = clamp(-dir.x, 0.0, 1.0);
    float down = clamp(dir.y, 0.0, 1.0);
    float studio = right * right * exp(-ly * ly) * 0.9 + down * down * 0.2 + left * left * 0.55;
    float lightCos = dot(dir, uPointerAim.xy);
    float facing = clamp(lightCos, 0.0, 1.0), away = clamp(-lightCos, 0.0, 1.0);
    float lean = uPointerAim.z * 0.4;
    float aimed = facing * facing * 0.9 + away * away * 0.55;
    float back = mix(left, away, lean), front = mix(right, facing, lean);
    float3 tint = mix(float3(0.82, 0.9, 1.08), float3(1.2, 0.95, 0.78), 1.0 - smoothstep(-0.5, 0.1, nx));
    float3 rimColor = mix(mix(float3(1.0), tint, down * 0.6), float3(0.12, 0.6, 1.2), back * 0.85);
    float fresnel = pow(clamp(1.0 - normalZ, 0.0, 1.0), 6.0) * front * fresnelStrength;
    float caustic = smoothstep(0.72, 0.98, depth) * down * causticStrength;
    return rimColor * (rim * mix(studio, aimed, lean) * rimStrength + fresnel) + float3(1.0,0.92,0.86) * caustic;
}
"""
