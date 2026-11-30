#version 430 core
layout(local_size_x = 128) in;

layout(std430, binding = 0) readonly buffer ParticlePositions { vec4 particlePos[]; };
layout(std430, binding = 1) readonly buffer ClothVertInfo { uvec2 clothVertInfo[]; };
layout(std430, binding = 2) readonly buffer VertTriOffsets { uint vertTriOffsets[]; };
layout(std430, binding = 3) readonly buffer VertTriParticles { uint vertTriParticles[]; };
layout(std430, binding = 4) buffer SkinnedPositions { float skinnedPositions[]; };
layout(std430, binding = 5) buffer SkinnedNormals { float skinnedNormals[]; };
layout(std430, binding = 6) readonly buffer TargetPositions { vec4 targetPos[]; };

uniform int ClothVertexCount;

void main() {
    uint ci = gl_GlobalInvocationID.x;
    if (ci >= uint(ClothVertexCount)) return;

    uvec2 info = clothVertInfo[ci];
    uint vid = info.x;
    uint pid = info.y;
    vec4 pData = particlePos[pid];
    vec3 p = pData.xyz;
    float contact = pData.w;

    uint base3 = vid * 3u;
    vec3 disp = p - targetPos[pid].xyz;
    skinnedPositions[base3] += disp.x;
    skinnedPositions[base3 + 1u] += disp.y;
    skinnedPositions[base3 + 2u] += disp.z;

    // 仅在真正发生地形形变时，用 Rodrigues 最小旋转把原始平滑法线随曲面旋转，
    // 绝不拿粗糙三角面法线覆盖作者手调平滑法线！
    float deformWeight = clamp(max(contact, smoothstep(0.02, 0.25, length(disp))), 0.0, 1.0);
    if (deformWeight <= 1e-3) {
        return;
    }

    uint start = vertTriOffsets[ci];
    uint end = vertTriOffsets[ci + 1u];
    vec3 nOrigSum = vec3(0.0);
    vec3 nDefSum = vec3(0.0);
    for (uint t = start; t < end; t++) {
        uint tBase = t * 3u;
        uint p0 = vertTriParticles[tBase];
        uint p1 = vertTriParticles[tBase + 1u];
        uint p2 = vertTriParticles[tBase + 2u];

        vec3 t0 = targetPos[p0].xyz;
        vec3 t1 = targetPos[p1].xyz;
        vec3 t2 = targetPos[p2].xyz;
        nOrigSum += cross(t1 - t0, t2 - t0);

        vec3 d0 = particlePos[p0].xyz;
        vec3 d1 = particlePos[p1].xyz;
        vec3 d2 = particlePos[p2].xyz;
        nDefSum += cross(d1 - d0, d2 - d0);
    }

    float oLen = length(nOrigSum);
    float dLen = length(nDefSum);
    if (oLen > 1e-6 && dLen > 1e-6) {
        vec3 nOrig = nOrigSum / oLen;
        vec3 nDef = nDefSum / dLen;
        float cosA = clamp(dot(nOrig, nDef), -1.0, 1.0);
        if (cosA < 0.9998 && cosA > -0.96) {
            vec3 axis = cross(nOrig, nDef);
            float sinA = length(axis);
            if (sinA > 1e-5) {
                axis /= sinA;
                vec3 oldNor = vec3(
                    skinnedNormals[base3],
                    skinnedNormals[base3 + 1u],
                    skinnedNormals[base3 + 2u]
                );
                float oldLen = length(oldNor);
                if (oldLen > 1e-6) {
                    oldNor /= oldLen;
                    vec3 rotNor = oldNor * cosA
                        + cross(axis, oldNor) * sinA
                        + axis * dot(axis, oldNor) * (1.0 - cosA);
                    vec3 finalNor = normalize(mix(oldNor, normalize(rotNor), deformWeight));
                    skinnedNormals[base3] = finalNor.x;
                    skinnedNormals[base3 + 1u] = finalNor.y;
                    skinnedNormals[base3 + 2u] = finalNor.z;
                }
            }
        }
    }
}
