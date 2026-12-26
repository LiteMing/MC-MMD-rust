uniform sampler2DArray mmdSurfaceCanvas;
// 1 mask group, 2 paint group, 4 decals (from the uniforms below, no layers), 8 wet film group,
// 16 single layout: each group is one layer. Without 16 each group holds a layer per body half (rest x < 0 / >= 0),
// for materials whose mirrored halves share UVs. 32 gel. Groups: 0 mask RGBA, 1 paint, 2 wet film, 3 gel.
uniform int mmdSurfaceCanvasFlags;
// Decals of this material (wounds, pads, strips), evaluated per fragment in rest space (no canvas layers).
// Grid path: a rest-space index grid in mmdDecalData (RGBA32F, read with texelFetch) names, per cell, up to
// eight decals newest last; their rows follow the cells in the same texture, so the count costs no fragment time.
// Fallback (no spare texture units): the newest 24 preset decals from uniforms, without normals or strips.
uniform int mmdDecalCount;
uniform vec4 mmdDecalCenter[24];
uniform vec4 mmdDecalShape[24];
uniform vec4 mmdDecalColor[24];
uniform int mmdDecalGridOn;
uniform sampler2D mmdDecalData;
uniform sampler2D mmdDecalStripTexture;
uniform int mmdDecalStripTextured;
uniform vec3 mmdDecalGridOrigin;
uniform float mmdDecalGridInvCell;
uniform ivec3 mmdDecalGridSize;
uniform int mmdDecalDataWidth;
// Looks of the mask channels (SurfaceChannels), applied in order. Four vec4 per slot:
// (mode, component, strength, skipFacial), (colorA, noise1), (colorB, noise2), (amp, threshold, rim, cover).
// Modes: 1 grain tint, 2 mix, 3 contour. MmdSkin gives the channels no meaning; the presets are dirt, heat, soot, blood.
uniform int mmdCanvasLookCount;
uniform vec4 mmdCanvasLook[16];
// Decal style colours: style s colour k at (s - 1) * 3 + k.
uniform vec4 mmdDecalPalette[15];

// Relief of the decals at this fragment in rest units (raised positive), set by mmdDecals; see mmdDecalNormalOffset.
float mmdDecalRelief = 0.0;
float mmdGelCoverage = 0.0;
vec3 mmdGelTint = vec3(1.0);

float mmdCanvasLayer(int group, float side) {
    return (mmdSurfaceCanvasFlags & 16) != 0 ? float(group) : float(group * 2) + side;
}

float mmdDecalFbm(vec3 p) { return 0.65 * mmdSurfaceNoise(p) + 0.35 * mmdSurfaceNoise(p * 2.07 + 13.1); }
float mmdDecalRoundedBox(vec2 p, vec2 halfSize, float radius) {
    vec2 q = abs(p) - halfSize + radius;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
}

// Offset from a decal centre in its surface frame: x along the horizontal tangent, y along the surface towards
// up, z along the normal. Without a normal (|n| < 0.5) the rest axes, so such decals lie in the rest xy plane.
vec3 mmdDecalLocal(vec3 rest, vec3 center, vec3 n) {
    vec3 d = rest - center;
    if (dot(n, n) < 0.25) return d;
    vec3 t = cross(vec3(0.0, 1.0, 0.0), n);
    if (dot(t, t) < 0.09) t = vec3(1.0, 0.0, 0.0) - n * n.x;
    t = normalize(t);
    vec3 b = cross(n, t);
    return vec3(dot(d, t), dot(d, b), dot(d, n));
}

// One preset decal, as the canvas stamper used to bake it (surface_canvas_stamp.frag.glsl, operation 2):
// premultiplied. delta is the scaled local offset; relief sets height (pads raise, the other styles sink).
vec4 mmdDecalPreset(vec3 delta, float packedStyle, vec4 tint, float jaggedness, float relief, out float height) {
    height = 0.0;
    // Every style fades out before |delta| = 1.15 plus the jagged noise (at most half the jaggedness).
    float reach = 1.15 + 0.5 * jaggedness;
    if (dot(delta, delta) >= reach * reach) return vec4(0.0);
    float seed = floor(packedStyle / 16.0);
    int style = int(packedStyle - seed * 16.0 + 0.5);
    float depthFade = 1.0 - smoothstep(0.55, 1.0, delta.z * delta.z);
    float jag = (mmdDecalFbm(delta * 7.0 + seed) - 0.5) * max(jaggedness, 0.0);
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
        color = mix(mmdDecalPalette[0].rgb, mmdDecalPalette[1].rgb, core);
        coverage = max(core, rim * 0.35);
    } else if (style == 2) {
        float shape = radial + jag;
        core = 1.0 - smoothstep(0.45, 1.0, shape);
        vec3 mottle = mmdDecalPalette[3].xyz;
        color *= mix(mottle.x, mottle.y, mmdDecalFbm(delta * 5.0 + seed));
        coverage = core * mottle.z;
    } else if (style == 3) {
        float shape = radial + jag;
        core = 1.0 - smoothstep(0.45, 0.90, shape);
        rim = smoothstep(0.70, 0.90, shape) * (1.0 - smoothstep(0.90, 1.15, shape));
        color = mix(mmdDecalPalette[6].rgb, mmdDecalPalette[7].rgb, mmdDecalFbm(delta * 9.0));
        color = mix(color, mmdDecalPalette[8].rgb, rim);
        coverage = max(core, rim * 0.72);
    } else if (style == 4) {
        float shape = radial + jag;
        core = 1.0 - smoothstep(0.24, 0.55, shape);
        rim = smoothstep(0.40, 0.62, shape) * (1.0 - smoothstep(0.62, 0.92, shape));
        color = mix(mmdDecalPalette[9].rgb, mmdDecalPalette[10].rgb, core);
        coverage = max(core, rim * 0.65);
    } else if (style == 5) {
        float ang = (fract(seed * 0.213) - 0.5) * 0.55;
        float cs = cos(ang), sn = sin(ang);
        vec2 p = mat2(cs, -sn, sn, cs) * delta.xy;
        float sdf = mmdDecalRoundedBox(p, vec2(0.82, 0.30), 0.14);
        float pad = mmdDecalRoundedBox(p, vec2(0.38, 0.18), 0.08);
        float weave = 0.97 + 0.03 * sin(p.x * 42.0 + seed) * sin(p.y * 36.0);
        core = (1.0 - smoothstep(-0.02, 0.025, sdf)) * depthFade;
        color = mix(mmdDecalPalette[12].rgb, mmdDecalPalette[13].rgb, 1.0 - smoothstep(-0.02, 0.02, pad)) * weave;
        coverage = core;
    } else if (style == 7) {
        // Noise-free physiological skin pinch/twist blush:
        // jaggedness carries blanching [0..1]: 1 while held (pale inner press + soft pink outer halo),
        // 0 upon release (smooth centre-richest Gaussian hyperemia blush).
        float blanch = clamp(jaggedness, 0.0, 1.0);
        float r2 = radial * radial;
        float outerEdge = (1.0 - smoothstep(0.72, 1.08, radial)) * depthFade;
        float coreRed = exp(-r2 * 2.8) * outerEdge;
        float paleCenter = exp(-r2 * 6.0) * (1.0 - smoothstep(0.45, 0.78, radial)) * depthFade;
        // Zero at centre, peaks smoothly around r ~= 0.58 for seamless white-to-pink transition.
        float haloRed = clamp(r2 * 4.5, 0.0, 1.15) * exp(-r2 * 2.5) * outerEdge;
        float wPale = paleCenter * blanch * 0.62;
        float wRed = mix(coreRed, haloRed * 0.72, blanch);
        float sumW = wPale + wRed;
        vec3 paleCol = vec3(1.0, 0.98, 0.96);
        color = sumW > 1e-4 ? (paleCol * wPale + tint.rgb * wRed) / sumW : tint.rgb;
        coverage = clamp(sumW, 0.0, 1.0);
    }
    float amount = clamp(coverage * clamp(tint.a, 0.0, 1.0), 0.0, 1.0);
    height = relief * 0.03 * coverage * (style == 5 ? 1.0 : -1.0);
    return amount <= 0.001 ? vec4(0.0) : vec4(color * amount, amount);
}

// Uniform path: preset decal i, without a surface frame.
vec4 mmdDecal(vec3 rest, int i) {
    vec4 c = mmdDecalCenter[i], s = mmdDecalShape[i];
    float height;
    return mmdDecalPreset((rest - c.xyz) * s.xyz, c.w, mmdDecalColor[i], s.w, 0.0, height);
}

vec4 mmdDecalTexel(int index) {
    int width = max(mmdDecalDataWidth, 1);
    return texelFetch(mmdDecalData, ivec2(index - (index / width) * width, index / width), 0);
}

// A band along a polyline. Row: (first point, style + 16 seed), (half width, points, relief, textured),
// (tint, opacity), (uv rect), (tile length, length), then per point (xyz, arc length) and (normal).
// The nearest segment whose cloth slab holds the fragment gives (u along the band, v across it in -1..1).
vec4 mmdDecalStrip(vec3 rest, int base, float restPerPixel, out float height) {
    height = 0.0;
    vec4 head = mmdDecalTexel(base + 1), tint = mmdDecalTexel(base + 2);
    float halfWidth = head.x, relief = head.z;
    int count = int(head.y + 0.5);
    float best = 1e9, bestU = 0.0, bestV = 0.0;
    for (int i = 0; i + 1 < count && i < 31; i++) {
        vec4 a = mmdDecalTexel(base + 5 + 2 * i), b = mmdDecalTexel(base + 7 + 2 * i);
        vec3 ab = b.xyz - a.xyz;
        float length2 = dot(ab, ab);
        if (length2 < 1e-10) continue;
        float t = clamp(dot(rest - a.xyz, ab) / length2, 0.0, 1.0);
        vec3 n = mmdDecalTexel(base + 6 + 2 * i).xyz * (1.0 - t) + mmdDecalTexel(base + 8 + 2 * i).xyz * t;
        float nl = dot(n, n);
        if (nl < 1e-6) continue;
        n *= inversesqrt(nl);
        vec3 d = rest - (a.xyz + ab * t);
        float depth = dot(d, n);
        // The band lies on this layer of skin or cloth only, not on the far side of a limb.
        if (abs(depth) > max(halfWidth, 0.12)) continue;
        vec3 planar = d - n * depth;
        float distance = length(planar);
        if (distance >= best) continue;
        vec3 side = cross(n, ab);
        float sideLength = length(side);
        best = distance;
        bestU = a.w + t * sqrt(length2);
        // Across the band by the coverage distance itself, signed by the side: beside a bend's joint (t clamped)
        // the side projection alone would put the band's middle at its rim and run the middle on past the joint.
        bestV = sideLength > 1e-6 ? (dot(planar, side) < 0.0 ? -distance : distance) / halfWidth : 0.0;
    }
    float across = best / max(halfWidth, 1e-4);
    if (across >= 1.0) return vec4(0.0);
    float soft = max(restPerPixel / max(halfWidth, 1e-4), 0.04);
    float coverage = 1.0 - smoothstep(1.0 - soft, 1.0, across);
    float profile = sqrt(max(0.0, 1.0 - bestV * bestV));
    vec3 color = tint.rgb * (0.92 + 0.08 * profile);
    float alpha = coverage * clamp(tint.a, 0.0, 1.0);
    float lift = 0.6 * profile;
    if (head.w > 0.5 && mmdDecalStripTextured != 0) {
        vec4 rect = mmdDecalTexel(base + 3), tile = mmdDecalTexel(base + 4);
        vec2 size = vec2(textureSize(mmdDecalStripTexture, 0));
        float u = rect.x + fract(bestU / max(tile.x, 1e-4)) * (rect.z - rect.x);
        float v = mix(rect.y, rect.w, clamp(bestV * 0.5 + 0.5, 0.0, 1.0));
        // Mip level from the screen footprint in rest units: no derivatives inside this loop-selected branch.
        float texelsPerRest = (rect.w - rect.y) * size.y / (2.0 * max(halfWidth, 1e-4));
        float lod = log2(max(restPerPixel * texelsPerRest, 1e-6));
        vec4 sampled = textureLod(mmdDecalStripTexture, vec2(u, v), max(lod, 0.0));
        color = sampled.rgb * tint.rgb;
        alpha *= sampled.a;
        lift += 0.8 * (dot(sampled.rgb, vec3(0.299, 0.587, 0.114)) - 0.85);
    }
    height = relief * 0.03 * lift;
    alpha = clamp(alpha, 0.0, 1.0);
    return alpha <= 0.001 ? vec4(0.0) : vec4(color * alpha, alpha);
}

// Grid row at base: a preset decal (four texels) or a strip.
vec4 mmdDecalRow(vec3 rest, int base, float restPerPixel, out float height) {
    vec4 c = mmdDecalTexel(base);
    float seed = floor(c.w / 16.0);
    int style = int(c.w - seed * 16.0 + 0.5);
    if (style == 6) return mmdDecalStrip(rest, base, restPerPixel, height);
    vec4 s = mmdDecalTexel(base + 1), tint = mmdDecalTexel(base + 2), frame = mmdDecalTexel(base + 3);
    return mmdDecalPreset(mmdDecalLocal(rest, c.xyz, frame.xyz) * s.xyz, c.w, tint, s.w, frame.w, height);
}

// All decals composited in order (src over, premultiplied), as the stamper blended them into the decal layer.
// restPerPixel is the screen footprint in rest units (length(fwidth(rest))) for soft strip edges and mip levels.
vec4 mmdDecals(vec3 rest, float restPerPixel) {
    vec4 sum = vec4(0.0);
    mmdDecalRelief = 0.0;
    if (mmdDecalGridOn != 0) {
        ivec3 cell = ivec3(floor((rest - mmdDecalGridOrigin) * mmdDecalGridInvCell));
        if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, mmdDecalGridSize))) return sum;
        int index = (cell.z * mmdDecalGridSize.y + cell.y) * mmdDecalGridSize.x + cell.x;
        vec4 first = mmdDecalTexel(index * 2), second = mmdDecalTexel(index * 2 + 1);
        for (int k = 0; k < 8; k++) {
            float slot = k < 4 ? first[k] : second[k - 4];
            if (slot < 0.5) break;
            float height;
            vec4 d = mmdDecalRow(rest, int(slot + 0.5) - 1, restPerPixel, height);
            sum = d + sum * (1.0 - d.a);
            mmdDecalRelief = mix(mmdDecalRelief, height, d.a);
        }
        return sum;
    }
    int n = min(mmdDecalCount, 24);
    for (int i = 0; i < n; i++) {
        vec4 d = mmdDecal(rest, i);
        sum = d + sum * (1.0 - d.a);
    }
    return sum;
}

// Shading-normal offset (add, then normalize) from the decal relief at this fragment, by screen-space derivatives
// (bump mapping without tangents). viewNormal and viewPos are in the same space; rest is the rest position.
// Call in uniform control flow after mmdSurfaceCanvasColor; zero where no decal has relief.
vec3 mmdDecalNormalOffset(vec3 viewNormal, vec3 viewPos, vec3 rest) {
    vec3 dpx = dFdx(viewPos), dpy = dFdy(viewPos);
    float scale = length(dpx) / max(length(dFdx(rest)), 1e-6);
    // A thin, rounded film. Keep the original slope outside the stroke, even across a fragment quad.
    float h = mmdDecalRelief * scale;
    float hx = dFdx(h), hy = dFdy(h);
    if ((mmdSurfaceCanvasFlags & 32) != 0) {
        float height = 0.014 * mmdGelCoverage * scale;
        float edge = smoothstep(0.0, 0.12, mmdGelCoverage);
        hx += dFdx(height) * edge;
        hy += dFdy(height) * edge;
    }
    vec3 r1 = cross(dpy, viewNormal), r2 = cross(viewNormal, dpx);
    float det = dot(dpx, r1);
    if (abs(det) < 1e-12 || (hx == 0.0 && hy == 0.0)) return vec3(0.0);
    vec3 offset = -sign(det) * (hx * r1 + hy * r2) / abs(det);
    // A steep step at a band edge would flip the normal: limit the tilt.
    float tilt = length(offset);
    return tilt > 0.8 ? offset * (0.8 / tilt) : offset;
}

vec2 mmdSmoothCanvasUv(vec2 uv) {
    vec2 texSize = vec2(textureSize(mmdSurfaceCanvas, 0).xy);
    if (texSize.x <= 1.5 || texSize.y <= 1.5) return uv;
    vec2 t = uv * texSize + 0.5;
    vec2 f = fract(t);
    return (floor(t) + f * f * (3.0 - 2.0 * f) - 0.5) / texSize;
}

// Read before the pack asks for smoothness, even if its diffuse lookup happens later.
void mmdSampleGel(vec2 uv, vec3 rest) {
    if ((mmdSurfaceCanvasFlags & 32) == 0) return;
    float side = rest.x >= 0.0 ? 1.0 : 0.0;
    vec4 gel = texture(mmdSurfaceCanvas, vec3(uv, mmdCanvasLayer(3, side)));
    // Repeated decay on an RGBA8 canvas can round very small values back to themselves.
    mmdGelCoverage = gel.a * smoothstep(0.035, 0.12, gel.a);
    mmdGelTint = clamp(gel.rgb / max(gel.a, 0.035), 0.0, 1.0);
}

// A broad, soft reflection and a smaller cel highlight slide across the raised film with the view.
vec3 mmdGelClearcoat(vec3 normal, vec3 viewDir, vec3 lightDir) {
    if (mmdGelCoverage <= 0.0) return vec3(0.0);
    vec3 reflection = reflect(-viewDir, normal);
    float facing = clamp(dot(normal, viewDir), 0.0, 1.0);
    float rim = pow(1.0 - facing, 2.5);
    float light = smoothstep(-0.38, 0.48, dot(normal, lightDir));
    float broad = smoothstep(0.25, 0.98, dot(reflection, lightDir));
    vec3 panel = reflection - vec3(-0.32, 0.43, 0.84);
    float spot = 1.0 - smoothstep(0.10, 0.24, dot(panel * vec3(1.0, 3.5, 1.0), panel));
    float shine = 0.055 + 0.17 * rim + 0.23 * broad * light + 0.50 * spot * (0.55 + 0.45 * light);
    return mix(vec3(1.0), mmdGelTint, 0.18) * (shine * mmdGelCoverage);
}

vec3 mmdSurfaceCanvasColor(vec3 albedo, vec2 uv, vec3 rest, int faceShading) {
    if (mmdSurfaceCanvasFlags == 0) return albedo;
    float side = rest.x >= 0.0 ? 1.0 : 0.0;
    vec2 sampleUv = mmdSmoothCanvasUv(uv);
    if ((mmdSurfaceCanvasFlags & 1) != 0) {
        vec4 mask = texture(mmdSurfaceCanvas, vec3(sampleUv, mmdCanvasLayer(0, side)));
        int looks = min(mmdCanvasLookCount, 4);
        for (int i = 0; i < looks; i++) {
            vec4 head = mmdCanvasLook[i * 4], a = mmdCanvasLook[i * 4 + 1], b = mmdCanvasLook[i * 4 + 2], p = mmdCanvasLook[i * 4 + 3];
            int mode = int(head.x + 0.5);
            float value = clamp(mask[clamp(int(head.y + 0.5), 0, 3)], 0.0, 1.0);
            if (mode == 1) {
                if (head.w > 0.5 && faceShading == 2) continue;
                if (value > p.y) {
                    float grain = 0.65 * mmdSurfaceNoise(rest * a.w) + 0.35 * mmdSurfaceNoise(rest * b.w + 7.3);
                    float edge = clamp(value + (grain - 0.5) * p.x * smoothstep(0.02, 0.25, value), 0.0, 1.0);
                    albedo *= mix(vec3(1.0), a.rgb * mix(b.x, b.y, grain), edge * head.z);
                }
            } else if (mode == 2) {
                if (head.w > 0.5 && faceShading == 2) continue;
                albedo = mix(albedo, a.rgb, value * head.z);
            } else if (mode == 3) {
                float aa = max(fwidth(value) * 1.25, 0.02);
                if (head.w > 0.5 && faceShading == 2) continue;
                if (value > 0.015) {
                    float micro = (0.7 * mmdSurfaceNoise(rest * a.w) + 0.3 * mmdSurfaceNoise(rest * b.w + 11.7) - 0.5) * p.x;
                    float edgeBand = smoothstep(0.03, 0.22, value) * (1.0 - smoothstep(0.72, 0.96, value));
                    float contour = value + micro * edgeBand;
                    float cover = smoothstep(p.y - aa, p.y + aa, contour) * smoothstep(0.02, 0.18, value);
                    float rim = smoothstep(0.20, 0.34, contour) * (1.0 - smoothstep(0.36, 0.58, contour));
                    vec3 tone = mix(a.rgb, b.rgb, smoothstep(0.45, 0.95, contour));
                    tone *= 1.0 - p.z * rim;
                    albedo = mix(albedo, mix(albedo * tone, tone, p.w), cover);
                }
            }
        }
    }
    if ((mmdSurfaceCanvasFlags & 4) != 0) {
        vec4 decal = mmdDecals(rest, length(fwidth(rest)));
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
    if (mmdGelCoverage > 0.0) {
        // Retain the colour and detail under the clear coat, including any wound decal.
        albedo = mix(albedo, albedo * 0.84 + mmdGelTint * 0.10, mmdGelCoverage);
    }
    return albedo;
}
