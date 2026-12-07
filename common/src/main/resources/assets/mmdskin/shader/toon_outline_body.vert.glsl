#version 330 core

layout(location = 0) in vec3 Position;
layout(location = 1) in vec3 Normal;
layout(location = 2) in vec2 UV0;
layout(location = 5) in vec3 RainReference;

uniform mat4 ProjMat;
uniform mat4 ModelViewMat;
uniform float OutlineWidth;

out vec2 texCoord0;
out vec3 viewNormal;
out vec3 viewPos;
out vec3 rainAnchor;

void main() {
    mat3 normalMatrix = transpose(inverse(mat3(ModelViewMat)));
    vec3 transformedNormal = normalize(normalMatrix * Normal);
    vec4 vPos = ModelViewMat * vec4(Position, 1.0);
    viewPos = vPos.xyz;

    float viewDepth = max(-vPos.z, 0.5);
    // Hold the projected width through normal gameplay distances, with bounded extrusion.
    float outlineScale = clamp(viewDepth / 2.5, 0.72, 3.0);
    float distanceFade = clamp(1.0 - (viewDepth - 25.0) / 15.0, 0.0, 1.0);
    float extrusion = OutlineWidth * outlineScale * distanceFade;
    vPos.xy += transformedNormal.xy * extrusion;
    // A front-facing averaged vertex normal must never pull a back face toward the camera.
    vPos.z -= extrusion * (0.6 + 0.4 * max(0.0, transformedNormal.z));

    gl_Position = ProjMat * vPos;
    texCoord0 = UV0;
    rainAnchor = RainReference;
    viewNormal = transformedNormal;
}
