#version 330 core
#define MMD_CUTOUT_GRID

in vec2 texCoord0;
in vec3 viewNormal;
in vec3 viewPos;
in vec3 viewLightDir;
in vec3 faceLightDir;
in vec2 sphereUV;
in float surfaceWater;
in vec3 rainAnchor;
in vec3 viewRainUp;

uniform sampler2D Sampler0;
uniform sampler2D SphereSampler;
uniform sampler2D ToonSampler;
uniform float LightIntensity;
uniform bool EntityGlowing;
uniform vec3 EnvironmentUp;
uniform int ToonLevels;
uniform float ToonWidth;
uniform vec4 ToonStyleParams;
uniform vec2 FaceStyleParams;
uniform float RimPower;
uniform float RimIntensity;
uniform vec3 ShadowColor;
uniform float SpecularPower;
uniform float SpecularIntensity;
uniform float AlphaCutoff;
uniform int SphereMode;
uniform bool HasToon;
uniform float AutoToonWarmth;
uniform bool HasDiffuse;
uniform bool PupilParallax;
uniform int FaceShading;
uniform int MaterialPass; // 0 opaque, 1 translucent, 2 face decal with authored texture alpha
uniform float MaterialAlpha;
uniform vec3 BangsFade;
uniform bool PmxMaterial;
uniform vec3 MaterialDiffuse;
uniform vec3 MaterialAmbient;
uniform vec4 MaterialSpecular;
uniform vec3 CameraFadeParams;
uniform vec2 FaceBlendRange;
uniform vec4 NeckBlendBounds;
uniform vec3 FaceColorMatch;
uniform vec3 FaceEllipsoidCenter;
uniform vec3 FaceEllipsoidInvRadii;
uniform mat3 FaceNormalMatrix;

layout(location = 0) out vec4 fragColor;
layout(location = 1) out vec4 fragData1;
layout(location = 2) out vec4 fragData2;
layout(location = 3) out vec4 fragData3;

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
/* MMD_RAIN_CLEARCOAT */
/* MMD_TOON_RAMP */
/* MMD_PBR */
/* MMD_SURFACE_NOISE */
/* MMD_SURFACE_CANVAS */
/* MMD_SURFACE_CUTOUT */

void main() {
    vec3 normal = normalize(viewNormal);
    if (!gl_FrontFacing) normal = -normal;

    vec3 detailNormal;
    vec3 rmo = mmdReadRmo(texCoord0);
    vec3 viewDir = normalize(-viewPos);
    vec3 lightDir = normalize(viewLightDir);
    vec3 halfDir = normalize(lightDir + viewDir);
    float fresnel = 1.0 - saturate(dot(viewDir, normal));

    float faceWeight = FaceShading == 1 ? 1.0 : 0.0;
    if (FaceShading == 0 && HasRainReference && FaceBlendRange.x < FaceBlendRange.y) {
        float yWeight = smoothstep(FaceBlendRange.x, FaceBlendRange.y, rainAnchor.y);
        float xzWeight = 1.0;
        if (NeckBlendBounds.w > NeckBlendBounds.z) {
            float xzDist = length(rainAnchor.xz - NeckBlendBounds.xy);
            xzWeight = 1.0 - smoothstep(NeckBlendBounds.z, NeckBlendBounds.w, xzDist);
        }
        faceWeight = yWeight * xzWeight;
    }
    float effectiveFaceWeight = FaceShading == 2 ? 1.0 : faceWeight;

    // Fit smooth ellipsoid face normal (rotated by animated head bone) for artifact-free cel shading.
    vec3 shadingNormal = normal;
    if (HasRainReference && FaceEllipsoidInvRadii.x > 0.0 && effectiveFaceWeight > 0.0) {
        vec3 localFaceVec = (rainAnchor - FaceEllipsoidCenter) * FaceEllipsoidInvRadii;
        float localLenSq = dot(localFaceVec, localFaceVec);
        if (localLenSq > 1e-6) {
            vec3 smoothFace = FaceNormalMatrix * (localFaceVec * inversesqrt(localLenSq));
            float smoothLenSq = dot(smoothFace, smoothFace);
            if (smoothLenSq > 1e-6) {
                smoothFace *= inversesqrt(smoothLenSq);
                if (!gl_FrontFacing && dot(smoothFace, normal) < -0.25) smoothFace = -smoothFace;
                float smoothMix = clamp(FaceStyleParams.x, 0.0, 1.0) * effectiveFaceWeight;
                vec3 blendedNormal = mix(normal, smoothFace, smoothMix);
                float blendedLenSq = dot(blendedNormal, blendedNormal);
                if (blendedLenSq > 1e-6) shadingNormal = blendedNormal * inversesqrt(blendedLenSq);
            }
        }
    }
    vec3 baseNormal = normal;
    bool skinRamp = mmdSkinBody.w > 0.0 && FaceShading != 2 && mmdPbrMaps.y == 0;
    detailNormal = mmdMappedNormal(baseNormal, viewPos, texCoord0, skinRamp ? 1.0 : 1.22);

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

    // Estimate pixel footprint before alpha discard. Apply decal relief later, as usual.
    vec2 skinWidth = vec2(0.0);
    if (skinRamp) skinWidth = mmdSkinWidths(dot(detailNormal, lightDir) * 0.5 + 0.5,
                                           dot(shadingNormal, lightDir) * 0.5 + 0.5);

    vec4 texColor = HasDiffuse ? texture(Sampler0, diffuseUV) : vec4(1.0);
    float alpha = texColor.a * saturate(MaterialAlpha);
    if (alpha <= AlphaCutoff || (MaterialPass == 0 && alpha < 0.99) || (MaterialPass == 1 && alpha >= 0.99)) {
        discard;
    }

    if (HasRainReference) {
        if (mmdSurfaceCutout(rainAnchor, texColor.rgb)) discard;
    }
    vec3 albedo = texColor.rgb * (PmxMaterial ? MaterialDiffuse : vec3(1.0));
    mmdSampleGel(texCoord0, rainAnchor);
    albedo = mmdSurfaceCanvasColor(albedo, texCoord0, rainAnchor, FaceShading);
    // Raised strips and sunken wounds tilt the shading normals (no-op where no decal has relief).
    vec3 decalOffset = mmdDecalNormalOffset(normal, viewPos, rainAnchor);
    if (dot(decalOffset, decalOffset) > 0.0) {
        normal = normalize(normal + decalOffset);
        shadingNormal = normalize(shadingNormal + decalOffset);
        detailNormal = normalize(detailNormal + decalOffset);
    }
    vec4 emission = mmdReadEmission(diffuseUV, albedo);
    if (FaceShading == 0 && faceWeight > 0.0) {
        albedo *= mix(vec3(1.0), FaceColorMatch, faceWeight);
    }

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
    float bodyHalfLambert = dot(normal, lightDir) * 0.5 + 0.5;
    if (mmdPbrMaps.x != 0 && effectiveFaceWeight < 1.0)
        bodyHalfLambert = dot(detailNormal, lightDir) * 0.5 + 0.5;
    vec3 faceKey = normalize(faceLightDir);
    float faceHalfLambert = dot(shadingNormal, faceKey) * 0.5 + 0.5;

    float width = ToonWidth > 0.0 ? ToonWidth : mix(0.018, 0.052, saturate((float(ToonLevels) - 2.0) / 3.0));
    float bodyRamp = evaluateCelRamp(bodyHalfLambert, width, ToonStyleParams.x, ToonStyleParams.y);
    float faceRamp = evaluateCelRamp(faceHalfLambert, width * 1.05, ToonStyleParams.x, ToonStyleParams.y * 0.5);

    if (FaceShading == 1) faceRamp = mmdFaceShadow(faceRamp, texCoord0, FaceNormalMatrix, faceKey);
    vec3 bodyTone = mix(ShadowColor, vec3(1.0), bodyRamp);
    if (HasToon && FaceShading != 2 && faceWeight < 1.0) {
        bodyTone = mix(bodyTone, samplePmxToonRamp(ToonSampler, bodyHalfLambert, width, ToonStyleParams.w), ToonStyleParams.z);
    } else if (AutoToonWarmth >= 0.0) {
        bodyTone = mmdGeneratedToonTone(bodyHalfLambert, width, ToonStyleParams, ShadowColor, AutoToonWarmth);
    }

    vec3 warmSkinShadow = computeWarmSkinShadow(ShadowColor);
    float faceShadowDepth = clamp(FaceStyleParams.y > 0.0 ? FaceStyleParams.y : 0.85, 0.0, 1.0);
    vec3 faceTone = mix(mix(vec3(1.0), warmSkinShadow, faceShadowDepth), vec3(1.0), faceRamp);
    vec3 featureTone = mix(mix(vec3(1.0), warmSkinShadow, faceShadowDepth * 0.65), vec3(1.0), faceRamp);
    vec3 tone = FaceShading == 2 ? featureTone : mix(bodyTone, faceTone, faceWeight);

    // Align face floor ambient closely with body so face never looks self-lit in shadows or at night.
    float faceFloorLight = mix(0.24, 0.23, rain.wetFilm);
    float floorLight = FaceShading == 2 ? faceFloorLight : mix(0.22, faceFloorLight, faceWeight);
    float lightFactor = mix(floorLight, 1.0, pow(saturate(LightIntensity), 0.72));
    vec3 ambient = PmxMaterial && FaceShading != 2
            ? clamp(MaterialAmbient, 0.0, 1.0) * 0.11 * (1.0 - faceWeight) : vec3(0.0);
    vec3 litDiffuse = albedo * mix(tone, vec3(1.0), ambient);
    if (skinRamp) {
        float ignoredBand;
        float skinFaceH = dot(shadingNormal, lightDir) * 0.5 + 0.5;
        vec3 multiplier = mmdSkinResponse(bodyHalfLambert, skinFaceH, faceWeight, skinWidth, ignoredBand);
        litDiffuse = mmdSkinColor(albedo, multiplier);
    }
    vec3 finalColor = (litDiffuse + additiveSphere) * lightFactor;

    if (mmdPbrMaps.y != 0) {
        finalColor = mmdShadeMappedSurface(litDiffuse, albedo, detailNormal, viewDir, lightDir,
                EnvironmentUp, rmo) * lightFactor;
        // An authored additive sphere map supplies a reflection accent.
        finalColor = max(finalColor, additiveSphere * lightFactor);
    } else if (!skinRamp && mmdPbrMaps.x != 0) {
        float litMask = smoothstep(-0.05, 0.25, dot(normal, lightDir));
        float relief = (dot(detailNormal, lightDir) - dot(normal, lightDir)) * litMask;
        float bodyLight = clamp(1.0 + 0.50 * relief, 0.70, 1.16);
        float faceLight = 1.0 + 0.22 * (dot(detailNormal, lightDir) - dot(normal, lightDir));
        finalColor *= mix(bodyLight, faceLight, effectiveFaceWeight);
    }
    float specAngle = saturate(dot(detailNormal, halfDir));
    float specular = pow(specAngle, max(SpecularPower, 1.0));
    float specThreshold = mix(0.82, 0.96, clamp(SpecularPower / 96.0, 0.0, 1.0));
    float specBand = smoothstep(specThreshold - 0.02, specThreshold + 0.02, specular);
    float specMask = smoothstep(0.36, 0.72, bodyHalfLambert);
    if (mmdStyleMapMode == 2) {
        finalColor += mmdHairHighlight(albedo, detailNormal, viewDir, lightDir, viewPos, texCoord0) * lightFactor;
    } else if (!skinRamp && PmxMaterial && FaceShading != 2 && mmdPbrMaps.y == 0) {
        finalColor += MaterialSpecular.rgb * pow(specAngle, max(MaterialSpecular.a, 1.0))
                * specMask * lightFactor * (1.0 - faceWeight);
    } else if (!PmxMaterial && mmdPbrMaps.y == 0) {
        finalColor += vec3(1.0) * specBand * SpecularIntensity * specMask * 0.5;
    }

    float rim = pow(fresnel, max(RimPower, 1.0));
    float rimWeight = skinRamp || FaceShading == 2 || mmdPbrMaps.y != 0 ? 0.0 : 1.0 - faceWeight;
    finalColor += albedo * rim * RimIntensity * lightFactor * 0.22 * rimWeight;

    finalColor = max(finalColor, emission.rgb * emission.a);
    finalColor = finalColor * (1.0 - rain.dropLip)
            + rainClearcoat(rain, normal, viewDir, halfDir, fresnel, faceWeight, viewRainUp, LightIntensity);
    if (mmdGelCoverage > 0.0) finalColor += mmdGelClearcoat(detailNormal, viewDir, lightDir)
            * lightFactor * (1.0 - 0.55 * clamp(finalColor, 0.0, 1.0));
    finalColor = mix(finalColor, vec3(0.96, 0.98, 1.0), rain.snowMask * mix(0.56, 0.85, lightFactor));

    float cameraCoverage = cameraFadeCoverage(length(viewPos));
    if (cameraCoverage <= bayerThreshold(ivec2(gl_FragCoord.xy))) discard;

    if (EntityGlowing) {
        vec3 unlit = texColor.rgb * (PmxMaterial ? MaterialDiffuse : vec3(1.0));
        unlit = clamp(unlit, 0.0, 1.0);
        finalColor = max(0.94 * unlit / (0.76 + 0.24 * unlit), emission.rgb * emission.a);
    }
    finalColor = max(finalColor, mmdErosionEmission);
    // Keep original alpha classification and depth coverage. Only soften the visible
    // color over the face, tapering toward the roots in bind-pose head coordinates.
    float coverage = MaterialPass == 0 ? 1.0 : alpha;
    if (BangsFade.z > 0.0 && HasRainReference) {
        float height = (rainAnchor.y - BangsFade.x) * BangsFade.y;
        coverage *= 1.0 - BangsFade.z * (1.0 - smoothstep(0.0, 0.70, height));
    }
    fragColor = vec4(finalColor, coverage);
    fragData1 = vec4((mmdPbrMaps.x != 0 ? detailNormal : shadingNormal) * 0.5 + 0.5, 1.0);
    fragData2 = vec4(0.0, 0.0, 0.0, 1.0);
    fragData3 = EntityGlowing ? fragColor : vec4(0.0, 0.0, 0.0, 1.0);
}
