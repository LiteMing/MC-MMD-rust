uniform int mmdPatchCount;
uniform vec4 mmdPatchCenter[16]; // rest center and opacity
uniform vec4 mmdPatchShape[16];  // inverse PMX radii and grain amount
uniform vec4 mmdPatchPaint[16];  // tint and stable seed
uniform vec4 mmdPatchDetail[16]; // normal strength, solid-color mode, style, jaggedness

const int STYLE_SOFT = 0;
const int STYLE_CUT = 1;
const int STYLE_BRUISE = 2;
const int STYLE_BURN = 3;
const int STYLE_PUNCTURE = 4;
const int STYLE_BLOOD = 5;
const int STYLE_BANDAGE = 6;

vec3 mmdSurfaceColor(vec3 albedo, vec3 rest) {
    for (int i = 0; i < mmdPatchCount; i++) {
        vec3 delta = (rest - mmdPatchCenter[i].xyz) * mmdPatchShape[i].xyz;
        float d = dot(delta, delta);
        int style = int(floor(mmdPatchDetail[i].z + 0.5));
        float opacity = mmdPatchCenter[i].w;
        float grain = mmdPatchShape[i].w;
        vec3 tint = mmdPatchPaint[i].rgb;
        float seed = mmdPatchPaint[i].w;
        float jagged = mmdPatchDetail[i].w;

        if (style == STYLE_SOFT) {
            if (d >= 1.0) continue;
            float mask = (1.0 - smoothstep(0.0, 1.0, d)) * opacity;
            if (grain > 0.0) {
                vec3 p = delta * 3.0 + seed;
                float grainNoise = smoothstep(.20, .70, .7 * mmdPatchNoise(p) + .3 * mmdPatchNoise(3.1 * p));
                mask *= mix(1.0, grainNoise, grain);
            }
            vec3 color = mmdPatchDetail[i].y > 0.5 ? tint : albedo * tint;
            albedo = mix(albedo, color, mask);
            continue;
        }

        if (d >= 3.0) continue;

        if (style == STYLE_CUT || style == STYLE_BANDAGE) {
            bool sideFacing = mmdPatchShape[i].x < mmdPatchShape[i].z;
            float u = sideFacing ? delta.z : delta.x;
            float v = delta.y;
            float w = sideFacing ? delta.x : delta.z;
            if (abs(u) > 1.35 || abs(v) > 1.35 || abs(w) > 1.05) continue;
            float depth = 1.0 - smoothstep(0.55, 1.0, w * w);

            if (style == STYLE_CUT) {
                float angle = (fract(seed * 0.173) - 0.5) * 0.95;
                vec2 rotated = vec2(cos(angle) * u - sin(angle) * v, sin(angle) * u + cos(angle) * v);
                u = rotated.x;
                v = rotated.y + 0.14 * sin(rotated.x * 3.0 + seed * 0.7);
                float taper = clamp(1.0 - u * u, 0.0, 1.0);
                if (taper <= 0.0) continue;
                float n = mmdPatchNoise(delta * 5.2 + seed);
                float edgeNoise = (n - 0.5) * max(0.08, jagged) * 0.16;
                float halo = (1.0 - smoothstep(0.10 + edgeNoise, 0.72 + edgeNoise, abs(v) * 5.5)) * taper * depth;
                float lip = (1.0 - smoothstep(0.045 + edgeNoise, 0.25 + edgeNoise, abs(v) * 7.0)) * taper * depth;
                float core = (1.0 - smoothstep(0.018, 0.075, abs(v))) * taper * depth;
                albedo = mix(albedo, albedo * vec3(0.92, 0.56, 0.56), halo * opacity * 0.42);
                albedo = mix(albedo, mix(albedo * tint, tint, 0.80), lip * opacity);
                albedo = mix(albedo, tint * 0.42, core * opacity * 0.94);
            } else {
                float angle = (fract(seed * 0.213) - 0.5) * 0.55;
                vec2 q = vec2(cos(angle) * u - sin(angle) * v, sin(angle) * u + cos(angle) * v);
                vec2 halfSize = vec2(0.76, 0.34);
                float corner = 0.14;
                vec2 centered = abs(q) - (halfSize - vec2(corner));
                float sdf = length(max(centered, 0.0)) + min(max(centered.x, centered.y), 0.0) - corner;
                float strip = 1.0 - smoothstep(0.0, 0.035, sdf);
                float shadow = (1.0 - smoothstep(0.0, 0.055, sdf)) * smoothstep(-0.035, 0.0, sdf);
                albedo = mix(albedo, albedo * 0.84, shadow * depth * opacity);
                vec3 cloth = mix(tint, vec3(0.98, 0.96, 0.92), 0.55 * (1.0 - smoothstep(0.035, 0.13, abs(q.y))));
                float weave = 1.0 + 0.035 * sin(q.x * 42.0 + seed) * sin(q.y * 36.0 + seed * 0.7);
                cloth *= weave;
                albedo = mix(albedo, cloth, strip * depth * opacity);
            }
            continue;
        }

        float n = 0.65 * mmdPatchNoise(delta * 3.0 + seed)
                + 0.35 * mmdPatchNoise(delta * 6.8 + seed * 1.37);
        float effD = d;
        if (style == STYLE_BRUISE) {
            effD += (n - 0.5) * max(0.35, jagged) * 0.95;
            if (effD >= 1.0) continue;
            float edge = 1.0 - smoothstep(0.38, 1.0, effD);
            float mid = 1.0 - smoothstep(0.12, 0.78, effD);
            float core = 1.0 - smoothstep(0.0, 0.42, effD);
            vec3 periphery = vec3(0.62, 0.34, 0.28);
            vec3 midColor = tint;
            vec3 coreColor = tint * 0.62;
            vec3 col = mix(albedo * periphery, periphery, 0.28);
            col = mix(col, mix(albedo * midColor, midColor, 0.28), mid);
            col = mix(col, mix(albedo * coreColor, coreColor, 0.28), core);
            albedo = mix(albedo, col, edge * opacity);
        } else if (style == STYLE_BURN) {
            effD += (n - 0.5) * max(0.55, jagged) * 1.05;
            if (effD >= 1.04) continue;
            float erythema = 1.0 - smoothstep(0.52, 1.04, effD);
            float core = 1.0 - smoothstep(0.20, 0.70, effD);
            float crackNoise = mmdPatchNoise(delta * 8.0 + seed * 1.91);
            vec3 charred = mix(vec3(0.11, 0.07, 0.06), tint * 0.55, crackNoise);
            albedo = mix(albedo, vec3(0.68, 0.23, 0.18), erythema * opacity * 0.72);
            albedo = mix(albedo, charred, core * opacity * 0.96);
        } else if (style == STYLE_PUNCTURE) {
            effD += (n - 0.5) * max(0.25, jagged) * 0.78;
            if (effD >= 1.0) continue;
            float halo = 1.0 - smoothstep(0.34, 1.0, effD);
            float rim = 1.0 - smoothstep(0.28, 0.62, effD);
            float core = 1.0 - smoothstep(0.16, 0.28, effD);
            albedo = mix(albedo, albedo * vec3(0.55, 0.35, 0.38), halo * opacity * 0.38);
            albedo = mix(albedo, tint, rim * opacity);
            albedo = mix(albedo, tint * 0.34, core * opacity * 0.96);
        } else if (style == STYLE_BLOOD) {
            float drip = mmdPatchNoise(vec3(delta.x * 5.2, 0.0, delta.z * 5.2) + seed * 0.73);
            vec3 dripDelta = delta;
            if (dripDelta.y < 0.0) dripDelta.y /= 1.0 + 0.65 * drip;
            float dDrip = dot(dripDelta, dripDelta);
            float bloodNoise = 0.65 * mmdPatchNoise(dripDelta * 3.0 + seed)
                             + 0.35 * mmdPatchNoise(dripDelta * 6.8 + seed * 1.37);
            effD = dDrip + (bloodNoise - 0.5) * max(0.55, jagged) * 1.15;
            float blot = 1.0 - smoothstep(0.68, 0.96, effD);
            float pooledRim = smoothstep(0.58, 0.76, effD) * (1.0 - smoothstep(0.76, 0.92, effD));
            float satelliteNoise = mmdPatchNoise(delta * 10.5 + seed * 2.1);
            float satellite = smoothstep(0.82, 0.88, satelliteNoise) * (1.0 - smoothstep(0.75, 1.15, d));
            float mask = max(blot, satellite);
            if (mask <= 0.001) continue;
            vec3 blood = mix(tint, tint * 0.62, pooledRim);
            vec3 col = mix(albedo * blood, blood, 0.75);
            albedo = mix(albedo, col, mask * opacity);
        }
    }
    return albedo;
}

// Convert restrained, style-specific rest-space relief into a view-space normal.
vec3 mmdSurfaceNormal(vec3 normal, vec3 viewPos, vec3 rest) {
    float height = 0.0;
    for (int i = 0; i < mmdPatchCount; i++) {
        float strength = mmdPatchDetail[i].x;
        if (strength <= 0.0) continue;
        int style = int(floor(mmdPatchDetail[i].z + 0.5));
        if (style == STYLE_SOFT || style == STYLE_BRUISE || style == STYLE_BLOOD) continue;

        vec3 delta = (rest - mmdPatchCenter[i].xyz) * mmdPatchShape[i].xyz;
        float d = dot(delta, delta);
        if (d >= 2.0) continue;
        float seed = mmdPatchPaint[i].w;
        float jagged = mmdPatchDetail[i].w;
        float patchHeight = 0.0;
        if (style == STYLE_CUT) {
            bool sideFacing = mmdPatchShape[i].x < mmdPatchShape[i].z;
            float u = sideFacing ? delta.z : delta.x;
            float v = delta.y;
            float w = sideFacing ? delta.x : delta.z;
            float angle = (fract(seed * 0.173) - 0.5) * 0.95;
            vec2 rotated = vec2(cos(angle) * u - sin(angle) * v, sin(angle) * u + cos(angle) * v);
            float curvedV = rotated.y + 0.14 * sin(rotated.x * 3.0 + seed * 0.7);
            float crease = 1.0 - smoothstep(0.015, 0.075, abs(curvedV));
            float taper = clamp(1.0 - rotated.x * rotated.x, 0.0, 1.0);
            float depth = 1.0 - smoothstep(0.55, 1.0, w * w);
            patchHeight = -0.004 * strength * crease * taper * depth;
        } else if (style == STYLE_PUNCTURE) {
            float pit = 1.0 - smoothstep(0.10, 0.38, d);
            patchHeight = -0.004 * strength * pit;
        } else if (style == STYLE_BURN) {
            float n = mmdPatchNoise(delta * 4.5 + seed);
            float crust = 1.0 - smoothstep(0.34, 1.0, d + (n - 0.5) * max(0.55, jagged) * 0.65);
            patchHeight = 0.006 * strength * crust * (0.65 + 0.35 * n);
        } else if (style == STYLE_BANDAGE) {
            bool sideFacing = mmdPatchShape[i].x < mmdPatchShape[i].z;
            float u = sideFacing ? delta.z : delta.x;
            float v = delta.y;
            float w = sideFacing ? delta.x : delta.z;
            float angle = (fract(seed * 0.213) - 0.5) * 0.55;
            vec2 q = vec2(cos(angle) * u - sin(angle) * v, sin(angle) * u + cos(angle) * v);
            vec2 centered = abs(q) - vec2(0.62, 0.20);
            float sdf = length(max(centered, 0.0)) + min(max(centered.x, centered.y), 0.0) - 0.14;
            float plateau = 1.0 - smoothstep(-0.02, 0.04, sdf);
            float depth = 1.0 - smoothstep(0.55, 1.0, w * w);
            patchHeight = 0.008 * strength * plateau * depth;
        }
        height += patchHeight;
    }
    vec3 dpdx = dFdx(viewPos), dpdy = dFdy(viewPos);
    vec3 r1 = cross(dpdy, normal), r2 = cross(normal, dpdx);
    float determinant = dot(dpdx, r1);
    float heightDx = dFdx(height), heightDy = dFdy(height);
    if (abs(height) < 1e-6 || abs(determinant) < 1e-10) return normal;
    vec3 gradient = sign(determinant) * (heightDx * r1 + heightDy * r2);
    return normalize(abs(determinant) * normal - gradient);
}
