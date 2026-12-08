#version 330 core
in vec3 canvasRest;
in vec2 canvasUv;
layout(location = 0) out vec4 stampColor;
/* MMD_SURFACE_NOISE */
uniform vec3 strokeA;
uniform vec3 strokeB;
uniform float strokeRadius;
uniform float strokeStrength;
uniform int strokeChannel;
uniform int strokeBrush;
uniform int strokeSeed;
uniform int uSide;
uniform int uOperation;
uniform int uDecalStyle;
uniform vec4 uStampColor;
uniform vec2 uBandRange;
uniform vec3 uDecalRadii;
uniform float uDecalJagged;

float segmentDistance(vec3 p, vec3 a, vec3 b) {
    vec3 ab = b - a;
    float t = clamp(dot(p - a, ab) / max(dot(ab, ab), 1e-8), 0.0, 1.0);
    return length(p - a - t * ab);
}
float fbm(vec3 p) { return 0.65 * mmdSurfaceNoise(p) + 0.35 * mmdSurfaceNoise(p * 2.07 + 13.1); }
float capsule(vec3 p, vec3 a, vec3 b, float r) { return 1.0 - smoothstep(r * 0.82, r, segmentDistance(p, a, b)); }
float roundedBox(vec2 p, vec2 halfSize, float radius) {
    vec2 q = abs(p) - halfSize + radius;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
}
void main() {
    if ((uSide == 0 && canvasRest.x > 0.08) || (uSide == 1 && canvasRest.x < -0.08)) discard;
    float radius = max(strokeRadius, 0.0001);
    float noise = fbm(canvasRest * 11.0 + float(strokeSeed));
    float coverage = 0.0;
    vec3 color = uStampColor.rgb;
    float alpha = clamp(strokeStrength, 0.0, 1.0);

    if (uOperation == 0) {
        float d = segmentDistance(canvasRest, strokeA, strokeB);
        coverage = 1.0 - smoothstep(radius * 0.82, radius, d);
        if (strokeBrush == 1) coverage *= smoothstep(0.18, 0.78, fbm(canvasRest * 18.0 + float(strokeSeed)));
        if (strokeBrush == 2) {
            vec3 dripEnd = strokeB + vec3(0.0, -radius * 2.0, 0.0);
            coverage = max(coverage, capsule(canvasRest, strokeB, dripEnd, radius * 0.32));
            float droplet = length(canvasRest - dripEnd);
            coverage = max(coverage, 1.0 - smoothstep(radius * 0.32, radius * 0.48, droplet));
        }
        if (strokeBrush == 3) coverage = 1.0 - smoothstep(radius * 0.96, radius, d);
        if (strokeBrush == 4) coverage = (1.0 - smoothstep(radius * 0.25, radius, d)) * (1.0 - smoothstep(0.25, 0.9, noise));
    } else if (uOperation == 1) {
        float band = smoothstep(uBandRange.x - 0.04, uBandRange.x + 0.04, canvasRest.y)
                   * (1.0 - smoothstep(uBandRange.y - 0.04, uBandRange.y + 0.04, canvasRest.y));
        coverage = band * (0.55 + 0.45 * fbm(canvasRest * 4.0 + float(strokeSeed)));
    } else if (uOperation == 2) {
        vec3 radii = max(uDecalRadii, vec3(0.0001));
        vec3 delta = (canvasRest - strokeA) / radii;
        float jag = (fbm(delta * 7.0 + float(strokeSeed)) - 0.5) * max(uDecalJagged, 0.0);
        float radial = length(delta);
        float core = 0.0, rim = 0.0;
        if (uDecalStyle == 1) {
            float angle = 0.22 * sin(delta.y * 5.0 + float(strokeSeed));
            float x = delta.x * cos(angle) - delta.y * sin(angle);
            float y = delta.x * sin(angle) + delta.y * cos(angle);
            float taper = mix(0.09, 0.025, smoothstep(-0.85, 0.85, x));
            float line = abs(y - 0.12 * sin(x * 3.6));
            core = 1.0 - smoothstep(taper * 0.65, taper + 0.018, line);
            rim = (1.0 - smoothstep(taper + 0.015, taper + 0.16, line)) * (1.0 - core);
            color = mix(vec3(0.52, 0.035, 0.075), vec3(0.259, 0.024, 0.047), core);
            alpha *= max(core, rim * 0.25);
        } else if (uDecalStyle == 2) {
            float shape = radial + jag;
            core = 1.0 - smoothstep(0.48, 1.0, shape);
            float mottling = fbm(delta * 5.0 + float(strokeSeed));
            color *= mix(0.55, 1.18, mottling);
            rim = 1.0 - smoothstep(0.88, 1.12, shape);
        } else if (uDecalStyle == 3) {
            float shape = radial + jag;
            core = 1.0 - smoothstep(0.45, 0.9, shape);
            rim = smoothstep(0.72, 0.9, shape) * (1.0 - smoothstep(0.9, 1.15, shape));
            color = mix(vec3(0.16, 0.075, 0.045), vec3(0.34, 0.09, 0.055), fbm(delta * 9.0));
            color = mix(color, vec3(0.64, 0.16, 0.12), rim);
        } else if (uDecalStyle == 4) {
            float shape = radial + jag;
            core = 1.0 - smoothstep(0.28, 0.57, shape);
            rim = smoothstep(0.42, 0.62, shape) * (1.0 - smoothstep(0.62, 0.9, shape));
            color = mix(vec3(0.25, 0.015, 0.035), vec3(0.58, 0.045, 0.08), rim);
        } else if (uDecalStyle == 5) {
            float c = cos(strokeB.z), s = sin(strokeB.z);
            vec2 p = mat2(c, -s, s, c) * delta.xy;
            float sdf = roundedBox(p, vec2(0.95, 0.27), 0.16);
            float pad = roundedBox(p, vec2(0.42, 0.18), 0.1);
            float weave = fbm(vec3(p * 38.0, delta.z * 16.0));
            core = 1.0 - smoothstep(-0.02, 0.02, sdf);
            color = mix(vec3(0.78, 0.70, 0.56), vec3(0.96, 0.91, 0.79), 1.0 - smoothstep(-0.02, 0.02, pad));
            color *= 0.97 + weave * 0.06;
            rim = 1.0 - smoothstep(0.0, 0.09, abs(sdf));
        }
        coverage = max(core, rim * (uDecalStyle == 1 ? 0.22 : 0.12));
        alpha *= coverage;
    }

    if (uOperation == 3) {
        float amount = clamp(coverage * alpha, 0.0, 1.0);
        stampColor = vec4(0.0, 0.0, 0.0, amount);
        return;
    }
    if (uOperation == 4) {
        float amount = clamp(coverage * alpha, 0.0, 1.0);
        stampColor = vec4(amount);
        return;
    }
    float amount = clamp(coverage * alpha, 0.0, 1.0);
    if (amount <= 0.001) discard;
    stampColor = vec4(color * amount, amount);
}
