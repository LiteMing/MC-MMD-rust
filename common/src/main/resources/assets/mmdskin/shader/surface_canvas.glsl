uniform sampler2DArray mmdSurfaceCanvas;
uniform int mmdSurfaceCanvasFlags;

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
        vec4 mask = texture(mmdSurfaceCanvas, vec3(sampleUv, side));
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
        vec4 decal = texture(mmdSurfaceCanvas, vec3(sampleUv, 4.0 + side));
        float decalAa = max(fwidth(decal.a) * 1.15, 0.02);
        if (decal.a >= 2.0 / 255.0) {
            vec3 decalRgb = clamp(decal.rgb / max(decal.a, 1e-4), 0.0, 1.0);
            float crisp = smoothstep(0.36 - decalAa, 0.36 + decalAa, decal.a);
            float decalAlpha = mix(decal.a, max(decal.a, crisp), smoothstep(0.25, 0.55, decal.a));
            albedo = mix(albedo, decalRgb, clamp(decalAlpha, 0.0, 1.0));
        }
    }
    if ((mmdSurfaceCanvasFlags & 2) != 0) {
        vec4 paint = texture(mmdSurfaceCanvas, vec3(sampleUv, 2.0 + side));
        float paintAa = max(fwidth(paint.a) * 1.25, 0.025);
        if (paint.a >= 2.0 / 255.0) {
            vec3 paintRgb = clamp(paint.rgb / max(paint.a, 1e-4), 0.0, 1.0);
            float paintAlpha = mix(paint.a, 1.0, smoothstep(0.28 - paintAa, 0.28 + paintAa, paint.a));
            albedo = mix(albedo, paintRgb, clamp(paintAlpha, 0.0, 1.0));
        }
    }
    if ((mmdSurfaceCanvasFlags & 8) != 0) {
        vec4 film = texture(mmdSurfaceCanvas, vec3(sampleUv, 6.0 + side));
        if (film.a > 0.006) {
            vec3 liquid = clamp(film.rgb / film.a, 0.0, 1.0);
            float gloss = pow(mmdSurfaceNoise(rest * vec3(28.0, 6.0, 28.0)), 4.0);
            albedo = mix(albedo, mix(albedo * 0.7, liquid, 0.34) + gloss * 0.24, film.a);
        }
    }
    return albedo;
}
