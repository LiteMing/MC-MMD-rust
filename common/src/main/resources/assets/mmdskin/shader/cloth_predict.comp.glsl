#version 430 core
layout(local_size_x = 128) in;

layout(std430, binding = 0) readonly buffer SkinnedPositions { float skinnedPositions[]; };
layout(std430, binding = 1) readonly buffer ParticleRepVertex { uint particleRepVertex[]; };
layout(std430, binding = 2) readonly buffer ParticleParams { vec4 particleParams[]; };
layout(std430, binding = 3) buffer CurrPositions { vec4 currPos[]; };
layout(std430, binding = 4) buffer StepMotion { vec4 stepMotion[]; };
layout(std430, binding = 5) buffer TargetPositions { vec4 targetPos[]; };
layout(std430, binding = 6) buffer PrevTargetPositions { vec4 prevTargetPos[]; };
layout(std430, binding = 7) readonly buffer ColliderData { vec4 colliderData[]; };
layout(std430, binding = 8) readonly buffer VertexColliderMasks { uint vertexColliderMasks[]; };
layout(std430, binding = 9) readonly buffer TerrainSdfBoxes { vec4 terrainSdfBoxes[]; };
layout(std430, binding = 10) buffer ContactGuides { vec4 contactGuide[]; };
layout(std430, binding = 11) readonly buffer UpperVertices { uint upperVertex[]; };

layout(binding = 0) uniform sampler3D uTerrainSdf;

uniform int ParticleCount;
uniform int ColliderCount;
uniform int SdfBoxCount;
uniform int Substep;
uniform int SubstepCount;
uniform float SubstepDt;
uniform int Reset;
uniform int HasSdf;
uniform int HasOverflowBoxes;
uniform float PmxPerMeter;
uniform vec3 ModelGravity;
uniform vec4 WorldToModelQuat;
uniform mat4 ModelToSdfUvw;
uniform mat4 PrevToCurrModel;
uniform vec4 StepRotation;
uniform vec4 ContactStepRotation;
uniform float HistoryScale;
layout(std430, binding = 12) buffer SolveCommands { uint commands[]; };
uniform vec4 SeparationPlane; // Optional fast path that clears the entire terrain set.
uniform vec4 TouchSphere;
uniform vec3 TouchAnchor;
shared uint needsSolve;
shared vec4 boxSeparationPlanes[64];

#include "cloth_terrain.glsl"

// One separating face per box, shared by the entire cloth. Testing every
// endpoint against the same face also excludes the connecting edges and faces.
void prepareBoxSeparationPlanes() {
    uint i = gl_LocalInvocationIndex;
    if (i < uint(SdfBoxCount)) {
        vec3 reference = ModelToSdfUvw[3].xyz * 4.0 + vec3(0.0, 0.8, 0.0);
        vec3 side = boxLocalVector(int(i), reference - sBoxCenter[i].xyz);
        vec3 distance = abs(side) - sBoxHalf[i].xyz;
        int axis = distance.y >= max(distance.x, distance.z) ? 1 : distance.x >= distance.z ? 0 : 2;
        vec3 unit = vec3(0.0);
        unit[axis] = side[axis] < 0.0 ? -1.0 : 1.0;
        vec3 normal = boxWorldVector(int(i), unit);
        float offset = dot(normal, sBoxCenter[i].xyz) + sBoxHalf[i][axis] + 0.030;
        boxSeparationPlanes[i] = vec4(normal, -offset);
    }
    barrier();
}

bool mayContactTerrain(vec3 p) {
    // The exact boxes do not cover omitted proxies when the SDF is in use.
    if (HasOverflowBoxes != 0 || SdfBoxCount == 0) return true;
    if (dot(SeparationPlane, vec4(p, 1.0)) > 0.0) return false;
    vec4 worldPosition = vec4((ModelToSdfUvw * vec4(p, 1.0)).xyz * 4.0, 1.0);
    for (int i = 0; i < SdfBoxCount; i++) {
        if (dot(boxSeparationPlanes[i], worldPosition) <= 0.0) return true;
    }
    return false;
}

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


// Keep an incoming particle on the entry side of an exact block proxy,
// even when the candidate endpoint has travelled past the proxy.
bool sweepTerrainBoxes(vec3 start, inout vec3 end, float layerBias, out vec3 hitNormal) {
    vec3 a = (ModelToSdfUvw * vec4(start, 1.0)).xyz * 4.0;
    vec3 b = (ModelToSdfUvw * vec4(end, 1.0)).xyz * 4.0;
    float hitTime = 1.0;
    vec3 worldNormal = vec3(0.0);
    vec3 lower = min(a, b);
    vec3 upper = max(a, b);
    for (int i = 0; i < min(SdfBoxCount, 64); i++) {
        if (!overlapsBoxBounds(i, lower, upper, 1.733 * (0.022 + layerBias))) continue;
        vec3 halfSize = sBoxHalf[i].xyz + vec3(0.022, 0.012, 0.022) + layerBias;
        vec3 local = boxLocalVector(i, a - sBoxCenter[i].xyz);
        vec3 delta = boxLocalVector(i, b - a);
        float enter = -1.0;
        float exit = hitTime;
        vec3 normal = vec3(0.0);
        for (int axis = 0; axis < 3; axis++) {
            if (abs(delta[axis]) < 1e-6) {
                if (abs(local[axis]) >= halfSize[axis]) exit = -1.0;
                continue;
            }
            float t0 = (-halfSize[axis] - local[axis]) / delta[axis];
            float t1 = (halfSize[axis] - local[axis]) / delta[axis];
            float nearTime = min(t0, t1);
            if (nearTime > enter) {
                enter = nearTime;
                normal = vec3(0.0);
                normal[axis] = -sign(delta[axis]);
            }
            exit = min(exit, max(t0, t1));
        }
        if (enter >= -1e-5 && enter < exit && exit > 0.0) {
            hitTime = max(enter, 0.0);
            worldNormal = boxWorldVector(i, normal);
        }
    }
    if (hitTime >= 1.0) return false;
    hitNormal = quatRotate(WorldToModelQuat, worldNormal);
    end -= hitNormal * ((1.0 - hitTime) * dot(end - start, hitNormal));
    return true;
}

// A compressed skirt can wrap opposite sides of one obstacle. Use one supporting
// plane per box, chosen from the character's side, as a reference for strain relief.
vec4 boxContactGuide(vec3 target, vec3 previous, vec3 upper, float layerBias, out float boardContact) {
    vec3 origin = ModelToSdfUvw[3].xyz * 4.0;
    vec3 torso = origin + vec3(0.0, 0.8, 0.0);
    vec3 grid = (ModelToSdfUvw * vec4(target, 1.0)).xyz * 4.0;
    vec3 lastGrid = (ModelToSdfUvw * vec4(previous, 1.0)).xyz * 4.0;
    vec3 upperGrid = (ModelToSdfUvw * vec4(upper, 1.0)).xyz * 4.0;
    vec3 displacement = vec3(0.0);
    vec2 radial = grid.xz - origin.xz;
    vec2 outward = radial / max(0.24, length(radial));
    vec3 escape = vec3(outward.x, 0.75, outward.y);
    float escapeDistance = 0.0;
    float access = 0.0;
    boardContact = 0.0;
    for (int i = 0; i < min(SdfBoxCount, 64); i++) {
        vec3 center = sBoxCenter[i].xyz, halfSize = sBoxHalf[i].xyz;
        int thin = halfSize.x < halfSize.y ? 0 : 1;
        if (halfSize.z < halfSize[thin]) thin = 2;
        vec3 up = boxLocalVector(i, vec3(0,1,0));
        float second = min(halfSize[(thin+1)%3], halfSize[(thin+2)%3]);
        float undersideY = center.y - dot(abs(up),halfSize);
        float rootAccess = smoothstep(-0.18,-0.07,origin.y-undersideY);
        // A merged floor can be broad and flat in aspect but much thicker
        // than the cloth's entire contact-follow envelope.
        if (2.0 * halfSize[thin] < 0.38 && halfSize[thin] < 0.45 * second
                && abs(up[thin]) > 0.35) {
            // An upper supporting surface with finite slopes past the rim.
            // Use one outward ray for adjoining boxes to keep a connected
            // hem on the same side while hanging past their edges.
            vec3 local = boxLocalVector(i, grid - center);
            vec3 lastLocal = boxLocalVector(i, lastGrid - center);
            float sideHeight = max(local[thin] * sign(up[thin]), lastLocal[thin] * sign(up[thin]));
            vec3 upperLocal = boxLocalVector(i, upperGrid - center);
            // A high point on the far side of an overhang can belong to
            // the same mesh while the entire hanging section clears its rim.
            vec3 toUpper = upperLocal - local;
            float t = abs(toUpper[thin]) > 1e-5
                    ? clamp(-local[thin] / toUpper[thin], 0.0, 1.0) : 0.0;
            vec3 outside = abs(local + t * toUpper) - halfSize;
            outside[thin] = 0.0;
            float rimAccess = 1.0 - smoothstep(0.04, 0.20, length(max(outside, vec3(0.0))));
            vec3 ray = boxLocalVector(i,escape);
            float margin = 0.024 + layerBias;
            float travel = (dot(abs(up),halfSize) - dot(up,local) + margin) / escape.y;
            for (int f = 0; f < 6; f++) {
                vec3 face = vec3(0.0);
                face[f/2] = (f%2 == 0) ? 1.0 : -1.0;
                float ny = dot(face,up);
                vec3 tangent = face - ny*up;
                vec3 plane = up + tangent / max(max(ny,length(tangent)/3.0),1e-5);
                float clearance = dot(abs(plane),halfSize) - dot(plane,local) + margin*length(plane);
                float advance = dot(plane,ray);
                travel = min(travel, clearance / max(escape.y, advance));
            }
            // Release progressively where even the lifted point is below
            // the lowest face, so the whole path back to the pose is clear.
            float underside = undersideY - margin;
            float below = underside - (grid.y + escape.y * max(travel,0.0));
            float upperSide = max(smoothstep(-0.12, -0.015, sideHeight + halfSize[thin]),
                    rimAccess * smoothstep(-0.12, -0.015, sign(up[thin]) * upperLocal[thin] + halfSize[thin]));
            float supported = rootAccess * upperSide * (1.0 - smoothstep(0.02,0.24,below));
            escapeDistance = max(escapeDistance,travel * supported);
            float weight = smoothstep(-0.045, 0.0, travel) * supported;
            boardContact = max(boardContact, weight);
            access = max(access, weight);
            continue;
        }
        vec3 side = boxLocalVector(i, torso - center);
        vec3 separation = abs(side) - halfSize;
        int axis = separation.y >= max(separation.x, separation.z) ? 1
                 : separation.x >= separation.z ? 0 : 2;
        if (separation[axis] <= 0.0) continue;
        float signN = side[axis] >= 0.0 ? 1.0 : -1.0;
        vec3 rel = boxLocalVector(i, grid - center);
        float margin = 0.025 + layerBias;
        float d = rel[axis] * signN - halfSize[axis] - margin;
        if (d > 0.15 || d < -2.0 * halfSize[axis] - 0.15) continue;
        vec3 tangential = max(abs(rel) - halfSize, vec3(0.0));
        tangential[axis] = 0.0;
        float lateral;
        vec2 slide = vec2(0.0);
        if (axis == 1 && signN > 0.0) {
            // Move the hem up and out around a convex rim. Stop at the first
            // clear face so unsupported material can hang below the block top.
            vec2 toRim = halfSize.xz + margin - abs(rel.xz);
            float depth = max(0.018, -d);
            slide = clamp(rel.xz / depth, -1.0, 1.0)
                  * (1.0 - smoothstep(vec2(depth), vec2(2.0 * depth), toRim));
            d = max(d, -min(toRim.x, toRim.y));
            lateral = 1.0 - smoothstep(0.0, 0.028, length(tangential));
        } else {
            lateral = 1.0 - smoothstep(0.025, max(0.16, -1.8 * d), length(tangential));
        }
        if (lateral == 0.0) continue;
        access = max(access, lateral * (1.0 - smoothstep(0.05, 0.15, d)));
        // Monotone compression keeps nearby layers in order even inside the margin.
        float soft = 0.018;
        if (d < soft) {
            float shift = lateral * (soft * exp((d - soft) / soft) - d);
            vec3 boxShift = vec3(slide.x, 0.0, slide.y) * shift;
            boxShift[axis] = shift * signN;
            vec3 worldShift = boxWorldVector(i, boxShift);
            displacement = mix(displacement, worldShift, greaterThan(abs(worldShift), abs(displacement)));
        }
    }
    displacement = mix(displacement,escape * escapeDistance,boardContact);
    return vec4(target + quatRotate(WorldToModelQuat, displacement) * PmxPerMeter, access);
}

void predict(uint pid) {
    int boxCount = min(SdfBoxCount, 64);

    uint repVert = particleRepVertex[pid];
    vec4 params = particleParams[pid];
    float invMass = params.x;
    float layerBias = params.w;

    vec3 curr = currPos[pid].xyz;
    float contact = currPos[pid].w;
    // Carry only integrated motion. Jacobi position corrections separate layers
    // and project onto terrain; feeding them into Verlet launches the hem again.
    vec3 motion = stepMotion[pid].xyz;

    uint base3 = repVert * 3u;
    vec3 rawTarget = vec3(
            skinnedPositions[base3],
            skinnedPositions[base3 + 1u],
            skinnedPositions[base3 + 2u]
        );
    if (Substep == 0) {
        bool invalid = any(isnan(curr)) || any(isinf(curr)) || any(isnan(motion)) || any(isinf(motion));
        if (Reset != 0 || invalid) {
            curr = rawTarget;
            motion = vec3(0.0);
            contact = 0.0;
            prevTargetPos[pid] = vec4(rawTarget, 1.0);
        } else {
            curr = (PrevToCurrModel * vec4(curr, 1.0)).xyz;
            motion = mat3(PrevToCurrModel) * motion * HistoryScale;
            prevTargetPos[pid] = vec4(targetPos[pid].xyz, 0.0);
        }
    }

    float alpha = float(Substep + 1) / float(max(SubstepCount, 1));
    vec3 interpTarget = rawTarget;
    if (Substep + 1 < SubstepCount && prevTargetPos[pid].w == 0.0) {
        // Blend local animation, then follow the rigid root's arc in the current frame.
        float previousScale = length(PrevToCurrModel[0].xyz);
        vec3 local = mix(prevTargetPos[pid].xyz * previousScale, rawTarget, alpha);
        interpTarget = quatRotate(StepRotation, local) + (1.0 - alpha) * PrevToCurrModel[3].xyz;
    }
    float boardContact;
    uint upperBase = upperVertex[pid] * 3u;
    vec3 upper = vec3(skinnedPositions[upperBase], skinnedPositions[upperBase+1u], skinnedPositions[upperBase+2u]);
    vec4 guide = boxContactGuide(interpTarget, curr, upper, layerBias, boardContact);
    // Carry the contact displacement through release. Filtering the absolute
    // position here would delay the underlying PMX animation as well.
    if (prevTargetPos[pid].w == 0.0 && (targetPos[pid].w > 0.001 || boardContact > 0.0)) {
        vec3 previousOffset = contactGuide[pid].xyz - targetPos[pid].xyz;
        if (Substep == 0) previousOffset = mat3(PrevToCurrModel) * previousOffset;
        float history = exp(-24.0 * SubstepDt);
        guide.xyz = interpTarget + mix(guide.xyz - interpTarget,previousOffset,history);
        boardContact = max(boardContact,targetPos[pid].w * history);
        guide.w = max(guide.w,boardContact);
    }
    targetPos[pid] = vec4(interpTarget, boardContact);
    contactGuide[pid] = guide;
    // Drive toward the collision-feasible pose. A spring pulling toward a point
    // inside the support would rebuild inward velocity at every substep.
    vec3 driveTarget = mix(interpTarget, guide.xyz, boardContact);
    float lift = length(driveTarget - interpTarget);

    bool pinned = invMass <= 1e-5;
    vec3 pathStart = curr;
    vec3 prev = curr - motion;
    if (contact > 0.02 && prevTargetPos[pid].w == 0.0) {
        // Transport contact history around the moving root before the sweep.
        // Keeping the path start in world space lets a pillar stop this motion.
        float previousAlpha = float(Substep) / float(SubstepCount);
        vec3 pivot = (1.0 - previousAlpha) * PrevToCurrModel[3].xyz;
        vec3 rootStep = -PrevToCurrModel[3].xyz / float(SubstepCount);
        curr = pivot + quatRotate(ContactStepRotation, curr - pivot) + rootStep;
        prev = pivot + quatRotate(ContactStepRotation, prev - pivot) + rootStep;
    }
    if (pinned) {
        // A pinned boundary follows the animation in free space, but keeps the
        // last collision-resolved position while it is still inside a block.
        if (contact <= 0.02) {
            curr = driveTarget;
            prev = curr;
        } else {
            prev = curr;
            curr = mix(curr, driveTarget, 0.18);
        }
    } else if (contact <= 0.02) {
        // PMX skinning supplies motion outside the terrain contact region.
        curr = driveTarget;
        prev = curr;
    } else {
        vec3 disp = (curr - prev) * 0.86;
        float maxDisp = 0.18 * PmxPerMeter;
        float dispLen = length(disp);
        if (dispLen > maxDisp) {
            disp *= (maxDisp / dispLen);
        }

        prev = curr;
        vec3 gStep = ModelGravity * (SubstepDt * SubstepDt) * (0.22 * smoothstep(0.05, 0.6, contact));
        curr += disp + gStep;

        float authoredDrive = clamp(params.y * 3.0, 0.12, 0.72);
        float openDrive = authoredDrive / float(max(SubstepCount, 1)) * 2.2;
        float contactBlend = smoothstep(0.02, 0.45, contact);
        float contactDrive = mix(0.10, 0.22, clamp(params.y / 0.22, 0.0, 1.0));
        float drive = clamp(mix(openDrive, contactDrive, contactBlend), 0.0, 0.72);
        curr = mix(curr, driveTarget, drive);
    }

    if (contact > 0.02) curr = projectBodyCapsules(curr, repVert);

    bool hitTerrain = false;
    if (HasSdf != 0 || boxCount > 0) {
        vec3 sweepNormal;
        if (boxCount > 0 && sweepTerrainBoxes(pathStart, curr, layerBias, sweepNormal)) {
            vec3 move = curr - pathStart;
            vec3 tangent = move - sweepNormal * dot(move, sweepNormal);
            prev = curr - tangent * 0.25;
            hitTerrain = true;
        }
        vec3 mid = 0.5 * (pathStart + curr);
        float dMid, midNY;
        vec3 nMid;
        // The volume also covers proxies outside the analytic buffer budget.
        if (!hitTerrain && HasOverflowBoxes != 0 && sampleExactTerrain(mid, 0.022 + layerBias, dMid, nMid, midNY)) {
            float midMargin = mix(0.022, 0.012, smoothstep(0.75, 0.96, midNY)) + layerBias;
            if (dMid < midMargin) {
                curr += nMid * ((midMargin - dMid) * PmxPerMeter);
                hitTerrain = true;
            }
        }

        for (int pIter = 0; pIter < 2; pIter++) {
            float dEnd, endNY;
            vec3 nEnd;
            if (sampleExactTerrain(curr, 0.022 + layerBias, dEnd, nEnd, endNY)) {
                float endMargin = mix(0.022, 0.012, smoothstep(0.75, 0.96, endNY)) + layerBias;
                if (dEnd < endMargin) {
                    vec3 deltaMove = curr - prev;
                    float nComp = dot(deltaMove, nEnd);
                    vec3 tang = deltaMove - nEnd * nComp;
                    curr += nEnd * ((endMargin - dEnd) * PmxPerMeter);
                    prev = curr - nEnd * max(nComp, 0.0) - tang * 0.25;
                    hitTerrain = true;
                }
            }
        }
    }

    if (hitTerrain) {
        contact = 1.0;
        if (length(curr - prev) < 0.0008 * PmxPerMeter) {
            prev = curr;
        }
    } else {
        contact = max(0.0, contact - 0.12);
    }

    // A supported point stays in contact even when the projection has left
    // a small clearance. Releasing it there makes the next prediction snap
    // to the animated position below the board, then back onto its surface.
    contact = max(contact, boardContact * smoothstep(0.001, 0.012, lift / PmxPerMeter));
    if (pinned) prev = curr;

    currPos[pid] = vec4(curr, contact);
    stepMotion[pid] = vec4(curr - prev, 0.0);
    // A separating half-space for ALL endpoints also excludes their edges
    // and triangle interiors. Preserve every deformed/contacting island.
    bool mayTouch = !pinned && TouchSphere.w > 0.0 &&
        (distance(curr, TouchSphere.xyz) < TouchSphere.w ||
            (distance(TouchAnchor, TouchSphere.xyz) < 4.0 * TouchSphere.w &&
                distance(interpTarget, TouchAnchor) < 1.35 * TouchSphere.w));
    if (mayTouch || contact > 0.0 || boardContact > 0.0 || any(notEqual(curr, interpTarget)) || mayContactTerrain(curr)) {
        atomicOr(needsSolve, 1u);
    }
}

void main() {
    if (gl_LocalInvocationIndex == 0u) needsSolve = 0u;
    loadTerrainBoxes(); // includes a workgroup barrier
    prepareBoxSeparationPlanes();
    uint pid = gl_GlobalInvocationID.x;
    if (pid < uint(ParticleCount)) predict(pid);
    barrier();
    if (gl_LocalInvocationIndex == 0u && needsSolve != 0u) {
        atomicMax(commands[3 * Substep], gl_NumWorkGroups.x);
    }
}
