#version 330 core

in vec2 texCoord0;
in vec3 viewNormal;
in vec3 viewPos;
in vec3 viewLightDir;
in vec2 sphereUV;
in float surfaceWater;
in vec2 rainPosition;
in float runoffSlope;

uniform sampler2D Sampler0;
uniform sampler2D SphereSampler;
uniform sampler2D ToonSampler;
uniform int SphereMode;
uniform bool HasToon;
uniform bool HasDiffuse;
uniform bool PupilParallax;
uniform float RainWetness;
uniform bool HasRainMesh;
uniform float RainPhase;
uniform int FaceShading;
uniform bool TranslucentPass;
uniform float MaterialAlpha;
uniform bool PmxMaterial;
uniform vec3 MaterialDiffuse;
uniform vec3 MaterialAmbient;
uniform vec4 MaterialSpecular;
uniform float LightIntensity;
uniform int ToonLevels;
uniform float RimPower;
uniform float RimIntensity;
uniform vec3 ShadowColor;
uniform float SpecularPower;
uniform float SpecularIntensity;
uniform float AlphaCutoff;

layout(location = 0) out vec4 fragColor;
layout(location = 1) out vec4 fragData1;
layout(location = 2) out vec4 fragData2;
layout(location = 3) out vec4 fragData3;

float saturate(float value) {
    return clamp(value, 0.0, 1.0);
}

vec2 rainStreak(vec2 position) {
    vec2 grid = position * vec2(4.8, 1.16);
    // Compute coverage from continuous coordinates to avoid flicker at cell boundaries.
    float edge = max(fwidth(grid.x), 0.008);
    float farFade = 1.0 - smoothstep(0.12, 0.45, edge);
    float lane = floor(grid.x);
    float seed = fract(sin(lane * 127.1 + 19.7) * 43758.5453);
    float center = 0.18 + 0.64 * seed + 0.09 * sin(position.y * 1.7 + seed * 23.0);
    float crossDistance = abs(fract(grid.x) - center);
    float speed = 1.0 + floor(3.0 * seed);
    float down = fract(grid.y + RainPhase * speed + seed * 19.3);
    float bead = 1.0 - smoothstep(0.03, 0.16, abs(down - 0.20));
    float trail = smoothstep(0.17, 0.30, down) * (1.0 - smoothstep(0.34, 0.83, down));
    float width = mix(0.023, 0.067, bead);
    float coverage = (1.0 - smoothstep(width, width + edge, crossDistance))
            * smoothstep(0.27, 0.52, seed) * farFade;
    return vec2(coverage * trail, coverage * bead);
}

void main() {
    vec3 normal = normalize(viewNormal);
    if (!gl_FrontFacing) normal = -normal;
    vec3 viewDir = normalize(-viewPos);
    vec2 diffuseUV = texCoord0;
    if (PupilParallax) {
        vec3 dx = dFdx(viewPos), dy = dFdy(viewPos);
        vec2 ux = dFdx(texCoord0), uy = dFdy(texCoord0);
        float determinant = ux.x * uy.y - uy.x * ux.y;
        vec3 tangent = (dx * uy.y - dy * ux.y) * sign(determinant);
        vec3 bitangent = (dy * ux.x - dx * uy.x) * sign(determinant);
        if (abs(determinant) > 1e-10 && dot(tangent, tangent) > 1e-12 && dot(bitangent, bitangent) > 1e-12) {
            vec2 shift = vec2(dot(viewDir, normalize(tangent)), dot(viewDir, normalize(bitangent)));
            diffuseUV -= shift * 0.002 * smoothstep(0.15, 0.6, dot(normal, viewDir));
        }
    }
    vec4 texColor = HasDiffuse ? texture(Sampler0, diffuseUV) : vec4(1.0);
    float alpha = texColor.a * saturate(MaterialAlpha);
    if (alpha <= AlphaCutoff || TranslucentPass == (alpha >= 0.99)) {
        discard;
    }

    vec3 albedo = texColor.rgb * (PmxMaterial ? MaterialDiffuse : vec3(1.0));
    vec3 lightDir = normalize(viewLightDir);

    vec3 additiveSphere = vec3(0.0);
    if (SphereMode != 0 && FaceShading == 0) {
        vec2 uv = SphereMode == 3 ? sphereUV : clamp(normal.xy * 0.5 + 0.5, vec2(0.001), vec2(0.999));
        vec4 sphere = texture(SphereSampler, uv);
        if (SphereMode == 2) {
            additiveSphere = sphere.rgb * sphere.a;
        } else {
            albedo *= mix(vec3(1.0), sphere.rgb, sphere.a);
        }
    }

    float NdotL = dot(normal, lightDir);
    float halfLambert = NdotL * 0.5 + 0.5;

    float width = mix(0.14, 0.23, saturate((float(ToonLevels) - 2.0) / 3.0));
    float toonRamp = smoothstep(0.50 - width, 0.50 + width, halfLambert);
    vec3 tone = mix(ShadowColor, vec3(1.0), toonRamp);
    if (FaceShading != 0) {
        float amount = FaceShading == 1 ? 0.30 : 0.12;
        float faceShadow = 1.0 - smoothstep(0.14, 0.85, halfLambert);
        tone = mix(vec3(1.0), vec3(0.94, 0.84, 0.87), faceShadow * amount);
    } else if (HasToon) {
        float height = float(textureSize(ToonSampler, 0).y);
        float texel = 0.5 / height;
        float y = mix(texel, 1.0 - texel, saturate(halfLambert));
        vec3 ramp = textureLod(ToonSampler, vec2(0.5, y), 0.0).rgb * 0.4;
        ramp += textureLod(ToonSampler, vec2(0.5, max(texel, y - width * 0.40)), 0.0).rgb * 0.3;
        ramp += textureLod(ToonSampler, vec2(0.5, min(1.0 - texel, y + width * 0.40)), 0.0).rgb * 0.3;
        tone = mix(tone, ramp, 0.72);
    }

    float floorLight = FaceShading == 0 ? 0.22 : 0.38;
    float lightFactor = mix(floorLight, 1.0, pow(saturate(LightIntensity), 0.72));
    vec3 ambient = PmxMaterial && FaceShading == 0 ? clamp(MaterialAmbient, 0.0, 1.0) * 0.11 : vec3(0.0);
    vec3 finalColor = (albedo * mix(tone, vec3(1.0), ambient) + additiveSphere) * lightFactor;

    vec3 halfDir = normalize(lightDir + viewDir);
    float specAngle = saturate(dot(normal, halfDir));
    float specular = pow(specAngle, max(SpecularPower, 1.0));
    float specThreshold = mix(0.82, 0.96, clamp(SpecularPower / 96.0, 0.0, 1.0));
    float specBand = smoothstep(specThreshold - 0.02, specThreshold + 0.02, specular);
    float specMask = smoothstep(0.36, 0.72, halfLambert);
    if (PmxMaterial && FaceShading == 0) {
        finalColor += MaterialSpecular.rgb * pow(specAngle, max(MaterialSpecular.a, 1.0)) * specMask * lightFactor;
    } else if (!PmxMaterial) {
        finalColor += vec3(1.0) * specBand * SpecularIntensity * specMask * 0.5;
    }

    float fresnel = 1.0 - saturate(dot(viewDir, normal));
    float rim = pow(fresnel, max(RimPower, 1.0));
    if (FaceShading == 0) {
        finalColor += albedo * rim * RimIntensity * lightFactor * 0.22;
    }

    if (RainWetness > 0.0 && FaceShading == 0) {
        float film = RainWetness * (HasRainMesh ? mix(0.36, 1.0, saturate(surfaceWater)) : 0.58);
        vec2 runoff = rainStreak(rainPosition) * smoothstep(0.08, 0.73, runoffSlope);
        runoff *= smoothstep(0.05, 0.52, film);
        float reflected = pow(specAngle, mix(16.0, 44.0, film));
        vec3 skyReflection = vec3(0.70, 0.80, 0.91) * max(LightIntensity, 0.28);
        finalColor *= 1.0 - 0.27 * film - 0.16 * runoff.x;
        finalColor += skyReflection * (film * (0.39 * reflected + 0.14 * fresnel)
                + runoff.x * (0.035 + 0.09 * reflected)
                + runoff.y * (0.11 + 0.25 * reflected + 0.13 * fresnel));
    }

    fragColor = vec4(finalColor, TranslucentPass ? alpha : 1.0);
    fragData1 = vec4(normal * 0.5 + 0.5, 1.0);
    fragData2 = vec4(0.0, 0.0, 0.0, 1.0);
    fragData3 = vec4(0.0, 0.0, 0.0, 1.0);
}
