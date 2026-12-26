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
uniform bool uHasLiquid;
uniform sampler2D uLiquid;
uniform vec4 uLiquidUv;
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
    float strength = clamp(strokeStrength, 0.0, 1.0);

    if (uOperation == 0 || uOperation == 3 || uOperation == 4 || uOperation == 5) {
        float d = segmentDistance(canvasRest, strokeA, strokeB);
        coverage = 1.0 - smoothstep(radius * 0.82, radius, d);
        if (strokeBrush == 1) coverage *= smoothstep(0.18, 0.78, fbm(canvasRest * 18.0 + float(strokeSeed)));
        if (strokeBrush == 2) {
            vec3 dripEnd = strokeB + vec3(0.0, -radius * 2.0, 0.0);
            coverage = max(coverage, capsule(canvasRest, strokeB, dripEnd, radius * 0.32));
            float droplet = length(canvasRest - dripEnd);
            coverage = max(coverage, 1.0 - smoothstep(radius * 0.32, radius * 0.48, droplet));
        }
        if (strokeBrush == 3) coverage = 1.0 - smoothstep(radius * 0.94, radius, d);
        if (strokeBrush == 4) coverage = (1.0 - smoothstep(radius * 0.25, radius, d)) * mix(0.75, 1.0, noise);
        if (strokeBrush == 5) coverage *= mix(0.56, 1.0, noise);
        // Gel forms a smooth meniscus; leave fluid noise and atlas grain to liquid brushes.
        if (uOperation == 5 && strokeBrush == 7) coverage = 1.0 - smoothstep(0.30, 1.0, d / radius);
        if (strokeBrush == 6) {
            // Natural reactive-hyperemia skin mark: richest at centre, smooth Gaussian feather to zero.
            float u = d / radius;
            float gauss = exp(-(u * u) * 3.8);
            float edge = 1.0 - smoothstep(0.75, 1.0, u);
            coverage = gauss * edge * mix(0.84, 1.0, noise);
        }
        if (uOperation == 5 && uHasLiquid) {
            vec2 grain = fract((canvasRest.xy + canvasRest.zy * vec2(0.47, 0.0)) * vec2(0.85, 0.52));
            vec3 texel = texture(uLiquid, mix(uLiquidUv.xy, uLiquidUv.zw, mix(vec2(0.03), vec2(0.97), grain))).rgb;
            color = mix(color, texel * color, 0.55);
        }
    } else if (uOperation == 1) {
        float band = smoothstep(uBandRange.x - 0.04, uBandRange.x + 0.04, canvasRest.y)
                   * (1.0 - smoothstep(uBandRange.y - 0.04, uBandRange.y + 0.04, canvasRest.y));
        coverage = band * (0.55 + 0.45 * fbm(canvasRest * 4.0 + float(strokeSeed)));
    } else if (uOperation == 2) {
        vec3 radii = max(uDecalRadii, vec3(0.0001));
        vec3 delta = (canvasRest - strokeA) / radii;
        float depthFade = 1.0 - smoothstep(0.55, 1.0, delta.z * delta.z);
        float jag = (fbm(delta * 7.0 + float(strokeSeed)) - 0.5) * max(uDecalJagged, 0.0);
        float radial = length(delta);
        float core = 0.0, rim = 0.0;
        if (uDecalStyle == 1) {
            float angle = (fract(float(strokeSeed) * 0.173) - 0.5) * 0.95;
            float x = delta.x * cos(angle) - delta.y * sin(angle);
            float y = delta.x * sin(angle) + delta.y * cos(angle);
            float span = clamp(1.0 - x * x, 0.0, 1.0) * depthFade;
            float taper = mix(0.09, 0.03, abs(x));
            float line = abs(y - 0.12 * sin(x * 3.6 + float(strokeSeed)));
            core = (1.0 - smoothstep(taper * 0.55, taper + 0.02, line)) * span;
            rim = (1.0 - smoothstep(taper + 0.015, taper + 0.18, line)) * (1.0 - core) * span;
            color = mix(vec3(0.62, 0.06, 0.09), vec3(0.26, 0.02, 0.045), core);
            coverage = max(core, rim * 0.35);
        } else if (uDecalStyle == 2) {
            float shape = radial + jag;
            core = 1.0 - smoothstep(0.45, 1.0, shape);
            float mottling = fbm(delta * 5.0 + float(strokeSeed));
            color *= mix(0.60, 1.15, mottling);
            coverage = core * 0.78;
        } else if (uDecalStyle == 3) {
            float shape = radial + jag;
            core = 1.0 - smoothstep(0.45, 0.90, shape);
            rim = smoothstep(0.70, 0.90, shape) * (1.0 - smoothstep(0.90, 1.15, shape));
            color = mix(vec3(0.14, 0.07, 0.045), vec3(0.36, 0.11, 0.06), fbm(delta * 9.0));
            color = mix(color, vec3(0.66, 0.18, 0.12), rim);
            coverage = max(core, rim * 0.72);
        } else if (uDecalStyle == 4) {
            float shape = radial + jag;
            core = 1.0 - smoothstep(0.24, 0.55, shape);
            rim = smoothstep(0.40, 0.62, shape) * (1.0 - smoothstep(0.62, 0.92, shape));
            color = mix(vec3(0.58, 0.05, 0.085), vec3(0.24, 0.015, 0.035), core);
            coverage = max(core, rim * 0.65);
        } else if (uDecalStyle == 5) {
            float ang = (fract(float(strokeSeed) * 0.213) - 0.5) * 0.55;
            float c = cos(ang), s = sin(ang);
            vec2 p = mat2(c, -s, s, c) * delta.xy;
            float sdf = roundedBox(p, vec2(0.82, 0.30), 0.14);
            float pad = roundedBox(p, vec2(0.38, 0.18), 0.08);
            float weave = 0.97 + 0.03 * sin(p.x * 42.0 + float(strokeSeed)) * sin(p.y * 36.0);
            core = (1.0 - smoothstep(-0.02, 0.025, sdf)) * depthFade;
            color = mix(vec3(0.92, 0.86, 0.76), vec3(0.98, 0.96, 0.91), 1.0 - smoothstep(-0.02, 0.02, pad)) * weave;
            coverage = core;
        }
    }

    float amount = clamp(coverage * strength, 0.0, 1.0);
    if (amount <= 0.001) discard;
    if (uOperation == 3) {
        stampColor = vec4(0.0, 0.0, 0.0, amount);
        return;
    }
    if (uOperation == 4 || (uOperation != 2 && strokeChannel != 16)) {
        stampColor = vec4(amount);
        return;
    }
    stampColor = vec4(color * amount, amount);
}
