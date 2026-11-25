#version 430 core
layout(local_size_x = 128) in;
layout(std430, binding = 0) readonly buffer Positions { float position[]; };
layout(std430, binding = 1) readonly buffer Normals { float normal[]; };
layout(std430, binding = 2) readonly buffer Neighbors { int neighbor[]; };
layout(std430, binding = 3) readonly buffer PreviousWater { float water[]; };
layout(std430, binding = 4) writeonly buffer NextWater { float nextWater[]; };

uniform int VertexCount;
uniform float RainStrength;
uniform float StepSeconds;
uniform vec3 Up;
layout(binding = 0) uniform sampler2D TopDepthMap;
uniform bool HasTopDepth;
uniform mat4 TopProjView;
uniform vec2 TopBias;
uniform vec3 TopCenter;
uniform float TopProbeDistance;

const ivec2 DepthOffsets[5] = ivec2[](ivec2(0), ivec2(-1, 0), ivec2(1, 0), ivec2(0, -1), ivec2(0, 1));

float depthExposureAt(vec3 p, vec3 n) {
    vec3 projected = (TopProjView * vec4(p + n * (TopBias.x * 0.35) + Up * TopBias.x, 1.0)).xyz * 0.5 + 0.5;
    if (any(lessThan(projected, vec3(0.0))) || any(greaterThanEqual(projected, vec3(1.0)))) return 1.0;
    ivec2 size = textureSize(TopDepthMap, 0);
    ivec2 pixel = ivec2(projected.xy * vec2(size));
    float exposure = 0.0;
    for (int tap = 0; tap < 5; tap++) {
        ivec2 samplePixel = clamp(pixel + DepthOffsets[tap], ivec2(0), size - 1);
        float nearestSurface = texelFetch(TopDepthMap, samplePixel, 0).r;
        exposure += projected.z <= nearestSurface + TopBias.y ? 1.0 : 0.0;
    }
    return exposure * 0.2;
}

float skyExposure(vec3 p, vec3 n) {
    if (!HasTopDepth) return 1.0;
    float surfaceExposure = depthExposureAt(p, n);
    float sideProbeWeight = 1.0 - smoothstep(0.55, 0.85, abs(dot(n, Up)));
    if (surfaceExposure >= 0.8 || sideProbeWeight <= 0.001) return surfaceExposure;

    // A radial outward probe distinguishes the rain-facing shell from inward
    // surfaces whose top-down ray is covered by the skirt or sleeve shell.
    vec3 radial = p - TopCenter;
    radial -= Up * dot(radial, Up);
    vec3 sideNormal = n - Up * dot(n, Up);
    float normalLength = length(sideNormal);
    if (normalLength < 0.1) return surfaceExposure;
    float radialLength = length(radial);
    float outwardness = radialLength > 0.06
        ? dot(radial / radialLength, sideNormal / normalLength) : 1.0;
    if (outwardness <= 0.05) return surfaceExposure;

    float outsideExposure = depthExposureAt(p + n * TopProbeDistance, n);
    return max(surfaceExposure,
        outsideExposure * smoothstep(0.05, 0.35, outwardness) * sideProbeWeight);
}
vec3 vertexPosition(int i) {
    int k = i * 3;
    return vec3(position[k], position[k + 1], position[k + 2]);
}

void main() {
    int i = int(gl_GlobalInvocationID.x);
    if (i >= VertexCount) return;
    vec3 p = vertexPosition(i);
    int k = i * 3;
    vec3 n = vec3(normal[k], normal[k + 1], normal[k + 2]);
    float skyExposed = skyExposure(p, n);
    float film = water[i];
    float transport = 0.0;
    float neighborWater = 0.0;
    float deg = 0.0;
    float flowAccess = smoothstep(0.05, 0.35, skyExposed);
    for (int edge = 0; edge < 6; edge++) {
        int j = neighbor[i * 6 + edge];
        if (j < 0) break;
        vec3 stepAlongSurface = vertexPosition(j) - p;
        float slope = dot(stepAlongSurface, Up) / max(length(stepAlongSurface), 0.0001);
        neighborWater += water[j];
        deg += 1.0;
        // Let exposed vertical surfaces carry runoff while closing fully covered interiors.
        transport += (max(slope, 0.0) * water[j] + min(slope, 0.0) * film) * flowAccess;
    }
    float neighborAvg = deg > 0.0 ? neighborWater / deg : film;
    float diffusion = (neighborAvg - film) * mix(0.25, 0.55, flowAccess);
    float directHit = skyExposed * (0.08 + 0.92 * clamp(dot(Up, n), 0.0, 1.0));
    float deposition = 0.95 * RainStrength * directHit;
    // Existing film survives shelter. During rain, covered mesh interiors dry
    // faster as the surrounding exposed fabric continues to collect water.
    float shadowDrain = HasTopDepth ? 0.45 * (1.0 - smoothstep(0.0, 0.35, skyExposed)) : 0.0;
    float evaporation = mix(0.052, 0.17, RainStrength) + shadowDrain;
    nextWater[i] = clamp(film + StepSeconds * ((1.0 - film) * deposition - evaporation * film
            + (0.72 / 6.0) * transport + diffusion), 0.0, 1.0);
}
