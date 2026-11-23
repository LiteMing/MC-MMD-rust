#version 430 core
layout(local_size_x = 128) in;
layout(std430, binding = 0) readonly buffer Positions { float position[]; };
layout(std430, binding = 1) readonly buffer Normals { float normal[]; };
layout(std430, binding = 2) readonly buffer Neighbors { int neighbor[]; };
layout(std430, binding = 3) readonly buffer PreviousWater { float water[]; };
layout(std430, binding = 4) writeonly buffer NextWater { float nextWater[]; };

uniform int VertexCount;
uniform float RainStrength;
uniform vec3 Up;

vec3 vertexPosition(int i) {
    int k = i * 3;
    return vec3(position[k], position[k + 1], position[k + 2]);
}

void main() {
    int i = int(gl_GlobalInvocationID.x);
    if (i >= VertexCount) return;
    vec3 p = vertexPosition(i);
    float film = water[i];
    float transport = 0.0;
    for (int edge = 0; edge < 6; edge++) {
        int j = neighbor[i * 6 + edge];
        if (j < 0) break;
        vec3 stepAlongSurface = vertexPosition(j) - p;
        float slope = dot(stepAlongSurface, Up) / max(length(stepAlongSurface), 0.0001);
        transport += max(slope, 0.0) * water[j] + min(slope, 0.0) * film;
    }
    int k = i * 3;
    vec3 n = vec3(normal[k], normal[k + 1], normal[k + 2]);
    float deposition = 0.085 * RainStrength * (0.08 + 0.92 * clamp(dot(Up, n), 0.0, 1.0));
    nextWater[i] = clamp(film * 0.976 + (1.0 - film) * deposition + 0.10 * transport, 0.0, 1.0);
}
