package app.hoshino.harness.appearance

import android.graphics.BitmapShader
import kotlin.math.max
import kotlin.math.min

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
