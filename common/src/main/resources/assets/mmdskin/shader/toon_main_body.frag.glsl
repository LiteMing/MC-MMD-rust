#version 330 core

in vec2 texCoord0;
in vec3 viewNormal;
in vec3 viewPos;
in vec3 viewLightDir;
in vec2 sphereUV;
in float surfaceWater;
in vec3 rainAnchor;
in vec3 viewRainUp;

uniform sampler2D Sampler0;
uniform sampler2D SphereSampler;
uniform sampler2D ToonSampler;
uniform int SphereMode;
uniform bool HasToon;
uniform bool HasDiffuse;
uniform bool PupilParallax;
uniform bool MaterialEmissive;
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


uniform vec3 CameraFadeParams;
uniform vec2 FaceBlendRange;

const float BAYER4[16] = float[16](
     0.0,  8.0,  2.0, 10.0,
    12.0,  4.0, 14.0,  6.0,
     3.0, 11.0,  1.0,  9.0,
    15.0,  7.0, 13.0,  5.0
);

float bayerThreshold(ivec2 pixel) {
    ivec2 cell = pixel & ivec2(3);
    return (BAYER4[cell.y * 4 + cell.x] + 0.5) / 16.0;
}

float cameraFadeCoverage(float distanceToCamera) {
    float coverage = clamp(CameraFadeParams.z, 0.0, 1.0);
    if (CameraFadeParams.x > CameraFadeParams.y) {
        coverage = min(coverage, smoothstep(CameraFadeParams.y, CameraFadeParams.x, distanceToCamera));
    }
    return coverage;
}
float saturate(float value) {
    return clamp(value, 0.0, 1.0);
}

/* MMD_RAIN_SURFACE */

vec3 rainClearcoat(RainSurfaceState rain, vec3 normal, vec3 viewDir, vec3 halfDir,
                   float fresnel, float faceWeight) {
    if (rain.wetFilm <= 0.0) return vec3(0.0);
    vec3 up = normalize(viewRainUp);
    float overhead = smoothstep(0.35, 0.92, dot(normal, up));
    float bodySheen = 0.11 * pow(saturate(dot(normal, halfDir)), 52.0)
            + 0.055 * fresnel * fresnel + 0.016 * overhead;
    float faceSheen = 0.06 * pow(saturate(dot(normal, halfDir)), 42.0)
            + 0.035 * fresnel * fresnel + 0.010 * overhead;
    float sheen = mix(bodySheen, faceSheen, faceWeight);
    vec3 light = vec3(0.90, 0.94, 1.0) * mix(0.78, 1.0, saturate(LightIntensity));
    if (rain.beadMask + rain.trailMask + rain.splashMask <= 0.0) return light * sheen * rain.wetFilm;

    vec3 wetNormal = normalize(normal + rain.normalOffset);
    vec3 reflected = reflect(-viewDir, wetNormal);
    float sky = smoothstep(-0.26, 0.64, dot(reflected, up));
    float smoothSky = smoothstep(-0.26, 0.64, dot(reflect(-viewDir, normal), up));
    float skyArc = saturate((sky - smoothSky) * 1.8);
    float waterFresnel = 0.02 + 0.98 * pow(1.0 - saturate(dot(wetNormal, viewDir)), 5.0);
    vec3 skyColor = mix(vec3(0.23, 0.25, 0.27), vec3(0.80, 0.93, 1.0), sky);
    float specAngle = saturate(dot(wetNormal, halfDir));
    float pinGlint = pow(specAngle, 108.0);
    float filmGlint = pow(specAngle, 72.0);
    float edge = saturate(dot(wetNormal - normal, halfDir) * 2.0);
    float beads = rain.beadMask * mix(1.0, 0.58, faceWeight);
    float lens = saturate(beads + 0.18 * rain.splashMask);
    float flash = beads * (0.92 * pinGlint + 0.16 * edge);
    float runnel = rain.trailMask * (0.52 * filmGlint + 0.14 * edge + 0.22 * skyArc + 0.006 * sky);
    float splash = rain.splashMask * (0.32 * filmGlint + 0.15 * edge);
    float skyReflection = lens * (0.39 * skyArc + 0.32 * waterFresnel * sky);
    skyReflection += 0.09 * faceWeight * rain.beadMask * sky;
    return light * (sheen * rain.wetFilm + flash + runnel + splash) + skyColor * skyReflection;
}

void main() {
    vec3 normal = normalize(viewNormal);
    if (!gl_FrontFacing) normal = -normal;
    vec3 viewDir = normalize(-viewPos);
    vec3 lightDir = normalize(viewLightDir);
    vec3 halfDir = normalize(lightDir + viewDir);
    float fresnel = 1.0 - saturate(dot(viewDir, normal));
    float faceWeight = FaceShading == 1 ? 1.0 : 0.0;
    if (FaceShading == 0 && HasRainReference && FaceBlendRange.x < FaceBlendRange.y) {
        faceWeight = smoothstep(FaceBlendRange.x, FaceBlendRange.y, rainAnchor.y);
    }
    // Chart derivatives are evaluated before either alpha pass discards fragments.
    RainSurfaceState rain = evaluateRainSurface(normal, viewPos, rainAnchor, viewRainUp,
            surfaceWater, FaceShading, faceWeight);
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

    vec3 additiveSphere = vec3(0.0);
    if (SphereMode != 0 && FaceShading != 2 && faceWeight < 1.0) {
        vec2 uv = SphereMode == 3 ? sphereUV : clamp(normal.xy * 0.5 + 0.5, vec2(0.001), vec2(0.999));
        vec4 sphere = texture(SphereSampler, uv);
        float sphereWeight = 1.0 - faceWeight;
        if (SphereMode == 2) {
            additiveSphere = sphere.rgb * sphere.a * sphereWeight;
        } else {
            albedo *= mix(vec3(1.0), sphere.rgb, sphere.a * sphereWeight);
        }
    }

    albedo *= 1.0 - rain.albedoDarken;

    float NdotL = dot(normal, lightDir);
    float halfLambert = NdotL * 0.5 + 0.5;

    float width = mix(0.14, 0.23, saturate((float(ToonLevels) - 2.0) / 3.0));
    float toonRamp = smoothstep(0.50 - width, 0.50 + width, halfLambert);
    vec3 bodyTone = mix(ShadowColor, vec3(1.0), toonRamp);
    if (HasToon && FaceShading != 2 && faceWeight < 1.0) {
        float height = float(textureSize(ToonSampler, 0).y);
        float texel = 0.5 / height;
        float y = mix(texel, 1.0 - texel, saturate(halfLambert));
        vec3 ramp = textureLod(ToonSampler, vec2(0.5, y), 0.0).rgb * 0.4;
        ramp += textureLod(ToonSampler, vec2(0.5, max(texel, y - width * 0.40)), 0.0).rgb * 0.3;
        ramp += textureLod(ToonSampler, vec2(0.5, min(1.0 - texel, y + width * 0.40)), 0.0).rgb * 0.3;
        bodyTone = mix(bodyTone, ramp, 0.72);
    }

    float faceShadow = 1.0 - smoothstep(0.14, 0.85, halfLambert);
    vec3 faceTone = mix(vec3(1.0), vec3(0.94, 0.84, 0.87), faceShadow * 0.30);
    vec3 featureTone = mix(vec3(1.0), vec3(0.94, 0.84, 0.87), faceShadow * 0.12);
    vec3 tone = FaceShading == 2 ? featureTone : mix(bodyTone, faceTone, faceWeight);

    float faceFloorLight = mix(0.38, 0.36, rain.wetFilm);
    float floorLight = FaceShading == 2 ? faceFloorLight : mix(0.22, faceFloorLight, faceWeight);
    float lightFactor = mix(floorLight, 1.0, pow(saturate(LightIntensity), 0.72));
    vec3 ambient = PmxMaterial && FaceShading != 2
            ? clamp(MaterialAmbient, 0.0, 1.0) * 0.11 * (1.0 - faceWeight) : vec3(0.0);
    vec3 finalColor = (albedo * mix(tone, vec3(1.0), ambient) + additiveSphere) * lightFactor;

    float specAngle = saturate(dot(normal, halfDir));
    float specular = pow(specAngle, max(SpecularPower, 1.0));
    float specThreshold = mix(0.82, 0.96, clamp(SpecularPower / 96.0, 0.0, 1.0));
    float specBand = smoothstep(specThreshold - 0.02, specThreshold + 0.02, specular);
    float specMask = smoothstep(0.36, 0.72, halfLambert);
    if (PmxMaterial && FaceShading != 2) {
        finalColor += MaterialSpecular.rgb * pow(specAngle, max(MaterialSpecular.a, 1.0))
                * specMask * lightFactor * (1.0 - faceWeight);
    } else if (!PmxMaterial) {
        finalColor += vec3(1.0) * specBand * SpecularIntensity * specMask * 0.5;
    }

    float rim = pow(fresnel, max(RimPower, 1.0));
    float rimWeight = FaceShading == 2 ? 0.0 : 1.0 - faceWeight;
    finalColor += albedo * rim * RimIntensity * lightFactor * 0.22 * rimWeight;

    if (MaterialEmissive) finalColor = max(finalColor, albedo);
    finalColor = finalColor * (1.0 - rain.dropLip)
            + rainClearcoat(rain, normal, viewDir, halfDir, fresnel, faceWeight);

    float cameraCoverage = cameraFadeCoverage(length(viewPos));
    if (cameraCoverage <= bayerThreshold(ivec2(gl_FragCoord.xy))) discard;

    fragColor = vec4(finalColor, TranslucentPass ? alpha : 1.0);
    fragData1 = vec4(normal * 0.5 + 0.5, 1.0);
    fragData2 = vec4(0.0, 0.0, 0.0, 1.0);
    fragData3 = vec4(0.0, 0.0, 0.0, 1.0);
}
