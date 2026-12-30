package app.hoshino.harness.appearance

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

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
