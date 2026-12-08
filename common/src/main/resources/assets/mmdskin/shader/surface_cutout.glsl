uniform int mmdCutoutCount;
uniform vec4 mmdCutoutCenter[24]; // rest center and strength
uniform vec4 mmdCutoutShape[24];  // inverse radii and packed seed/jaggedness
uniform vec2 mmdCutoutEdge[24];   // packed RGB24 and edge width

float mmdCutoutDistance(vec3 rest, int i) {
    vec3 delta = (rest - mmdCutoutCenter[i].xyz) * mmdCutoutShape[i].xyz;
    float effectiveD = dot(delta, delta);
    // The noise offset can reduce distance by at most 0.475.
    if (effectiveD >= mmdCutoutCenter[i].w + mmdCutoutEdge[i].y + 0.475) return effectiveD;
    float packedShape = mmdCutoutShape[i].w;
    float seed = floor(packedShape / 4096.0);
    float jagged = (packedShape - seed * 4096.0) / 4095.0;
    if (jagged > 0.0) {
        float n = 0.65 * mmdSurfaceNoise(delta * 3.2 + seed)
                + 0.35 * mmdSurfaceNoise(delta * 7.1 + seed * 1.37);
        effectiveD += (n - 0.5) * jagged * 0.95;
    }
    return effectiveD;
}

// Return true for a hole. Both the body and its outline evaluate the same rest anchor.
bool mmdSurfaceCutout(vec3 rest, inout vec3 albedo) {
    for (int i = 0; i < mmdCutoutCount; i++) {
        float cut = mmdCutoutCenter[i].w;
        if (cut <= 0.0) continue;
        float effectiveD = mmdCutoutDistance(rest, i);
        float edgeWidth = mmdCutoutEdge[i].y;
        if (effectiveD < cut) return true;
        if (edgeWidth > 0.0 && effectiveD < cut + edgeWidth) {
            uint rgb = uint(mmdCutoutEdge[i].x);
            vec3 tint = vec3((rgb >> 16u) & 255u, (rgb >> 8u) & 255u, rgb & 255u) / 255.0;
            albedo = mix(albedo, tint, 1.0 - smoothstep(cut, cut + edgeWidth, effectiveD));
        }
    }
    return false;
}
