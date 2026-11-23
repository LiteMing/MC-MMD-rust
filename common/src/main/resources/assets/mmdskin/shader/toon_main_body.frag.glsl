#version 330 core

in vec2 texCoord0;
in vec3 viewNormal;
in vec3 viewPos;
in vec3 viewLightDir;
in vec2 sphereUV;
in float surfaceWater;

uniform sampler2D Sampler0;
uniform sampler2D SphereSampler;
uniform sampler2D ToonSampler;
uniform int SphereMode;
uniform bool HasToon;
uniform bool HasDiffuse;
uniform bool PupilParallax;
uniform bool HasSurfaceRain;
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

void main() {
    vec3 normal = normalize(viewNormal);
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
            diffuseUV -= shift * 0.006 * smoothstep(0.15, 0.6, dot(normal, viewDir));
        }
    }
    vec4 texColor = HasDiffuse ? texture(Sampler0, diffuseUV) : vec4(1.0);
    if (texColor.a < AlphaCutoff) {
        discard;
    }

    vec3 albedo = texColor.rgb * (PmxMaterial ? MaterialDiffuse : vec3(1.0));
    vec3 lightDir = normalize(viewLightDir);

    vec3 additiveSphere = vec3(0.0);
    if (SphereMode != 0) {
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

    float bands = float(max(ToonLevels, 2));
    float edgeSoftness = mix(0.08, 0.04, clamp((bands - 2.0) / 3.0, 0.0, 1.0));

    float toonRamp;
    if (bands <= 2.0) {
        toonRamp = smoothstep(0.5 - edgeSoftness, 0.5 + edgeSoftness, halfLambert);
    } else {
        float scaled = halfLambert * (bands - 1.0);
        float s = floor(scaled);
        float f = fract(scaled);
        float blend = smoothstep(0.5 - edgeSoftness, 0.5 + edgeSoftness, f);
        toonRamp = saturate((s + blend) / (bands - 1.0));
    }

    vec3 shadowColor = albedo * ShadowColor;
    float shadowLum = dot(shadowColor, vec3(0.299, 0.587, 0.114));
    vec3 coolShift = vec3(shadowLum * 0.85, shadowLum * 0.88, shadowLum * 1.1);
    vec3 shadowTint = mix(shadowColor, coolShift, 0.2);

    vec3 baseColor = mix(shadowTint, albedo, toonRamp);
    if (HasToon) {
        float height = float(textureSize(ToonSampler, 0).y);
        float y = mix(0.5 / height, 1.0 - 0.5 / height, saturate(halfLambert));
        baseColor = albedo * texture(ToonSampler, vec2(0.5, y)).rgb;
    }

    float lightFactor = max(LightIntensity, 0.2);
    vec3 finalColor = baseColor * lightFactor;
    vec3 ambientColor = PmxMaterial ? texColor.rgb * MaterialAmbient * 0.25 : albedo * 0.1;
    finalColor = max(finalColor, ambientColor);
    finalColor += additiveSphere * lightFactor;

    vec3 halfDir = normalize(lightDir + viewDir);
    float specAngle = saturate(dot(normal, halfDir));
    float specular = pow(specAngle, max(SpecularPower, 1.0));
    float specThreshold = mix(0.82, 0.96, clamp(SpecularPower / 96.0, 0.0, 1.0));
    float specBand = smoothstep(specThreshold - 0.02, specThreshold + 0.02, specular);
    float specMask = step(0.5, halfLambert);
    if (PmxMaterial) {
        finalColor += MaterialSpecular.rgb * pow(specAngle, max(MaterialSpecular.a, 1.0)) * specMask * lightFactor;
    } else {
        finalColor += vec3(1.0) * specBand * SpecularIntensity * specMask * 0.5;
    }

    float fresnel = 1.0 - saturate(dot(viewDir, normal));
    float rim = pow(fresnel, max(RimPower, 1.0));
    float rimEdge = smoothstep(0.7, 0.9, rim);
    float rimMask = 1.0 - toonRamp;
    finalColor += albedo * rimEdge * RimIntensity * rimMask * 0.35;

    if (HasSurfaceRain) {
        float film = clamp(surfaceWater, 0.0, 1.0);
        float reflected = pow(specAngle, mix(18.0, 54.0, film));
        vec3 skyReflection = vec3(0.62, 0.73, 0.86) * max(LightIntensity, 0.18);
        finalColor *= 1.0 - 0.26 * film;
        finalColor += skyReflection * film * (0.45 * reflected + 0.19 * fresnel);
    }

    fragColor = vec4(finalColor, texColor.a * clamp(MaterialAlpha, 0.0, 1.0));
    fragData1 = vec4(normal * 0.5 + 0.5, 1.0);
    fragData2 = vec4(0.0, 0.0, 0.0, 1.0);
    fragData3 = vec4(0.0, 0.0, 0.0, 1.0);
}
