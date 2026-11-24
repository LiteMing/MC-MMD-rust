#version 330 core

layout(location = 0) in vec3 Position;
layout(location = 1) in vec3 Normal;
layout(location = 2) in vec2 UV0;
layout(location = 3) in vec2 SphereUV;
layout(location = 4) in float SurfaceWater;

uniform mat4 ProjMat;
uniform mat4 ModelViewMat;
uniform vec3 LightDir;
uniform float RainWetness;
uniform vec3 RainUp;

out vec2 texCoord0;
out vec3 viewNormal;
out vec3 viewPos;
out vec3 viewLightDir;
out vec2 sphereUV;
out float surfaceWater;
out vec2 rainPosition;
out float runoffSlope;

void main() {
    vec4 viewPosition = ModelViewMat * vec4(Position, 1.0);
    mat3 normalMatrix = transpose(inverse(mat3(ModelViewMat)));

    viewNormal = normalize(normalMatrix * Normal);
    viewLightDir = normalize(normalMatrix * normalize(LightDir));
    viewPos = viewPosition.xyz;
    texCoord0 = UV0;
    sphereUV = SphereUV;
    surfaceWater = SurfaceWater;
    if (RainWetness > 0.0) {
        vec3 sideways = cross(RainUp, abs(RainUp.z) > 0.97 ? vec3(0, 1, 0) : vec3(0, 0, 1));
        vec3 across = normalize(sideways);
        rainPosition = vec2(dot(Position, across + cross(across, RainUp) * 0.63), dot(Position, RainUp));
        runoffSlope = 1.0 - abs(dot(Normal, RainUp));
    } else {
        rainPosition = vec2(0.0);
        runoffSlope = 0.0;
    }

    gl_Position = ProjMat * viewPosition;
}
