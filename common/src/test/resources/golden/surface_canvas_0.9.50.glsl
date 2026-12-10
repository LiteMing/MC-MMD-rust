uniform sampler2DArray mmdSurfaceCanvas;
// 1 mask group, 2 paint group, 4 decals (from the uniforms below, no layers), 8 wet film group,
// 16 single layout: each group is one layer. Without 16 each group holds a layer per body half (rest x < 0 / >= 0),
// for materials whose mirrored halves share UVs. Groups: 0 mask RGBA, 1 paint, 2 wet film.
uniform int mmdSurfaceCanvasFlags;
// Wound and bandage decals of this material, evaluated per fragment in rest space (no canvas layers).
// center: xyz + style + 16 * seed; shape: inverse radii + jaggedness; color: rgb + opacity. Newest last.
uniform int mmdDecalCount;
uniform vec4 mmdDecalCenter[24];
uniform vec4 mmdDecalShape[24];
uniform vec4 mmdDecalColor[24];

float mmdCanvasLayer(int group, float side) {
    return (mmdSurfaceCanvasFlags & 16) != 0 ? float(group) : float(group * 2) + side;
}

float mmdDecalFbm(vec3 p) { return 0.65 * mmdSurfaceNoise(p) + 0.35 * mmdSurfaceNoise(p * 2.07 + 13.1); }
float mmdDecalRoundedBox(vec2 p, vec2 halfSize, float radius) {
    vec2 q = abs(p) - halfSize + radius;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
}

// One decal, as the canvas stamper used to bake it (surface_canvas_stamp.frag.glsl, operation 2): premultiplied.
vec4 mmdDecal(vec3 rest, int i) {
    vec4 c = mmdDecalCenter[i], s = mmdDecalShape[i], tint = mmdDecalColor[i];
    vec3 delta = (rest - c.xyz) * s.xyz;
    // Every style fades out before |delta| = 1.15 plus the jagged noise (at most half the jaggedness).
    float reach = 1.15 + 0.5 * s.w;
    if (dot(delta, delta) >= reach * reach) return vec4(0.0);
    float seed = floor(c.w / 16.0);
    int style = int(c.w - seed * 16.0 + 0.5);
    float depthFade = 1.0 - smoothstep(0.55, 1.0, delta.z * delta.z);
    float jag = (mmdDecalFbm(delta * 7.0 + seed) - 0.5) * max(s.w, 0.0);
    float radial = length(delta);
    float core = 0.0, rim = 0.0, coverage = 0.0;
    vec3 color = tint.rgb;
    if (style == 1) {
        float angle = (fract(seed * 0.173) - 0.5) * 0.95;
        float x = delta.x * cos(angle) - delta.y * sin(angle);
        float y = delta.x * sin(angle) + delta.y * cos(angle);
        float span = clamp(1.0 - x * x, 0.0, 1.0) * depthFade;
        float taper = mix(0.09, 0.03, abs(x));
        float line = abs(y - 0.12 * sin(x * 3.6 + seed));
        core = (1.0 - smoothstep(taper * 0.55, taper + 0.02, line)) * span;
        rim = (1.0 - smoothstep(taper + 0.015, taper + 0.18, line)) * (1.0 - core) * span;
        color = mix(vec3(0.62, 0.06, 0.09), vec3(0.26, 0.02, 0.045), core);
        coverage = max(core, rim * 0.35);
    } else if (style == 2) {
        float shape = radial + jag;
        core = 1.0 - smoothstep(0.45, 1.0, shape);
        color *= mix(0.60, 1.15, mmdDecalFbm(delta * 5.0 + seed));
        coverage = core * 0.78;
    } else if (style == 3) {
        float shape = radial + jag;
        core = 1.0 - smoothstep(0.45, 0.90, shape);
        rim = smoothstep(0.70, 0.90, shape) * (1.0 - smoothstep(0.90, 1.15, shape));
        color = mix(vec3(0.14, 0.07, 0.045), vec3(0.36, 0.11, 0.06), mmdDecalFbm(delta * 9.0));
        color = mix(color, vec3(0.66, 0.18, 0.12), rim);
        coverage = max(core, rim * 0.72);
    } else if (style == 4) {
        float shape = radial + jag;
        core = 1.0 - smoothstep(0.24, 0.55, shape);
        rim = smoothstep(0.40, 0.62, shape) * (1.0 - smoothstep(0.62, 0.92, shape));
        color = mix(vec3(0.58, 0.05, 0.085), vec3(0.24, 0.015, 0.035), core);
        coverage = max(core, rim * 0.65);
    } else if (style == 5) {
        float ang = (fract(seed * 0.213) - 0.5) * 0.55;
        float cs = cos(ang), sn = sin(ang);
        vec2 p = mat2(cs, -sn, sn, cs) * delta.xy;
        float sdf = mmdDecalRoundedBox(p, vec2(0.82, 0.30), 0.14);
        float pad = mmdDecalRoundedBox(p, vec2(0.38, 0.18), 0.08);
        float weave = 0.97 + 0.03 * sin(p.x * 42.0 + seed) * sin(p.y * 36.0);
        core = (1.0 - smoothstep(-0.02, 0.025, sdf)) * depthFade;
        color = mix(vec3(0.92, 0.86, 0.76), vec3(0.98, 0.96, 0.91), 1.0 - smoothstep(-0.02, 0.02, pad)) * weave;
        coverage = core;
    }
    float amount = clamp(coverage * clamp(tint.a, 0.0, 1.0), 0.0, 1.0);
    return amount <= 0.001 ? vec4(0.0) : vec4(color * amount, amount);
}

// All decals composited in order (src over, premultiplied), as the stamper blended them into the decal layer.
vec4 mmdDecals(vec3 rest) {
    vec4 sum = vec4(0.0);
    int n = min(mmdDecalCount, 24);
    for (int i = 0; i < n; i++) {
        vec4 d = mmdDecal(rest, i);
        sum = d + sum * (1.0 - d.a);
    }
    return sum;
}

vec2 mmdSmoothCanvasUv(vec2 uv) {
    vec2 texSize = vec2(textureSize(mmdSurfaceCanvas, 0).xy);
    if (texSize.x <= 1.5 || texSize.y <= 1.5) return uv;
    vec2 t = uv * texSize + 0.5;
    vec2 f = fract(t);
    return (floor(t) + f * f * (3.0 - 2.0 * f) - 0.5) / texSize;
}

vec3 mmdSurfaceCanvasColor(vec3 albedo, vec2 uv, vec3 rest, int faceShading) {
    if (mmdSurfaceCanvasFlags == 0) return albedo;
    float side = rest.x >= 0.0 ? 1.0 : 0.0;
    vec2 sampleUv = mmdSmoothCanvasUv(uv);
    if ((mmdSurfaceCanvasFlags & 1) != 0) {
        vec4 mask = texture(mmdSurfaceCanvas, vec3(sampleUv, mmdCanvasLayer(0, side)));
        if (faceShading != 2) {
            float dirt = clamp(mask.r, 0.0, 1.0);
            if (dirt > 0.005) {
                float grain = 0.65 * mmdSurfaceNoise(rest * 38.0) + 0.35 * mmdSurfaceNoise(rest * 84.0 + 7.3);
                float dirtEdge = clamp(dirt + (grain - 0.5) * 0.14 * smoothstep(0.02, 0.25, dirt), 0.0, 1.0);
                albedo *= mix(vec3(1.0), vec3(0.34, 0.27, 0.18) * mix(0.88, 1.12, grain), dirtEdge * 0.76);
            }
        }
        albedo = mix(albedo, vec3(1.0, 0.48, 0.46), clamp(mask.b, 0.0, 1.0) * 0.24);
        albedo = mix(albedo, vec3(0.20, 0.17, 0.15), clamp(mask.a, 0.0, 1.0) * 0.72);
        float blood = clamp(mask.g, 0.0, 1.0);
        float bloodAa = max(fwidth(blood) * 1.25, 0.02);
        if (blood > 0.015) {
            float micro = (0.7 * mmdSurfaceNoise(rest * 28.0) + 0.3 * mmdSurfaceNoise(rest * 68.0 + 11.7) - 0.5) * 0.20;
            float edgeBand = smoothstep(0.03, 0.22, blood) * (1.0 - smoothstep(0.72, 0.96, blood));
            float contour = blood + micro * edgeBand;
            float bloodMask = smoothstep(0.22 - bloodAa, 0.22 + bloodAa, contour) * smoothstep(0.02, 0.18, blood);
            float rim = smoothstep(0.20, 0.34, contour) * (1.0 - smoothstep(0.36, 0.58, contour));
            vec3 bloodColor = mix(vec3(0.54, 0.04, 0.07), vec3(0.24, 0.015, 0.03), smoothstep(0.45, 0.95, contour));
            bloodColor *= 1.0 - 0.28 * rim;
            albedo = mix(albedo, mix(albedo * bloodColor, bloodColor, 0.80), bloodMask);
        }
    }
    if ((mmdSurfaceCanvasFlags & 4) != 0) {
        vec4 decal = mmdDecals(rest);
        float decalAa = max(fwidth(decal.a) * 1.15, 0.02);
        if (decal.a >= 2.0 / 255.0) {
            vec3 decalRgb = clamp(decal.rgb / max(decal.a, 1e-4), 0.0, 1.0);
            float crisp = smoothstep(0.36 - decalAa, 0.36 + decalAa, decal.a);
            float decalAlpha = mix(decal.a, max(decal.a, crisp), smoothstep(0.25, 0.55, decal.a));
            albedo = mix(albedo, decalRgb, clamp(decalAlpha, 0.0, 1.0));
        }
    }
    if ((mmdSurfaceCanvasFlags & 2) != 0) {
        vec4 paint = texture(mmdSurfaceCanvas, vec3(sampleUv, mmdCanvasLayer(1, side)));
        float paintAa = max(fwidth(paint.a) * 1.25, 0.025);
        if (paint.a >= 2.0 / 255.0) {
            vec3 paintRgb = clamp(paint.rgb / max(paint.a, 1e-4), 0.0, 1.0);
            float paintAlpha = mix(paint.a, 1.0, smoothstep(0.28 - paintAa, 0.28 + paintAa, paint.a));
            albedo = mix(albedo, paintRgb, clamp(paintAlpha, 0.0, 1.0));
        }
    }
    if ((mmdSurfaceCanvasFlags & 8) != 0) {
        vec4 film = texture(mmdSurfaceCanvas, vec3(sampleUv, mmdCanvasLayer(2, side)));
        if (film.a > 0.006) {
            vec3 liquid = clamp(film.rgb / film.a, 0.0, 1.0);
            float gloss = pow(mmdSurfaceNoise(rest * vec3(28.0, 6.0, 28.0)), 4.0);
            albedo = mix(albedo, mix(albedo * 0.7, liquid, 0.34) + gloss * 0.24, film.a);
        }
    }
    return albedo;
}
