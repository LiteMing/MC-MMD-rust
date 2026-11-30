shared vec4 sBoxCenter[64];
shared vec4 sBoxHalf[64];
shared vec4 sBoxRotation[64];
shared vec3 sBoxExtent[64];

vec3 quatRotate(vec4 q, vec3 v) {
    vec3 t = 2.0 * cross(q.xyz, v);
    return v + q.w * t + cross(q.xyz, t);
}

vec3 boxLocalVector(int i, vec3 v) {
    vec4 q = sBoxRotation[i];
    return quatRotate(vec4(-q.xyz, q.w), v);
}

vec3 boxWorldVector(int i, vec3 v) {
    return quatRotate(sBoxRotation[i], v);
}

void loadTerrainBoxes() {
    uint i = gl_LocalInvocationIndex;
    if (i < uint(SdfBoxCount)) {
        sBoxCenter[i] = terrainSdfBoxes[i * 3u];
        sBoxHalf[i] = terrainSdfBoxes[i * 3u + 1u];
        sBoxRotation[i] = terrainSdfBoxes[i * 3u + 2u];
        vec3 halfSize = sBoxHalf[i].xyz;
        vec4 rotation = sBoxRotation[i];
        sBoxExtent[i] = halfSize;
        if (any(notEqual(rotation.xyz, vec3(0.0)))) {
            sBoxExtent[i] = abs(quatRotate(rotation, vec3(halfSize.x, 0.0, 0.0)))
                         + abs(quatRotate(rotation, vec3(0.0, halfSize.y, 0.0)))
                         + abs(quatRotate(rotation, vec3(0.0, 0.0, halfSize.z)));
        }
    }
    barrier();
}

bool overlapsBoxBounds(int i, vec3 lower, vec3 upper, float padding) {
    vec3 extent = sBoxExtent[i] + padding + 1e-5;
    vec3 center = sBoxCenter[i].xyz;
    return all(lessThanEqual(lower, center + extent)) && all(greaterThanEqual(upper, center - extent));
}

bool sampleExactTerrain(vec3 pModel, float reach, out float dMeters, out vec3 nModel, out float absNormalY) {
    vec3 uvw = (ModelToSdfUvw * vec4(pModel, 1.0)).xyz;
    if (any(lessThan(uvw, vec3(0.01))) || any(greaterThan(uvw, vec3(0.99)))) {
        dMeters = 4.0;
        nModel = vec3(0.0, 1.0, 0.0);
        absNormalY = 1.0;
        return false;
    }

    vec3 pGrid = uvw * 4.0;
    float bestD = 4.0;
    vec3 bestNWorld = vec3(0.0, 1.0, 0.0);
    int nearestBox = -1;
    int boxCount = min(SdfBoxCount, 64);
    // Keep the full one-voxel analytic preference for thin oriented boxes
    // when another proxy is represented only by the voxel volume.
    float searchReach = HasOverflowBoxes != 0 ? max(reach, 0.0625) : reach;

    for (int i = 0; i < boxCount; i++) {
        if (!overlapsBoxBounds(i, pGrid, pGrid, searchReach)) continue;
        vec3 rel = boxLocalVector(i, pGrid - sBoxCenter[i].xyz);
        vec3 q = abs(rel) - sBoxHalf[i].xyz;
        float outDist = length(max(q, vec3(0.0)));
        float inDist = min(max(q.x, max(q.y, q.z)), 0.0);
        float d = outDist + inDist;
        if (d < bestD) {
            bestD = d;
            nearestBox = i;
            if (outDist > 1e-5) {
                vec3 sgn = vec3(
                    rel.x >= 0.0 ? 1.0 : -1.0,
                    rel.y >= 0.0 ? 1.0 : -1.0,
                    rel.z >= 0.0 ? 1.0 : -1.0
                );
                bestNWorld = (sgn * max(q, vec3(0.0))) / outDist;
            } else if (q.y >= q.x && q.y >= q.z) {
                bestNWorld = vec3(0.0, rel.y >= 0.0 ? 1.0 : -1.0, 0.0);
            } else if (q.x >= q.z) {
                bestNWorld = vec3(rel.x >= 0.0 ? 1.0 : -1.0, 0.0, 0.0);
            } else {
                bestNWorld = vec3(0.0, 0.0, rel.z >= 0.0 ? 1.0 : -1.0);
            }
        }
    }

    if (nearestBox >= 0) bestNWorld = boxWorldVector(nearestBox, bestNWorld);
    // At buried AABB seams use the volume normal of the union. A thin oriented
    // face has an analytic normal on both sides even below the voxel resolution.
    bool oriented = false;
    if (nearestBox >= 0)
        oriented = dot(sBoxRotation[nearestBox].xyz, sBoxRotation[nearestBox].xyz) > 1e-8;
    bool buriedSeam = nearestBox >= 0 && !oriented && bestD < -0.008;
    if (HasSdf != 0 && (HasOverflowBoxes != 0 || buriedSeam || boxCount == 0)) {
        float dTex = texture(uTerrainSdf, uvw).r;
        const float eps = 1.0 / 64.0;
        vec3 gTex = vec3(
            texture(uTerrainSdf, uvw + vec3(eps, 0.0, 0.0)).r - texture(uTerrainSdf, uvw - vec3(eps, 0.0, 0.0)).r,
            texture(uTerrainSdf, uvw + vec3(0.0, eps, 0.0)).r - texture(uTerrainSdf, uvw - vec3(0.0, eps, 0.0)).r,
            texture(uTerrainSdf, uvw + vec3(0.0, 0.0, eps)).r - texture(uTerrainSdf, uvw - vec3(0.0, 0.0, eps)).r
        );
        float gLen = length(gTex);
        vec3 nTex = gLen > 1e-6 ? (gTex / gLen) : vec3(0.0, 1.0, 0.0);
        // The volume includes retained boards as well as omitted proxies. At a
        // retained board prefer its exact face within the volume's resolution.
        float uncertainty = oriented && bestD < 0.0625 ? 0.0625 : 0.0;
        if (boxCount == 0 || (HasOverflowBoxes != 0 && dTex < bestD - uncertainty)) {
            bestD = dTex;
            bestNWorld = nTex;
        } else if (buriedSeam && gLen > 1e-5) {
            bestNWorld = nTex;
            bestD = min(bestD, dTex);
        }
    }

    dMeters = bestD;
    absNormalY = abs(bestNWorld.y);
    nModel = normalize(quatRotate(WorldToModelQuat, bestNWorld));
    return true;
}
