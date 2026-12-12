#version 330 core

layout(location = 0) in vec3 Position;
layout(location = 1) in vec3 Normal;
layout(location = 2) in vec2 UV0;
layout(location = 3) in vec2 SphereUV;
layout(location = 4) in float SurfaceWater;
layout(location = 5) in vec3 RainReference;

uniform mat4 ProjMat;
uniform mat4 ModelViewMat;
uniform vec3 LightDir;
uniform vec4 WorldKeyLight;
uniform float RainWetness;
uniform float SnowSpecks;
uniform vec3 RainUp;

out vec2 texCoord0;
out vec3 viewNormal;
out vec3 viewPos;
out vec3 viewLightDir;
out vec3 faceLightDir;
out vec2 sphereUV;
out float surfaceWater;
out vec3 rainAnchor;
out vec3 viewRainUp;

void main() {
    vec4 viewPosition = ModelViewMat * vec4(Position, 1.0);
    mat3 normalMatrix = transpose(inverse(mat3(ModelViewMat)));

    viewNormal = normalize(normalMatrix * Normal);
    viewLightDir = normalize(normalMatrix * normalize(LightDir));
    faceLightDir = viewLightDir;
    if (WorldKeyLight.w > 0.0) {
        vec3 key = mix(viewLightDir, WorldKeyLight.xyz, WorldKeyLight.w);
        if (dot(key, key) > 1e-6) viewLightDir = normalize(key);
        // Keep a soft, camera-facing fill on the face and neck in backlight.
        faceLightDir = normalize(mix(viewLightDir, vec3(0.0, 0.6, 0.8), 0.55 * WorldKeyLight.w));
    }
    viewPos = viewPosition.xyz;
    texCoord0 = UV0;
    sphereUV = SphereUV;
    surfaceWater = SurfaceWater;
    rainAnchor = RainReference;
    viewRainUp = RainWetness > 0.0 || SnowSpecks >= 0.005 ? normalize(normalMatrix * RainUp) : vec3(0, 1, 0);

    gl_Position = ProjMat * viewPosition;
}
