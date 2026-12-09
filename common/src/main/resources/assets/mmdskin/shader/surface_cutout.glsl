uniform int mmdCutoutCount;
uniform vec4 mmdCutoutCenter[24]; // rest center and strength
uniform vec4 mmdCutoutShape[24];  // inverse radii and packed seed/jaggedness
uniform vec2 mmdCutoutEdge[24];   // packed RGB24 and edge width
uniform vec4 mmdCutoutPlane[24];  // surface normal and inverse half-thickness; w = 0 cuts the whole ellipsoid

float mmdCutoutEffective(vec3 rest, vec4 center, vec4 shape, vec2 edge, vec4 plane) {
    // A hole cuts only the cloth layer it was made in: the slab of its half-thickness around the hit surface.
    // The opposite wall of a sleeve or skirt lies beyond it, so the hole never shows through the far side.
    if (plane.w > 0.0 && abs(dot(rest - center.xyz, plane.xyz)) * plane.w >= 1.0) return 1e9;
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
    return mmdCutoutEffective(rest, mmdCutoutCenter[i], mmdCutoutShape[i], mmdCutoutEdge[i], mmdCutoutPlane[i]);
}

// True inside the hole; tints the edge band.
bool mmdCutoutApply(vec3 rest, vec4 center, vec4 shape, vec2 edge, vec4 plane, inout vec3 albedo) {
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
// Rest-space index grid: each cell lists up to four patch rows whose edge band reaches it (65535 = none).
// The grid is a 2D RGBA16 normalized texture laid out x + y * nx by z, read through a plain sampler2D.
uniform int mmdCutoutGridOn;
uniform sampler2D mmdCutoutGrid;
uniform sampler2D mmdCutoutTable; // four texels per patch: center/strength, shape, edge, plane
uniform vec3 mmdCutoutGridOrigin;
uniform float mmdCutoutGridInvCell;
uniform ivec3 mmdCutoutGridSize;

bool mmdCutoutGridCell(vec3 rest, out uvec4 ids) {
    ivec3 cell = ivec3(floor((rest - mmdCutoutGridOrigin) * mmdCutoutGridInvCell));
    ids = uvec4(65535u);
    if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, mmdCutoutGridSize))) return false;
    ids = uvec4(texelFetch(mmdCutoutGrid, ivec2(cell.x + cell.y * mmdCutoutGridSize.x, cell.z), 0) * 65535.0 + 0.5);
    return ids.x != 65535u;
}

float mmdCutoutTableDistance(vec3 rest, uint id, out vec4 center) {
    int row = int(id);
    center = texelFetch(mmdCutoutTable, ivec2(0, row), 0);
    return mmdCutoutEffective(rest, center, texelFetch(mmdCutoutTable, ivec2(1, row), 0),
            texelFetch(mmdCutoutTable, ivec2(2, row), 0).xy, texelFetch(mmdCutoutTable, ivec2(3, row), 0));
}

bool mmdCutoutTableApply(vec3 rest, uint id, inout vec3 albedo) {
    int row = int(id);
    return mmdCutoutApply(rest, texelFetch(mmdCutoutTable, ivec2(0, row), 0), texelFetch(mmdCutoutTable, ivec2(1, row), 0),
            texelFetch(mmdCutoutTable, ivec2(2, row), 0).xy, texelFetch(mmdCutoutTable, ivec2(3, row), 0), albedo);
}

bool mmdGridCutout(vec3 rest, inout vec3 albedo) {
    uvec4 ids;
    if (!mmdCutoutGridCell(rest, ids)) return false;
    if (mmdCutoutTableApply(rest, ids.x, albedo)) return true;
    if (ids.y == 65535u) return false;
    if (mmdCutoutTableApply(rest, ids.y, albedo)) return true;
    if (ids.z == 65535u) return false;
    if (mmdCutoutTableApply(rest, ids.z, albedo)) return true;
    if (ids.w == 65535u) return false;
    return mmdCutoutTableApply(rest, ids.w, albedo);
}
#endif

// Return true for a hole. Both the body and its outline evaluate the same rest anchor.
bool mmdSurfaceCutout(vec3 rest, inout vec3 albedo) {
#ifdef MMD_CUTOUT_GRID
    if (mmdCutoutGridOn != 0) return mmdGridCutout(rest, albedo);
#endif
    for (int i = 0; i < mmdCutoutCount; i++) {
        if (mmdCutoutApply(rest, mmdCutoutCenter[i], mmdCutoutShape[i], mmdCutoutEdge[i], mmdCutoutPlane[i], albedo)) return true;
    }
    return false;
}
