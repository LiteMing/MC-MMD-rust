#version 430 core
layout(local_size_x = 128) in;

layout(std430, binding = 0) readonly buffer FinalPositions { vec4 finalPos[]; };
layout(std430, binding = 1) readonly buffer ParticleParams { vec4 particleParams[]; };
layout(std430, binding = 2) readonly buffer ConstraintOffsets { uint constraintOffsets[]; };
layout(std430, binding = 3) readonly buffer ConstraintEntries { uvec4 constraintEntries[]; };
layout(std430, binding = 4) readonly buffer TargetPositions { vec4 targetPos[]; };
layout(std430, binding = 5) readonly buffer TerrainSdfBoxes { vec4 terrainSdfBoxes[]; };
layout(std430, binding = 6) buffer ClothTelemetry { uint telemetry[]; };

layout(binding = 0) uniform sampler3D uTerrainSdf;

uniform int ParticleCount;
uniform int SdfBoxCount;
uniform int HasSdf;
uniform int HasOverflowBoxes;
uniform float PmxPerMeter;
uniform bool DescribeWorstEdge;
uniform vec4 WorldToModelQuat;
uniform mat4 ModelToSdfUvw;

#include "cloth_terrain.glsl"

void main() {
    if (DescribeWorstEdge) {
        if (gl_GlobalInvocationID.x != 0u) return;
        uint key = telemetry[8];
        if (key == 0u) return;
        uint p = (key >> 5u) & 32767u;
        uvec4 entry = constraintEntries[constraintOffsets[p] + (key & 31u)];
        float um = 1e6 / PmxPerMeter;
        telemetry[9] = entry.x;
        telemetry[10] = uint(length(finalPos[p].xyz - finalPos[entry.x].xyz) * um);
        telemetry[11] = uint(length(targetPos[p].xyz - targetPos[entry.x].xyz) * um);
        telemetry[12] = uint(uintBitsToFloat(entry.y) * um);
        return;
    }
    loadTerrainBoxes();
    int boxCount = min(SdfBoxCount, 64);
    float absNY;

    uint pid = gl_GlobalInvocationID.x;
    if (pid >= uint(ParticleCount)) return;
    vec4 particle = finalPos[pid];
    vec3 p = particle.xyz;
    if (particle.w >= 0.99) atomicAdd(telemetry[0], 1u);
    vec3 target = targetPos[pid].xyz;
    float dispMeters = length(p - target) / max(PmxPerMeter, 1e-4);
    atomicMax(telemetry[5], uint(clamp(dispMeters * 1000000.0, 0.0, 2000000000.0)));
    if (dispMeters > 0.002) atomicAdd(telemetry[6], 1u);

    uint start = constraintOffsets[pid];
    uint end = constraintOffsets[pid + 1u];
    for (uint e = start; e < end; e++) {
        uvec4 entry = constraintEntries[e];
        if (entry.w > 1u && ((entry.w & 15u) >> 1u) == 1u) {
            vec4 a = finalPos[entry.x], b = finalPos[entry.y], c = finalPos[entry.z];
            if (max(max(a.w, b.w), max(c.w, particle.w)) > 0.02) {
                vec3 ab = b.xyz - a.xyz, ac = c.xyz - a.xyz, rel = p - a.xyz;
                vec3 n = cross(ab, ac);
                float areaSq = dot(n, n);
                float v = dot(cross(rel, ac), n), w = dot(cross(ab, rel), n);
                if (areaSq > 1e-12 && min(v, w) >= 0.0 && v + w <= areaSq) {
                    atomicAdd(telemetry[13], 1u);
                    float signN = (entry.w & 1u) == 0u ? 1.0 : -1.0;
                    float crossed = -signN * dot(rel, n) * inversesqrt(areaSq) / PmxPerMeter;
                    if (crossed > 0.001) {
                        atomicAdd(telemetry[14], 1u);
                        atomicMax(telemetry[15], uint(crossed * 1e6));
                    }
                }
            }
        }
        if (entry.w != 0u) continue;
        uint qid = entry.x;
        if (qid <= pid) continue;
        vec3 q = finalPos[qid].xyz;
        vec3 qTarget = targetPos[qid].xyz;
        float targetLen = length(target - qTarget);
        if (targetLen > 1e-4) {
            float ratio = max(length(p - q) - targetLen, 0.0) / targetLen;
            atomicMax(telemetry[4], uint(clamp(ratio * 1000.0, 0.0, 1000000.0)));
            uint rank = uint(clamp(256.0 * log2(1.0 + ratio), 0.0, 4095.0));
            if (rank > 0u) atomicMax(telemetry[8], (rank << 20u) | (pid << 5u) | (e - start));
        }
        if (HasSdf != 0 || boxCount > 0) {
            const float ts[3] = float[3](0.25, 0.50, 0.75);
            float worst = 1.0;
            for (int s = 0; s < 3; s++) {
                float d; vec3 n;
                if (sampleExactTerrain(mix(p, q, ts[s]), 0.0, d, n, absNY)) worst = min(worst, d);
            }
            if (worst < -0.001) {
                atomicAdd(telemetry[2], 1u);
                atomicMax(telemetry[7], uint(clamp(-worst * 1000000.0, 0.0, 2000000000.0)));
            }
        }
    }

    if (HasSdf != 0 || boxCount > 0) {
        float d; vec3 n;
        if (sampleExactTerrain(p, 0.0, d, n, absNY) && d < -0.001) {
            atomicAdd(telemetry[1], 1u);
            atomicMax(telemetry[3], uint(clamp(-d * 1000000.0, 0.0, 2000000000.0)));
        }
    }
}
