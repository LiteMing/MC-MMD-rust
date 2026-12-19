uniform int mmdCutoutCount;
uniform vec4 mmdCutoutCenter[24]; // rest center and strength
uniform vec4 mmdCutoutShape[24];  // inverse radii and packed seed/jaggedness
uniform vec2 mmdCutoutEdge[24];   // packed RGB24 and edge width
uniform vec4 mmdCutoutPlane[24];  // surface normal and inverse half-thickness; w = 0 cuts the whole ellipsoid

// A continuous arrival field, shared by the color, outline and shadow passes.
uniform int mmdErosionEnabled;
uniform sampler2D mmdErosionField;
uniform vec4 mmdErosionGrid; // minimum rest position, inverse cell size
uniform ivec3 mmdErosionSize;
uniform vec4 mmdErosionProgress;
uniform int mmdErosionActive;
uniform float mmdErosionPhase;
uniform vec4 mmdErosionEdge; // dark fringe width, luminous width, flow speed and emission
uniform vec3 mmdErosionDark;
uniform vec3 mmdErosionLow;
uniform vec3 mmdErosionHigh;
vec3 mmdErosionEmission = vec3(0.0);

bool mmdApplyErosion(vec3 rest, inout vec3 albedo) {
    if (mmdErosionEnabled == 0) return false;
    vec3 p = (rest - mmdErosionGrid.xyz) * mmdErosionGrid.w;
    if (any(lessThan(p, vec3(0.0))) || any(greaterThan(p, vec3(mmdErosionSize - 1)))) return false;
    const float maxArrival = 0.9;
    vec2 scale = vec2(mmdErosionSize.x, mmdErosionSize.y * mmdErosionSize.z);
    vec2 uv = (p.xy + 0.5) / scale;
    float z = floor(p.z);
    float slice = float(mmdErosionSize.y) / scale.y;
    vec4 first = texture(mmdErosionField, uv + vec2(0.0, z * slice));
    vec4 second = texture(mmdErosionField, uv + vec2(0.0, min(z + 1.0, float(mmdErosionSize.z - 1)) * slice));
    vec4 distance = mix(first, second, fract(p.z)) - (mmdErosionProgress * maxArrival - 0.035);
    float rim = distance.x;
    int channel = 0;
    for (int i = 1; i < 4; i++) {
        if (distance[i] < rim) { rim = distance[i]; channel = i; }
    }
    if (rim > mmdErosionEdge.x + 0.032) return false;
    // This perturbation stays on the garment. Only the luminous part moves.
    rim += 0.031 * (mmdSurfaceNoise(rest * 8.0) + 0.55 * mmdSurfaceNoise(rest * 19.0) - 0.775);
    if (rim < 0.0) return true;
    float charred = 1.0 - smoothstep(0.002, mmdErosionEdge.x, rim);
    albedo = mix(albedo, mmdErosionDark, charred * 0.93);
    if ((mmdErosionActive & (1 << channel)) != 0 && rim < mmdErosionEdge.y) {
        float phase = mmdErosionPhase * mmdErosionEdge.z;
        float flow = 0.7 * mmdSurfaceNoise(rest * vec3(11.0, 5.5, 11.0) - vec3(phase * 0.46, phase, 0.0))
                + 0.3 * mmdSurfaceNoise(rest * 24.0 + vec3(0.0, -phase * 1.75, phase));
        float band = (1.0 - smoothstep(0.0, mmdErosionEdge.y, rim)) * smoothstep(0.24, 0.78, flow);
        vec3 color = mix(mmdErosionLow, mmdErosionHigh, smoothstep(0.38, 0.8, flow));
        albedo = mix(albedo, color, band);
        mmdErosionEmission = color * band * mmdErosionEdge.w;
    }
    return false;
}

// scale < 1 shrinks the hole about its center (animated growth). The edge noise stays fixed on the cloth, so a
// growing hole advances through the same ragged contour instead of stretching it.
float mmdCutoutEffectiveScaled(vec3 rest, vec4 center, vec4 shape, vec2 edge, vec4 plane, float scale, float band) {
    // A hole cuts only the cloth layer it was made in: the slab of its half-thickness around the hit surface.
    // The opposite wall of a sleeve or skirt lies beyond it, so the hole never shows through the far side.
    if (plane.w > 0.0 && abs(dot(rest - center.xyz, plane.xyz)) * plane.w >= 1.0) return 1e9;
    vec3 full = (rest - center.xyz) * shape.xyz;
    vec3 delta = full / max(scale, 0.02);
    float effectiveD = dot(delta, delta);
    // The noise offset can reduce distance by at most 0.475.
    if (effectiveD >= center.w + band + 0.475) return effectiveD;
    float packedShape = shape.w;
    float seed = floor(packedShape / 4096.0);
    float jagged = (packedShape - seed * 4096.0) / 4095.0;
    if (jagged > 0.0) {
        float n = 0.65 * mmdSurfaceNoise(full * 3.2 + seed)
                + 0.35 * mmdSurfaceNoise(full * 7.1 + seed * 1.37);
        effectiveD += (n - 0.5) * jagged * 0.95;
    }
    return effectiveD;
}

float mmdCutoutEffective(vec3 rest, vec4 center, vec4 shape, vec2 edge, vec4 plane) {
    return mmdCutoutEffectiveScaled(rest, center, shape, edge, plane, 1.0, edge.y);
}

float mmdCutoutPathDistance(vec3 rest, vec4 start, vec4 end, vec4 plane);

float mmdCutoutDistance(vec3 rest, int i) {
    if (mmdCutoutCenter[i].w < 0.0)
        return mmdCutoutPathDistance(rest, mmdCutoutCenter[i], mmdCutoutShape[i], mmdCutoutPlane[i]);
    return mmdCutoutEffective(rest, mmdCutoutCenter[i], mmdCutoutShape[i], mmdCutoutEdge[i], mmdCutoutPlane[i]);
}

// A segment row stores the centerline endpoints, half-width and a local normal slab. Segments are indexed separately
// in the same rest-space grid as ellipsoids, so a fragment checks only the nearby pieces of a long path.
float mmdCutoutPathDistance(vec3 rest, vec4 start, vec4 end, vec4 plane) {
    vec3 normal = normalize(plane.xyz);
    vec3 line = end.xyz - start.xyz;
    vec3 offset = rest - start.xyz;
    float rise = dot(line, normal);
    float depth = dot(offset, normal);
    line -= normal * rise;
    offset -= normal * depth;
    float lineLength2 = dot(line, line);
    float t = lineLength2 > 1e-12 ? clamp(dot(offset, line) / lineLength2, 0.0, 1.0) : 0.0;
    if (plane.w > 0.0 && abs(depth - t * rise) * plane.w >= 1.0) return 1e9;
    return length(offset - line * t);
}

// True inside the hole; tints the edge band.
bool mmdCutoutApply(vec3 rest, vec4 center, vec4 shape, vec2 edge, vec4 plane, inout vec3 albedo) {
    if (center.w < 0.0) {
        float distanceToPath = mmdCutoutPathDistance(rest, center, shape, plane);
        float width = shape.w;
        if (distanceToPath < width) return true;
        if (edge.y > 0.0 && distanceToPath < width + edge.y) {
            uint rgb = uint(edge.x);
            vec3 tint = vec3((rgb >> 16u) & 255u, (rgb >> 8u) & 255u, rgb & 255u) / 255.0;
            albedo = mix(albedo, tint, 1.0 - smoothstep(width, width + edge.y, distanceToPath));
        }
        return false;
    }
    float cut = center.w;
    if (cut <= 0.0) return false;
    float effectiveD = mmdCutoutEffective(rest, center, shape, edge, plane);
    float edgeWidth = edge.y;
    if (effectiveD < cut) return true;
    if (edgeWidth > 0.0 && effectiveD < cut + edgeWidth) {
        uint rgb = uint(edge.x);
        vec3 tint = vec3((rgb >> 16u) & 255u, (rgb >> 8u) & 255u, rgb & 255u) / 255.0;
        albedo = mix(albedo, tint, 1.0 - smoothstep(cut, cut + edgeWidth, effectiveD));
    }
    return false;
}

#ifdef MMD_CUTOUT_GRID
// Each cell holds a tail offset, count and two inline indices. See SurfaceCutoutGrid.Cells.
uniform int mmdCutoutGridOn;
uniform sampler2D mmdCutoutGrid;
uniform sampler2D mmdCutoutTable; // six texels per patch: center/strength, shape, edge, plane, animation, glow
// Ticks since SurfaceCutoutApi.timeBase(), including the partial tick.
uniform float mmdCutoutTime;

vec3 mmdCutoutRgb(float rgb24) {
    uint rgb = uint(rgb24);
    return vec3((rgb >> 16u) & 255u, (rgb >> 8u) & 255u, rgb & 255u) / 255.0;
}

// anim: start, grow ticks, start scale, cool ticks. Growth eases out; heat is 1 while growing, then fades.
float mmdCutoutGrowth(vec4 anim) {
    if (anim.y <= 0.0) return 1.0;
    float t = clamp((mmdCutoutTime - anim.x) / anim.y, 0.0, 1.0);
    return mix(anim.z, 1.0, 1.0 - (1.0 - t) * (1.0 - t));
}
float mmdCutoutHeat(vec4 anim) {
    if (anim.y <= 0.0 && anim.w <= 0.0) return 0.0;
    float age = mmdCutoutTime - anim.x;
    if (age < anim.y) return 1.0;
    return anim.w > 0.0 ? clamp(1.0 - (age - anim.y) / anim.w, 0.0, 1.0) : 0.0;
}

// An animated patch: grows, and while hot its widened edge band glows with flowing ember noise (glow: low and
// high packed RGB24, emission). The cooled band keeps the patch's own edge colour (char).
bool mmdCutoutApplyAnimated(vec3 rest, vec4 center, vec4 shape, vec2 edge, vec4 plane, vec4 anim, vec4 glow,
                            inout vec3 albedo) {
    float cut = center.w;
    if (cut <= 0.0) return false;
    float heat = glow.z > 0.0 ? mmdCutoutHeat(anim) : 0.0;
    float width = edge.y * (1.0 + 0.8 * heat);
    float d = mmdCutoutEffectiveScaled(rest, center, shape, edge, plane, mmdCutoutGrowth(anim), width);
    if (d < cut) return true;
    if (width <= 0.0 || d >= cut + width) return false;
    float band = 1.0 - smoothstep(cut, cut + width, d);
    albedo = mix(albedo, mmdCutoutRgb(edge.x), band);
    if (heat > 0.0) {
        float phase = mmdCutoutTime * 0.19;
        float flow = 0.7 * mmdSurfaceNoise(rest * vec3(11.0, 5.5, 11.0) - vec3(phase * 0.46, phase, 0.0))
                + 0.3 * mmdSurfaceNoise(rest * 24.0 + vec3(0.0, -phase * 1.75, phase));
        float rim = 1.0 - smoothstep(cut, cut + width * 0.75, d);
        float ember = rim * smoothstep(0.24, 0.78, flow) * heat;
        vec3 color = mix(mmdCutoutRgb(glow.x), mmdCutoutRgb(glow.y), smoothstep(0.38, 0.8, flow));
        albedo = mix(albedo, color, ember);
        mmdErosionEmission = max(mmdErosionEmission, color * ember * glow.z);
    }
    return false;
}
uniform vec3 mmdCutoutGridOrigin;
uniform float mmdCutoutGridInvCell;
uniform ivec3 mmdCutoutGridSize;

ivec2 mmdAtlasCoord(int index) {
    return ivec2(index % 1024, index / 1024);
}

ivec4 mmdCutoutGridCell(vec3 rest) {
    ivec3 cell = ivec3(floor((rest - mmdCutoutGridOrigin) * mmdCutoutGridInvCell));
    if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, mmdCutoutGridSize))) return ivec4(0);
    int index = (cell.z*mmdCutoutGridSize.y + cell.y)*mmdCutoutGridSize.x + cell.x;
    return ivec4(texelFetch(mmdCutoutGrid, mmdAtlasCoord(index), 0));
}

uint mmdCutoutGridSlot(ivec4 cell, int slot) {
    if (cell.x < 0) return uint(slot);
    if (slot < 2) return uint(cell[2+slot]);
    int index = cell.x + slot - 2;
    return uint(texelFetch(mmdCutoutGrid, mmdAtlasCoord(index/4), 0)[index%4]);
}

float mmdCutoutTableDistance(vec3 rest, uint id, out vec4 center) {
    int row = int(id);
    center = texelFetch(mmdCutoutTable, ivec2(0, row), 0);
    if (center.w < 0.0)
        return mmdCutoutPathDistance(rest, center, texelFetch(mmdCutoutTable, ivec2(1, row), 0),
                texelFetch(mmdCutoutTable, ivec2(3, row), 0));
    return mmdCutoutEffective(rest, center, texelFetch(mmdCutoutTable, ivec2(1, row), 0),
            texelFetch(mmdCutoutTable, ivec2(2, row), 0).xy, texelFetch(mmdCutoutTable, ivec2(3, row), 0));
}

bool mmdCutoutTableApply(vec3 rest, uint id, inout vec3 albedo) {
    int row = int(id);
    vec4 anim = texelFetch(mmdCutoutTable, ivec2(4, row), 0), glow = texelFetch(mmdCutoutTable, ivec2(5, row), 0);
    if (anim.y <= 0.0 && glow.z <= 0.0)
        return mmdCutoutApply(rest, texelFetch(mmdCutoutTable, ivec2(0, row), 0), texelFetch(mmdCutoutTable, ivec2(1, row), 0),
                texelFetch(mmdCutoutTable, ivec2(2, row), 0).xy, texelFetch(mmdCutoutTable, ivec2(3, row), 0), albedo);
    return mmdCutoutApplyAnimated(rest, texelFetch(mmdCutoutTable, ivec2(0, row), 0), texelFetch(mmdCutoutTable, ivec2(1, row), 0),
            texelFetch(mmdCutoutTable, ivec2(2, row), 0).xy, texelFetch(mmdCutoutTable, ivec2(3, row), 0), anim, glow, albedo);
}

bool mmdGridCutout(vec3 rest, inout vec3 albedo) {
    ivec4 cell = mmdCutoutGridCell(rest);
    for (int s = 0; s < cell.y; s++) {
        uint id = mmdCutoutGridSlot(cell, s);
        if (mmdCutoutTableApply(rest, id, albedo)) return true;
    }
    return false;
}
#endif

// Return true for a hole. Both the body and its outline evaluate the same rest anchor.
bool mmdSurfaceCutout(vec3 rest, inout vec3 albedo) {
    if (mmdApplyErosion(rest, albedo)) return true;
#ifdef MMD_CUTOUT_GRID
    if (mmdCutoutGridOn != 0) return mmdGridCutout(rest, albedo);
#endif
    for (int i = 0; i < mmdCutoutCount; i++) {
        if (mmdCutoutApply(rest, mmdCutoutCenter[i], mmdCutoutShape[i], mmdCutoutEdge[i], mmdCutoutPlane[i], albedo)) return true;
    }
    return false;
}
