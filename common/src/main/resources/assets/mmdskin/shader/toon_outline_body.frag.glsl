#version 330 core
#define MMD_CUTOUT_GRID

in vec2 texCoord0;
in vec3 viewNormal;
in vec3 viewPos;
in vec3 rainAnchor;

uniform sampler2D Sampler0;
uniform vec3 OutlineColor;
uniform vec4 MaterialEdge;
uniform bool HasDiffuse;
uniform bool HasRainReference;
uniform vec3 CameraFadeParams;

layout(location = 0) out vec4 fragColor;
layout(location = 1) out vec4 fragData1;
layout(location = 2) out vec4 fragData2;
layout(location = 3) out vec4 fragData3;

/* MMD_SURFACE_NOISE */
/* MMD_SURFACE_CUTOUT */

void main() {
    vec4 surface = HasDiffuse ? texture(Sampler0, texCoord0) : vec4(1.0);
    float alpha = surface.a;
    float transition = clamp(fwidth(alpha), 0.04, 0.27);
    float coverage = smoothstep(0.99 - transition, 0.99, alpha);
    if (coverage <= 0.0) discard;

    float cameraCoverage = clamp(CameraFadeParams.z, 0.0, 1.0);
    if (CameraFadeParams.x > CameraFadeParams.y) {
        cameraCoverage = min(cameraCoverage,
                smoothstep(CameraFadeParams.y, CameraFadeParams.x, length(viewPos)));
    }
    ivec2 cell = ivec2(gl_FragCoord.xy) & ivec2(3);
    const float bayer4[16] = float[16](
         0.0,  8.0,  2.0, 10.0,
        12.0,  4.0, 14.0,  6.0,
         3.0, 11.0,  1.0,  9.0,
        15.0,  7.0, 13.0,  5.0
    );
    float threshold = (bayer4[cell.y * 4 + cell.x] + 0.5) / 16.0;
    if (cameraCoverage <= threshold) discard;

    vec3 normal = normalize(viewNormal);
    vec3 edge = OutlineColor * MaterialEdge.rgb;
    if (HasDiffuse) edge = mix(edge, surface.rgb, 0.20);
    if (HasRainReference && mmdSurfaceCutout(rainAnchor, edge)) discard;
    fragColor = vec4(edge, MaterialEdge.a * coverage);
    fragData1 = vec4(normal * 0.5 + 0.5, 1.0);
    fragData2 = vec4(0.0, 0.0, 0.0, 1.0);
    fragData3 = vec4(0.0, 0.0, 0.0, 1.0);
}
