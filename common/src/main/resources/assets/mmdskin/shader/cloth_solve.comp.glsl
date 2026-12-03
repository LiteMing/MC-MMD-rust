#version 430 core
layout(local_size_x = 128) in;

layout(std430, binding = 0) readonly buffer PosIn { vec4 posIn[]; };
layout(std430, binding = 1) writeonly buffer PosOut { vec4 posOut[]; };
layout(std430, binding = 2) readonly buffer ParticleParams { vec4 particleParams[]; };
layout(std430, binding = 3) readonly buffer ConstraintOffsets { uint constraintOffsets[]; };
layout(std430, binding = 4) readonly buffer ConstraintEntries { uvec4 constraintEntries[]; };
layout(std430, binding = 5) readonly buffer ParentLinks { uvec2 parentLinks[]; };
layout(std430, binding = 6) readonly buffer ColliderData { vec4 colliderData[]; };
layout(std430, binding = 7) readonly buffer VertexColliderMasks { uint vertexColliderMasks[]; };
layout(std430, binding = 8) readonly buffer ParticleRepVertex { uint particleRepVertex[]; };
layout(std430, binding = 9) readonly buffer TerrainSdfBoxes { vec4 terrainSdfBoxes[]; };
layout(std430, binding = 10) readonly buffer TargetPositions { vec4 targetPos[]; };
layout(std430, binding = 11) readonly buffer ContactGuides { vec4 contactGuide[]; };
layout(std430, binding = 12) readonly buffer VertTriOffsets { uint vertTriOffsets[]; };
layout(std430, binding = 13) readonly buffer VertTriParticles { uint vertTriParticles[]; };
layout(std430, binding = 14) readonly buffer ParticleRepClothSlot { uint particleRepClothSlot[]; };

layout(binding = 0) uniform sampler3D uTerrainSdf;

uniform int ParticleCount;
uniform int ColliderCount;
uniform int SdfBoxCount;
uniform float SubstepDt;
uniform bool RelaxStretch;
uniform bool FinishLayers;
uniform vec4 SeparationPlane;
uniform int HasSdf;
uniform int HasOverflowBoxes;
uniform float PmxPerMeter;
uniform vec4 TouchSphere;
uniform vec3 TouchAnchor;
uniform vec3 TouchDirection;
uniform vec4 WorldToModelQuat;
uniform mat4 ModelToSdfUvw;

#include "cloth_terrain.glsl"

vec3 projectBodyCapsules(vec3 p, uint repVert) {
    if (ColliderCount <= 0) return p;
    uint packedMask = vertexColliderMasks[repVert];
    uint maskBits = packedMask & 0xFFFFu;
    if (maskBits == 0u) return p;
    float pushWeight = float((packedMask >> 16u) & 0xFFu) * (1.0 / 255.0);
    float restAllowance = float((packedMask >> 24u) & 0xFFu) * 0.015;
    int count = min(ColliderCount, 80);
    vec3 totalPush = vec3(0.0);
    for (int c = 0; c < count; c++) {
        vec4 c1 = colliderData[c * 2 + 1];
        if (c1.w < -0.5) continue;
        uint groupBit = 1u << uint(clamp(int(c1.w + 0.5), 0, 15));
        if ((maskBits & groupBit) == 0u) continue;
        vec4 c0 = colliderData[c * 2];
        vec3 a = c0.xyz;
        vec3 b = c1.xyz;
        float effRadius = c0.w - restAllowance + (restAllowance <= 0.001 ? 0.015 : 0.0);
        if (effRadius <= 0.001) continue;
        vec3 ab = b - a;
        float abLenSq = dot(ab, ab);
        float t = abLenSq > 1e-6 ? clamp(dot(p - a, ab) / abLenSq, 0.0, 1.0) : 0.0;
        vec3 closest = a + ab * t;
        vec3 delta = p - closest;
        float dist = length(delta);
        if (dist < effRadius) {
            vec3 dir = dist > 1e-4 ? (delta / dist) : vec3(0.0, 0.0, 1.0);
            totalPush += dir * (effRadius - dist);
        }
    }
    float pushLen = length(totalPush);
    if (pushLen > 1e-5) {
        float clampedLen = 1.1 * tanh(pushLen / 1.1) * pushWeight;
        p += (totalPush / pushLen) * clampedLen;
    }
    return p;
}

void testSegmentCorner(vec3 a, vec3 b, float edgeMargin, inout vec3 bestPush, inout float bestLenSq, inout bool hit) {
    const float ts[3] = float[3](0.25, 0.50, 0.75);
    for (int s = 0; s < 3; s++) {
        vec3 samplePt = mix(a, b, ts[s]);
        float d, absNY;
        vec3 n;
        if (sampleExactTerrain(samplePt, edgeMargin, d, n, absNY)) {
            float segMargin = mix(edgeMargin, edgeMargin * 0.65, smoothstep(0.80, 0.98, absNY));
            if (d < segMargin) {
                vec3 push = n * ((segMargin - d) * PmxPerMeter);
                float lenSq = dot(push, push);
                if (lenSq > bestLenSq) {
                    bestPush = push;
                    bestLenSq = lenSq;
                    hit = true;
                }
            }
        }
    }
}

bool testTriangleAxis(vec3 a, vec3 b, vec3 c, vec3 axis, vec3 halfSize,
                      inout float bestDepth, inout vec3 bestAxis) {
    float axisLen = length(axis);
    if (axisLen < 1e-6) return true;
    axis /= axisLen;
    float a0 = dot(axis, a);
    float b0 = dot(axis, b);
    float c0 = dot(axis, c);
    float triMin = min(a0, min(b0, c0));
    float triMax = max(a0, max(b0, c0));
    float boxRadius = dot(abs(axis), halfSize);
    if (triMin > boxRadius || triMax < -boxRadius) return false;
    float depth = min(boxRadius - triMin, triMax + boxRadius);
    if (depth < bestDepth) {
        bestDepth = depth;
        bestAxis = boxRadius - triMin <= triMax + boxRadius ? axis : -axis;
    }
    return true;
}

bool triangleTerrainPush(vec3 p0Model, vec3 p1Model, vec3 p2Model,
                         float layerBias, out vec3 pushModel) {
    vec3 p0Grid = (ModelToSdfUvw * vec4(p0Model, 1.0)).xyz * 4.0;
    vec3 p1Grid = (ModelToSdfUvw * vec4(p1Model, 1.0)).xyz * 4.0;
    vec3 p2Grid = (ModelToSdfUvw * vec4(p2Model, 1.0)).xyz * 4.0;
    float pushDepth = 0.0;
    vec3 pushAxis = vec3(0.0);
    float marginGrid = 0.024 + layerBias;
    vec3 lower = min(p0Grid, min(p1Grid, p2Grid));
    vec3 upper = max(p0Grid, max(p1Grid, p2Grid));
    int boxCount = min(SdfBoxCount, 64);
    for (int i = 0; i < boxCount; i++) {
        if (!overlapsBoxBounds(i, lower, upper, 1.733 * marginGrid)) continue;
        vec3 center = sBoxCenter[i].xyz;
        vec3 halfSize = sBoxHalf[i].xyz + vec3(marginGrid);
        vec3 a = boxLocalVector(i, p0Grid - center);
        vec3 b = boxLocalVector(i, p1Grid - center);
        vec3 c = boxLocalVector(i, p2Grid - center);
        vec3 e0 = b - a;
        vec3 e1 = c - b;
        vec3 e2 = a - c;
        float bestDepth = 1e9;
        vec3 bestAxis = vec3(0.0);
        bool overlap = true;
        overlap = overlap && testTriangleAxis(a, b, c, vec3(1,0,0), halfSize, bestDepth, bestAxis);
        overlap = overlap && testTriangleAxis(a, b, c, vec3(0,1,0), halfSize, bestDepth, bestAxis);
        overlap = overlap && testTriangleAxis(a, b, c, vec3(0,0,1), halfSize, bestDepth, bestAxis);
        overlap = overlap && testTriangleAxis(a, b, c, cross(e0, vec3(1,0,0)), halfSize, bestDepth, bestAxis);
        overlap = overlap && testTriangleAxis(a, b, c, cross(e0, vec3(0,1,0)), halfSize, bestDepth, bestAxis);
        overlap = overlap && testTriangleAxis(a, b, c, cross(e0, vec3(0,0,1)), halfSize, bestDepth, bestAxis);
        overlap = overlap && testTriangleAxis(a, b, c, cross(e1, vec3(1,0,0)), halfSize, bestDepth, bestAxis);
        overlap = overlap && testTriangleAxis(a, b, c, cross(e1, vec3(0,1,0)), halfSize, bestDepth, bestAxis);
        overlap = overlap && testTriangleAxis(a, b, c, cross(e1, vec3(0,0,1)), halfSize, bestDepth, bestAxis);
        overlap = overlap && testTriangleAxis(a, b, c, cross(e2, vec3(1,0,0)), halfSize, bestDepth, bestAxis);
        overlap = overlap && testTriangleAxis(a, b, c, cross(e2, vec3(0,1,0)), halfSize, bestDepth, bestAxis);
        overlap = overlap && testTriangleAxis(a, b, c, cross(e2, vec3(0,0,1)), halfSize, bestDepth, bestAxis);
        overlap = overlap && testTriangleAxis(a, b, c, cross(e0, e1), halfSize, bestDepth, bestAxis);
        if (overlap && bestDepth > pushDepth) {
            pushDepth = bestDepth;
            pushAxis = boxWorldVector(i, bestAxis);
        }
    }
    if (pushDepth == 0.0) return false;
    pushModel = quatRotate(WorldToModelQuat, pushAxis) * (pushDepth * PmxPerMeter);
    return dot(pushModel, pushModel) > 1e-8;
}

// Exact swept collision for a cloth edge. Sparse midpoint samples can miss a
// thin block when the edge crosses it between two sample points.
bool sweepTerrainEdge(vec3 start, vec3 end, float layerBias, out vec3 pushOut) {
    vec3 a = (ModelToSdfUvw * vec4(start, 1.0)).xyz * 4.0;
    vec3 b = (ModelToSdfUvw * vec4(end, 1.0)).xyz * 4.0;
    float bestDepth = 0.0;
    pushOut = vec3(0.0);
    vec3 lower = min(a, b);
    vec3 upper = max(a, b);
    for (int i = 0; i < min(SdfBoxCount, 64); i++) {
        if (!overlapsBoxBounds(i, lower, upper, 1.733 * (0.024 + layerBias))) continue;
        vec3 halfSize = sBoxHalf[i].xyz + vec3(0.024, 0.012, 0.024) + layerBias;
        vec3 local = boxLocalVector(i, a - sBoxCenter[i].xyz);
        vec3 delta = boxLocalVector(i, b - a);
        float enter = 0.0;
        float exit = 1.0;
        for (int axis = 0; axis < 3; axis++) {
            if (abs(delta[axis]) < 1e-6) {
                if (abs(local[axis]) >= halfSize[axis]) {
                    exit = -1.0;
                }
                continue;
            }
            float t0 = (-halfSize[axis] - local[axis]) / delta[axis];
            float t1 = (halfSize[axis] - local[axis]) / delta[axis];
            float nearT = min(t0, t1);
            float farT = max(t0, t1);
            enter = max(enter, nearT);
            exit = min(exit, farT);
        }
        if (enter < exit) {
            // A segment is a degenerate triangle. Separate its entire interval
            // on a box face or edge-cross axis, including through-going cuts.
            vec3 farEnd = local + delta;
            float depth = 1e9;
            vec3 n = vec3(0.0);
            if (any(greaterThanEqual(abs(delta), 2.0 * halfSize))) {
                for (int axis = 0; axis < 3; axis++) {
                    vec3 unit = vec3(0.0);
                    unit[axis] = 1.0;
                    testTriangleAxis(local, farEnd, farEnd, unit, halfSize, depth, n);
                    testTriangleAxis(local, farEnd, farEnd, cross(delta, unit), halfSize, depth, n);
                }
            } else {
                vec3 inside = local + delta * (0.5 * (enter + exit));
                vec3 clearance = halfSize - abs(inside);
                int axis = clearance.y <= min(clearance.x,clearance.z) ? 1 : clearance.x <= clearance.z ? 0 : 2;
                depth = clearance[axis];
                n[axis] = inside[axis] < 0.0 ? -1.0 : 1.0;
            }
            if (depth > bestDepth) {
                bestDepth = depth;
                pushOut = quatRotate(WorldToModelQuat, boxWorldVector(i, n)) * (depth * PmxPerMeter);
            }
        }
    }
    return dot(pushOut, pushOut) > 1e-8;
}

// Rest-pose side is attached to the triangle winding and follows its rotation.
// All four endpoints gather from the same Jacobi input. Tangential slip is free.
bool layerContact(uint pid, uvec4 entry, out vec3 push, out float contactWeight) {
    uint role = ((entry.w & 15u) - 2u) >> 1u;
    uvec4 ids;
    ids[role] = pid;
    ids[(role + 1u) & 3u] = entry.x;
    ids[(role + 2u) & 3u] = entry.y;
    ids[(role + 3u) & 3u] = entry.z;
    vec4 point = posIn[ids.x], a = posIn[ids.y], b = posIn[ids.z], c = posIn[ids.w];
    contactWeight = max(max(point.w, a.w), max(b.w, c.w));
    if (contactWeight <= 0.02) return false;
    vec3 ab = b.xyz - a.xyz, ac = c.xyz - a.xyz, rel = point.xyz - a.xyz;
    vec3 crossFace = cross(ab, ac);
    float area = length(crossFace);
    if (area < 1e-7) return false;
    vec3 n = crossFace / area;
    float v = dot(cross(rel, ac), n) / area;
    float w = dot(cross(ab, rel), n) / area;
    vec3 bary = vec3(1.0 - v - w, v, w);
    if (min(bary.x, min(bary.y, bary.z)) < -0.025) return false;
    bary = max(bary, vec3(0.0));
    bary /= dot(bary, vec3(1.0));
    if ((entry.w & 1u) != 0u) n = -n;
    float gap = min(0.008 * PmxPerMeter, 0.65 * uintBitsToFloat(entry.w & ~15u));
    float penetration = gap - dot(n, rel);
    if (penetration <= 0.0) return false;
    vec4 gradient = vec4(1.0, -bary);
    vec4 mass = vec4(particleParams[ids.x].x, particleParams[ids.y].x,
                     particleParams[ids.z].x, particleParams[ids.w].x);
    float denom = dot(mass, gradient * gradient);
    if (denom <= 1e-7 || mass[role] <= 0.0) return false;
    float delta = mass[role] * gradient[role] * penetration / denom;
    push = n * clamp(delta, -0.12 * PmxPerMeter, 0.12 * PmxPerMeter);
    return true;
}

void main() {
    loadTerrainBoxes();
    int boxCount = min(SdfBoxCount, 64);

    uint pid = gl_GlobalInvocationID.x;
    if (pid >= uint(ParticleCount)) return;

    vec4 selfIn = posIn[pid];
    vec4 params = particleParams[pid];
    float invMass = params.x;
    float layerBias = params.w;
    bool pinned = invMass <= 1e-5;

    vec3 pPos = selfIn.xyz;
    float contact = selfIn.w;
    bool aboveTerrain = dot(SeparationPlane, vec4(pPos, 1.0)) > 0.0;
    vec3 pTarget = targetPos[pid].xyz;
    vec3 guideTarget = mix(pTarget, contactGuide[pid].xyz, targetPos[pid].w);
    float invDtSq = 1.0 / max(SubstepDt * SubstepDt, 1e-6);
    bool terrainActive = (HasSdf != 0 || boxCount > 0);
    float edgeMargin = 0.024 + layerBias;

    uint start = constraintOffsets[pid];
    uint end = constraintOffsets[pid + 1u];

    vec3 structDelta = vec3(0.0);
    float structWeightSum = 0.0;
    float structCount = 0.0;
    vec3 bendDelta = vec3(0.0);
    float bendCount = 0.0;
    vec3 uNeighborSum = vec3(0.0);
    float maxNeighborContact = 0.0;
    vec3 layerDelta = vec3(0.0);
    float worstTension = 1.0;
    float shortestEdge = 1e9;
    vec3 tensionNeighbor = vec3(0.0);
    float tensionLength = 0.0;
    float tensionShare = 0.0;
    float layerCount = 0.0;
    float layerContactWeight = 0.0;

    vec3 bestEdgePush = vec3(0.0);
    float bestEdgePushLenSq = 0.0;
    bool hitEdge = false;

    for (uint e = start; e < end; e++) {
        uvec4 entry = constraintEntries[e];
        if (entry.w >= 2u) {
            vec3 push;
            float weight;
            if (!pinned && layerContact(pid, entry, push, weight)) {
                layerDelta += push;
                layerCount += 1.0;
                layerContactWeight = max(layerContactWeight, weight * 0.8);
            }
            continue;
        }
        uint qid = entry.x;
        float compliance = uintBitsToFloat(entry.z);
        uint flags = entry.w;

        vec4 qIn = posIn[qid];
        if (FinishLayers && (flags != 0u || max(contact, qIn.w) <= 0.02)) continue;
        vec3 qPos = qIn.xyz;
        vec3 qTarget = targetPos[qid].xyz;
        float qInvMass = particleParams[qid].x;

        // The animated pose at this substep is the undeformed reference for terrain contact.
        float targetLen = length(pTarget - qTarget);
        if (flags == 0u) shortestEdge = min(shortestEdge, targetLen);

        vec3 diff = pPos - qPos;
        float dist = length(diff);
        if (flags == 0u && max(selfIn.w, qIn.w) > 0.02) {
            float limit = 1.35 * targetLen + 0.0004 * PmxPerMeter;
            float tension = dist / max(limit, 1e-6);
            if (tension > worstTension) {
                worstTension = tension;
                tensionNeighbor = qPos;
                tensionLength = limit;
                // A fixed attachment may yield during contact if already displaced by the block.
                float a = pinned && contact > 0.02 ? smoothstep(0.0, 0.02 * PmxPerMeter, length(pPos - pTarget)) : invMass;
                float b = qInvMass <= 1e-5 && qIn.w > 0.02 ? smoothstep(0.0, 0.02 * PmxPerMeter, length(qPos - qTarget)) : qInvMass;
                tensionShare = a / max(a + b, 1e-6);
            }
        }
        if ((!RelaxStretch || FinishLayers) && dist > 1e-5) {
            float alpha = compliance * invDtSq;
            float wSum = invMass + qInvMass + alpha;
            if (wSum > 1e-6) {
                float err = FinishLayers ? max(0.0, dist - targetLen) : dist - targetLen;
                vec3 corr = -(invMass / wSum) * err * (diff / dist);
                if (flags == 0u) {
                    // 温和应变加权（严格保证 Jacobi 谱半径 <= 1，绝不产生奇偶棋盘格震荡）
                    float strain = abs(err) / max(targetLen, 0.002 * PmxPerMeter);
                    float wEdge = 1.0 + clamp((strain - 0.05) * 3.0, 0.0, 1.5);
                    structDelta += corr * wEdge;
                    structWeightSum += wEdge;
                    structCount += 1.0;
                } else {
                    bendDelta += corr;
                    bendCount += 1.0;
                }
            }
        }

        if (flags == 0u && terrainActive) {
            if (!FinishLayers) {
                vec3 qGuide = mix(qTarget, contactGuide[qid].xyz, targetPos[qid].w);
                uNeighborSum += qPos - qGuide;
                maxNeighborContact = max(maxNeighborContact, qIn.w);
            }
            if (aboveTerrain && dot(SeparationPlane, vec4(qPos, 1.0)) > 0.0) continue;
            if (!FinishLayers) testSegmentCorner(pPos, qPos, edgeMargin, bestEdgePush, bestEdgePushLenSq, hitEdge);
            vec3 exactEdgePush;
            if (sweepTerrainEdge(pPos, qPos, layerBias, exactEdgePush)) {
                float exactLenSq = dot(exactEdgePush, exactEdgePush);
                if (exactLenSq > bestEdgePushLenSq) {
                    bestEdgePush = exactEdgePush;
                    bestEdgePushLenSq = exactLenSq;
                    hitEdge = true;
                }
            }
        }
    }

    vec3 pNew = pPos;
    if (structWeightSum > 0.5) {
        // 分母严格 >= max(2.5, structWeightSum * 0.62)，确保单边步长永不超过 1.0，彻底消除奇偶震荡
        pNew += structDelta / max(2.5, structWeightSum * 0.62);
    }
    if (bendCount > 0.5) {
        pNew += (bendDelta / max(1.0, bendCount * 1.15)) * 0.72;
    }

    // Keep cloth attached to its animated skeleton within a scale-aware envelope.
    // Terrain projection below may still win when the animation target is inside a block.
    float maxFollowMeters = mix(0.18, 0.38, clamp(params.z, 0.0, 1.0));
    maxFollowMeters *= mix(0.85, 1.10, clamp(params.y / 0.65, 0.0, 1.0));
    vec3 followDelta = pNew - guideTarget;
    float followLen = length(followDelta);
    if (!RelaxStretch && followLen > maxFollowMeters * PmxPerMeter) {
        pNew = guideTarget + followDelta * ((maxFollowMeters * PmxPerMeter) / followLen);
    }
    // 接触区轻度位移场平滑：吸收残留高频锯齿，同时保持布面边长紧致
    float propagatedContact = max(contact, maxNeighborContact * 0.80);
    if (!FinishLayers && !pinned && structCount > 0.5 && propagatedContact > 0.02) {
        vec3 uSelf = pNew - guideTarget;
        vec3 uAvg = uNeighborSum / structCount;
        float fairWeight = 0.14 * smoothstep(0.02, 0.35, propagatedContact);
        pNew = guideTarget + mix(uSelf, uAvg, fairWeight);
    }
    contact = propagatedContact;

    // 90° 棱角边中点/四分点全量抬离，防止三角面横切方块棱角
    if (hitEdge) {
        pNew += bestEdgePush;
        contact = 1.0;
    }

    // Triangle-vs-box SAT catches a face crossing a block when all three
    // vertices and the sparse edge probes remain outside the block.
    if (terrainActive && !FinishLayers) {
        uint repSlot = particleRepClothSlot[pid];
        if (repSlot != 0xFFFFFFFFu) {
            uint triStart = vertTriOffsets[repSlot];
            uint triEnd = min(vertTriOffsets[repSlot + 1u], triStart + 12u);
            vec3 facePush = vec3(0.0);
            for (uint t = triStart; t < triEnd; t++) {
                uint base = t * 3u;
                vec3 tp0 = posIn[vertTriParticles[base]].xyz;
                vec3 tp1 = posIn[vertTriParticles[base + 1u]].xyz;
                vec3 tp2 = posIn[vertTriParticles[base + 2u]].xyz;
                if (aboveTerrain && dot(SeparationPlane, vec4(tp0, 1.0)) > 0.0
                        && dot(SeparationPlane, vec4(tp1, 1.0)) > 0.0
                        && dot(SeparationPlane, vec4(tp2, 1.0)) > 0.0) continue;
                vec3 triPush;
                if (triangleTerrainPush(tp0, tp1, tp2, layerBias, triPush)) {
                    if (dot(triPush, triPush) > dot(facePush, facePush)) facePush = triPush;
                    contact = 1.0;
                }
            }
            pNew += facePush;
        }
    }

    // 腰→裙摆父子拓扑防穿层 + 棱角跨越保护
    if (!RelaxStretch && terrainActive && contact > 0.02) {
        uvec2 link = parentLinks[pid];
        if (link.x != 0xFFFFFFFFu) {
            vec3 parentPos = posIn[link.x].xyz;
            float parentRest = uintBitsToFloat(link.y);
            vec3 linkPush = vec3(0.0);
            float linkPushLenSq = 0.0;
            bool linkHit = false;
            testSegmentCorner(parentPos, pNew, edgeMargin, linkPush, linkPushLenSq, linkHit);
            if (linkHit) {
                pNew += linkPush;
                contact = 1.0;
            }
            // 纵向抗拉伸限位（防止悬崖/台阶处裙摆上下环被拉成橡皮筋）
            vec3 toChild = pNew - parentPos;
            float parentDist = length(toChild);
            vec3 parentTarget = targetPos[link.x].xyz;
            float maxParentDist = max(parentRest * 1.08, length(pTarget - parentTarget) * 1.08);
            if (parentDist > maxParentDist && parentDist > 1e-5) {
                vec3 clamped = parentPos + toChild * (maxParentDist / parentDist);
                pNew = mix(pNew, clamped, 0.55);
            }
            // 深穿错侧脱困
            vec3 probeMid = mix(parentPos, pNew, 0.5);
            float dProbe, probeNY;
            vec3 nProbe;
            if (sampleExactTerrain(probeMid, 0.0, dProbe, nProbe, probeNY) && dProbe < -0.025) {
                vec3 safeAnchor = parentPos + nProbe * max(-dProbe * PmxPerMeter, parentRest * 0.45);
                pNew = mix(pNew, safeAnchor, 0.48);
                contact = 1.0;
            }
        }

    }

    if (TouchSphere.w > 0.0 && !pinned && !FinishLayers) {
        float radius = TouchSphere.w;
        vec3 delta = pNew - TouchSphere.xyz;
        float distanceToBall = length(delta);
        float proximity = 1.0 - smoothstep(0.65 * radius, 1.35 * radius, length(pTarget - TouchAnchor));
        vec3 displacement = TouchSphere.xyz + TouchDirection * radius - TouchAnchor;
        float attachmentDistance = length(displacement);
        proximity *= 1.0 - smoothstep(1.2 * radius, 3.0 * radius, attachmentDistance);
        displacement *= min(1.0, (1.2 * radius) / max(attachmentDistance, 0.0001));
        vec3 pull = pTarget + displacement - pNew;
        float mobility = clamp(invMass, 0.0, 1.0);
        pNew += pull * (0.12 * proximity * mobility);
        if (distanceToBall < radius && dot(delta, TouchDirection) >= 0.0) {
            vec3 pushDirection = distanceToBall > 0.0001 ? delta / distanceToBall : TouchDirection;
            pNew += pushDirection * ((radius - distanceToBall) * mobility * 0.4);
        }
    }
    if (!RelaxStretch && contact > 0.02) {
        pNew = projectBodyCapsules(pNew, particleRepVertex[pid]);
    }
    if (layerCount > 0.0) {
        vec3 separation = layerDelta / layerCount;
        // Bound each finishing correction so deep layer contacts cannot pull
        // adjacent vertices apart in one pass.
        if (FinishLayers && shortestEdge < 1e8) {
            float maxStep = max(0.0015 * PmxPerMeter, shortestEdge * 0.4);
            separation *= min(1.0, maxStep / max(length(separation), 1e-6));
        }
        pNew += separation;
        contact = max(contact, layerContactWeight);
    }
    if (worstTension > 1.0) {
        vec3 edge = pNew - tensionNeighbor;
        float len = length(edge);
        if (len > tensionLength) pNew -= edge * (tensionShare * (1.0 - tensionLength / len));
    }
    if (terrainActive) {
        // Terrain is projected last so a conflicting capsule cannot put a vertex back inside a block.
        vec4 guide = contactGuide[pid];
        if (!FinishLayers && contact > 0.02 && guide.w > 0.0) {
            vec3 offset = pNew - guide.xyz;
            float len = length(offset);
            float slack = max(mix(0.006,0.095,targetPos[pid].w) * PmxPerMeter, shortestEdge * 0.8);
            if (len > slack) pNew -= offset * ((1.0 - slack / len) * guide.w);
        }
        for (int pIter = 0; pIter < 2; pIter++) {
            float dFinal, finalNY;
            vec3 nFinal;
            if (sampleExactTerrain(pNew, 0.022 + layerBias, dFinal, nFinal, finalNY)) {
                float vertMargin = mix(0.022, 0.012, smoothstep(0.75, 0.96, finalNY)) + layerBias;
                if (dFinal < vertMargin) {
                    pNew += nFinal * ((vertMargin - dFinal) * PmxPerMeter);
                    contact = 1.0;
                }
            }
        }
    }

    posOut[pid] = vec4(pNew, contact);
}
