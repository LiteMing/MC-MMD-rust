uniform int mmdCutoutCount;
uniform vec4 mmdCutoutCenter[24]; // rest center and strength
uniform vec4 mmdCutoutShape[24];  // inverse radii and packed seed/jaggedness
uniform vec2 mmdCutoutEdge[24];   // packed RGB24 and edge width

float mmdCutoutEffective(vec3 rest, vec4 center, vec4 shape, vec2 edge) {
    vec3 delta = (rest - center.xyz) * shape.xyz;
    float effectiveD = dot(delta, delta);
    // The noise offset can reduce distance by at most 0.475.
    if (effectiveD >= center.w + edge.y + 0.475) return effectiveD;
    float packedShape = shape.w;
    float seed = floor(packedShape / 4096.0);
    float jagged = (packedShape - seed * 4096.0) / 4095.0;
    if (jagged > 0.0) {
        float n = 0.65 * mmdSurfaceNoise(delta * 3.2 + seed)
                + 0.35 * mmdSurfaceNoise(delta * 7.1 + seed * 1.37);
        effectiveD += (n - 0.5) * jagged * 0.95;
    }
    return effectiveD;
}

float mmdCutoutDistance(vec3 rest, int i) {
    return mmdCutoutEffective(rest, mmdCutoutCenter[i], mmdCutoutShape[i], mmdCutoutEdge[i]);
}

// True inside the hole; tints the edge band.
bool mmdCutoutApply(vec3 rest, vec4 center, vec4 shape, vec2 edge, inout vec3 albedo) {
    float cut = center.w;
    if (cut <= 0.0) return false;
    float effectiveD = mmdCutoutEffective(rest, center, shape, edge);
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
// Rest-space index grid: each cell lists up to four patches whose edge band reaches it (255 = none).
uniform int mmdCutoutGridOn;
uniform usampler3D mmdCutoutGrid;
uniform sampler2D mmdCutoutTable; // three texels per patch: center/strength, shape, edge
uniform vec3 mmdCutoutGridOrigin;
uniform float mmdCutoutGridInvCell;
uniform ivec3 mmdCutoutGridSize;

bool mmdCutoutTableApply(vec3 rest, uint id, inout vec3 albedo) {
    int row = int(id);
    return mmdCutoutApply(rest, texelFetch(mmdCutoutTable, ivec2(0, row), 0), texelFetch(mmdCutoutTable, ivec2(1, row), 0),
            texelFetch(mmdCutoutTable, ivec2(2, row), 0).xy, albedo);
}

bool mmdGridCutout(vec3 rest, inout vec3 albedo) {
    ivec3 cell = ivec3(floor((rest - mmdCutoutGridOrigin) * mmdCutoutGridInvCell));
    if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, mmdCutoutGridSize))) return false;
    uvec4 ids = texelFetch(mmdCutoutGrid, cell, 0);
    if (ids.x == 255u) return false;
    if (mmdCutoutTableApply(rest, ids.x, albedo)) return true;
    if (ids.y == 255u) return false;
    if (mmdCutoutTableApply(rest, ids.y, albedo)) return true;
    if (ids.z == 255u) return false;
    if (mmdCutoutTableApply(rest, ids.z, albedo)) return true;
    if (ids.w == 255u) return false;
    return mmdCutoutTableApply(rest, ids.w, albedo);
}
#endif

// Return true for a hole. Both the body and its outline evaluate the same rest anchor.
bool mmdSurfaceCutout(vec3 rest, inout vec3 albedo) {
#ifdef MMD_CUTOUT_GRID
    if (mmdCutoutGridOn != 0) return mmdGridCutout(rest, albedo);
#endif
    for (int i = 0; i < mmdCutoutCount; i++) {
        if (mmdCutoutApply(rest, mmdCutoutCenter[i], mmdCutoutShape[i], mmdCutoutEdge[i], albedo)) return true;
    }
    return false;
}
