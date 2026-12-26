uniform bool mmdMaterialEnabled;
uniform bool mmdToonEnabled;
uniform int mmdFaceShading;
uniform vec2 mmdFaceBlendRange;
uniform vec4 mmdNeckBlendBounds;
uniform vec3 mmdFaceColorMatch;
uniform vec3 mmdFaceEllipsoidCenter;
uniform vec3 mmdFaceEllipsoidInvRadii;
uniform mat3 mmdFaceNormalMatrix;
uniform vec3 mmdDiffuse;
uniform bool mmdHasDiffuse;
uniform bool mmdSuppressPackNormal;
uniform float mmdMaterialAlpha;
uniform float mmdOutlineWidth;
uniform vec4 mmdEdgeColor;
uniform vec3 mmdCameraFade;
uniform float mmdToonWidth;
uniform vec4 mmdToonStyleParams;
uniform vec3 mmdFaceStyleParams;
uniform vec3 mmdShadowColor;
uniform vec3 mmdLightDirection;
uniform float mmdStatusLight;
uniform bool mmdEntityGlowing;
uniform sampler2D mmdToonSampler;
uniform bool mmdHasToon;
uniform float mmdAutoToonWarmth;
uniform vec3 mmdRainUp;

in vec3 mmdViewPosition;
in vec3 mmdViewNormal;
in vec4 mmdRainData;
in vec2 mmdMaterialUv;
vec3 mmdRmo = vec3(0.65, 0.0, 1.0);
vec3 mmdDetailOffset = vec3(0.0);
float mmdDetailRelief = 0.0;
vec3 mmdDetailNormal, mmdPbrLight, mmdEnvironmentUp;

vec3 mmdTint = vec3(1.0);
vec4 mmdEmission = vec4(0.0);
vec4 mmdStatusEmission = vec4(0.0);
vec3 mmdClearcoat = vec3(0.0);
float mmdSnowMask = 0.0;
vec3 mmdWetSlope = vec3(0.0);
float mmdWetFilm = 0.0;
float mmdWetDetail = 0.0;
float mmdFaceWeight = 0.0;
vec3 mmdResolvedShadingNormal = vec3(0.0, 0.0, 1.0);
vec3 mmdDecalSlope = vec3(0.0);
float mmdCelFactor = 1.0;
vec3 mmdSkinMultiplier = vec3(1.0);

/* MMD_RAIN_SURFACE */
/* MMD_RAIN_CLEARCOAT */
/* MMD_TOON_RAMP */
/* MMD_PBR */
/* MMD_SURFACE_NOISE */
/* MMD_SURFACE_CANVAS */
/* MMD_SURFACE_CUTOUT */

float mmdBayerThreshold(ivec2 pixel) {
    const float bayer[16] = float[16](
        0.0625, 0.5625, 0.1875, 0.6875,
        0.8125, 0.3125, 0.9375, 0.4375,
        0.2500, 0.7500, 0.1250, 0.6250,
        1.0000, 0.5000, 0.8750, 0.3750
    );
    return bayer[(pixel.y & 3) * 4 + (pixel.x & 3)];
}

void mmdTestCameraFade() {
    float coverage = mmdCameraFade.z;
    if (mmdCameraFade.x > mmdCameraFade.y) {
        coverage = min(coverage, smoothstep(mmdCameraFade.y, mmdCameraFade.x, length(mmdViewPosition)));
    }
    if (coverage < 0.999 && coverage <= mmdBayerThreshold(ivec2(gl_FragCoord.xy))) discard;
}

void mmdEvaluateSurface(vec3 packLight, vec3 packUp) {
    vec3 normal = normalize(mmdViewNormal);
    if (!gl_FrontFacing) normal = -normal;
    vec3 viewDir = normalize(-mmdViewPosition);
    vec3 lightDir = normalize(mmdLightDirection);
    vec3 halfDir = normalize(lightDir + viewDir);
    float fresnel = 1.0 - rainSaturate(dot(viewDir, normal));

    float faceWeight = mmdFaceShading == 1 ? 1.0 : 0.0;
    if (mmdFaceShading == 0 && HasRainReference && mmdFaceBlendRange.x < mmdFaceBlendRange.y) {
        float yWeight = smoothstep(mmdFaceBlendRange.x, mmdFaceBlendRange.y, mmdRainData.y);
        float xzWeight = 1.0;
        if (mmdNeckBlendBounds.w > mmdNeckBlendBounds.z) {
            float xzDist = length(mmdRainData.xz - mmdNeckBlendBounds.xy);
            xzWeight = 1.0 - smoothstep(mmdNeckBlendBounds.z, mmdNeckBlendBounds.w, xzDist);
        }
        faceWeight = yWeight * xzWeight;
    }
    mmdFaceWeight = mmdFaceShading == 2 ? 1.0 : faceWeight;

    // Fit smooth ellipsoid face normal (rotated by animated head bone) to remove jagged polygon shadows.
    vec3 shadingNormal = normal;
    if (HasRainReference && mmdFaceEllipsoidInvRadii.x > 0.0 && mmdFaceWeight > 0.0) {
        vec3 localFaceVec = (mmdRainData.xyz - mmdFaceEllipsoidCenter) * mmdFaceEllipsoidInvRadii;
        float localLenSq = dot(localFaceVec, localFaceVec);
        if (localLenSq > 1e-6) {
            vec3 smoothFace = mmdFaceNormalMatrix * (localFaceVec * inversesqrt(localLenSq));
            float smoothLenSq = dot(smoothFace, smoothFace);
            if (smoothLenSq > 1e-6) {
                smoothFace *= inversesqrt(smoothLenSq);
                if (!gl_FrontFacing && dot(smoothFace, normal) < -0.25) smoothFace = -smoothFace;
                float smoothMix = clamp(mmdFaceStyleParams.x, 0.0, 1.0) * mmdFaceWeight;
                vec3 blendedNormal = mix(normal, smoothFace, smoothMix);
                float blendedLenSq = dot(blendedNormal, blendedNormal);
                if (blendedLenSq > 1e-6) shadingNormal = blendedNormal * inversesqrt(blendedLenSq);
            }
        }
    }
    vec3 mmdBaseNormal = normal;
    mmdResolvedShadingNormal = shadingNormal;

    // Drive both body and face from the same scene light direction so lighting stays cohesive.
    vec3 sceneLightDir = dot(packLight, packLight) > 0.001 ? normalize(packLight) : lightDir;
    mmdRmo = mmdReadRmo(mmdMaterialUv);
    bool skinRamp = mmdToonEnabled && mmdSkinBody.w > 0.0 && mmdFaceShading != 2 && mmdPbrMaps.y == 0;
    mmdDetailNormal = mmdMappedNormal(mmdBaseNormal, mmdViewPosition, mmdMaterialUv, skinRamp ? 1.0 : 1.22);
    mmdDetailOffset = mmdDetailNormal - normal;
    mmdPbrLight = sceneLightDir;
    if (HasRainReference) mmdSampleGel(mmdMaterialUv, mmdRainData.xyz);
    mmdEnvironmentUp = packUp;
    vec3 horizontalLight = packLight - packUp * dot(packLight, packUp);

    float bodyHalfLambert = dot(normal, sceneLightDir) * 0.5 + 0.5;
    vec3 horizontalBodyNormal = normal - packUp * dot(normal, packUp);
    if (mmdPbrMaps.x != 0 && mmdFaceWeight < 1.0) {
        float litMask = smoothstep(-0.05, 0.25, dot(normal, sceneLightDir));
        mmdDetailRelief = dot(mmdDetailOffset, sceneLightDir) * litMask;
        bodyHalfLambert = dot(mmdDetailNormal, sceneLightDir) * 0.5 + 0.5;
        horizontalBodyNormal = mmdDetailNormal - packUp * dot(mmdDetailNormal, packUp);
    }
    float bodyHorizStrength = length(horizontalLight) * length(horizontalBodyNormal);
    float bodyFacing = dot(horizontalLight, horizontalBodyNormal) / max(bodyHorizStrength, 0.001);
    float bodyLambert = mix(bodyHalfLambert, bodyFacing * 0.5 + 0.5,
                            smoothstep(0.10, 0.42, bodyHorizStrength));

    float faceHalfLambert = dot(shadingNormal, sceneLightDir) * 0.5 + 0.5;
    vec3 horizontalFaceNormal = shadingNormal - packUp * dot(shadingNormal, packUp);
    float faceHorizStrength = length(horizontalLight) * length(horizontalFaceNormal);
    float faceFacing = dot(horizontalLight, horizontalFaceNormal) / max(faceHorizStrength, 0.001);
    float faceLambert = mix(faceHalfLambert, faceFacing * 0.5 + 0.5,
                            0.72 * smoothstep(0.08, 0.36, faceHorizStrength));

    float bodyRamp = evaluateCelRamp(bodyLambert, mmdToonWidth, mmdToonStyleParams.x, mmdToonStyleParams.y);
    float faceRamp = evaluateCelRamp(faceLambert, mmdToonWidth * 1.05, mmdToonStyleParams.x, mmdToonStyleParams.y * 0.5);
    if (mmdToonEnabled && mmdFaceShading == 1)
        faceRamp = mmdFaceShadow(faceRamp, mmdMaterialUv, mmdFaceNormalMatrix, sceneLightDir);
    mmdCelFactor = mmdFaceShading == 2 ? faceRamp : mix(bodyRamp, faceRamp, faceWeight);

    vec3 bodyTone = mmdToonEnabled ? mix(mmdShadowColor, vec3(1.0), bodyRamp) : vec3(1.0);
    if (mmdToonEnabled && mmdHasToon && mmdFaceShading == 0 && faceWeight < 1.0) {
        bodyTone = mix(bodyTone,
                samplePmxToonRamp(mmdToonSampler, bodyLambert, mmdToonWidth, mmdToonStyleParams.w),
                mmdToonStyleParams.z);
    } else if (mmdToonEnabled && mmdAutoToonWarmth >= 0.0) {
        bodyTone = mmdGeneratedToonTone(bodyLambert, mmdToonWidth, mmdToonStyleParams, mmdShadowColor, mmdAutoToonWarmth);
    }

    vec3 warmSkinShadow = computeWarmSkinShadow(mmdShadowColor);
    float faceShadowDepth = clamp(mmdFaceStyleParams.y, 0.0, 1.0);
    vec3 faceTone = mix(mix(vec3(1.0), warmSkinShadow, faceShadowDepth), vec3(1.0), faceRamp);
    vec3 featureTone = mix(mix(vec3(1.0), warmSkinShadow, faceShadowDepth * 0.65), vec3(1.0), faceRamp);
    vec3 tone = !mmdToonEnabled ? vec3(1.0)
            : (mmdFaceShading == 2 ? featureTone : mix(bodyTone, faceTone, faceWeight));

    if (skinRamp) {
        mmdSkinMultiplier = mmdSkinResponse(bodyHalfLambert, faceHalfLambert, faceWeight,
                mmdSkinWidths(bodyHalfLambert, faceHalfLambert), mmdCelFactor);
        tone = vec3(1.0);
    }

    RainSurfaceState rain = evaluateRainSurface(normal, mmdViewPosition, mmdRainData.xyz, mmdRainUp,
            mmdRainData.w, mmdFaceShading, faceWeight);
    vec3 neckColorMatch = mmdFaceShading == 0 ? mix(vec3(1.0), mmdFaceColorMatch, faceWeight) : vec3(1.0);
    mmdTint = mmdDiffuse * neckColorMatch * tone * (1.0 - rain.albedoDarken) * (1.0 - rain.dropLip);
    if (mmdPackReadsRmo && mmdPbrMaps.y != 0) mmdTint *= mix(0.64, 1.0, mmdRmo.z);
    mmdClearcoat = mmdDeferredPackedMaterial
            ? vec3(0.0)
            : rainClearcoat(rain, normal, viewDir, halfDir, fresnel, faceWeight, mmdRainUp, 1.0);
    mmdSnowMask = rain.snowMask * 0.85;
    mmdWetSlope = rain.normalOffset;
    mmdWetFilm = rain.wetFilm;
    mmdWetDetail = clamp(rain.beadMask + rain.trailMask + rain.splashMask, 0.0, 1.0);
}

vec3 mmdShadingNormal(vec3 original) {
    if (!mmdMaterialEnabled || mmdOutlineWidth > 0.0) return original;
    vec3 base = mmdFaceWeight <= 0.001 ? original : mmdResolvedShadingNormal;
    return dot(mmdDecalSlope, mmdDecalSlope) > 0.0 ? normalize(base + mmdDecalSlope) : base;
}

float mmdDirectionalLightFactor() {
    if (mmdOutlineWidth > 0.0) return 0.58;
    return mix(mmdFaceStyleParams.z, 0.76, clamp(mmdCelFactor, 0.0, 1.0));
}

vec3 mmdWetNormal(vec3 normal) {
    return mmdWetNormalInSpace(normal, mat3(1.0));
}

vec3 mmdWetNormalInSpace(vec3 normal, mat3 viewToScene) {
    if (!mmdMaterialEnabled || mmdOutlineWidth > 0.0) return normal;
    // The pack may already have sampled the diffuse texture's sibling _n.
    // A resolved model normal replaces that sample before weather is layered on.
    if (mmdPbrMaps.x != 0 || mmdSuppressPackNormal)
        normal = normalize(viewToScene * normalize(mmdResolvedShadingNormal + mmdDetailOffset));
    if (dot(mmdDecalSlope, mmdDecalSlope) > 0.0) normal = normalize(normalize(normal) + viewToScene * mmdDecalSlope);
    if (mmdWetDetail <= 0.001) return normal;
    float lengthSquared = dot(normal, normal);
    if (lengthSquared < 1e-10) return normal;
    normal *= inversesqrt(lengthSquared);
    vec3 offset = viewToScene * mmdWetSlope;
    vec3 slope = offset - normal * dot(normal, offset);
    return normalize(normal + slope);
}

float mmdWetSmoothness(float original) {
    if (!mmdMaterialEnabled) return original;
    if (mmdOutlineWidth > 0.0) return 0.0;
    float base = mmdPbrMaps.y != 0 ? 1.0 - mmdRmo.x : clamp(original, 0.0, 1.0);
    float target = mmdDeferredPackedMaterial ? 0.90 : 0.84;
    float filmWeight = mmdDeferredPackedMaterial ? 0.30 : 0.15;
    float amount = clamp(filmWeight * mmdWetFilm + 0.65 * mmdWetDetail, 0.0, 1.0);
    if (mmdGelCoverage > 0.0) {
        base = mix(base, max(base, 0.92), mmdGelCoverage);
    }
    return clamp(mix(base, max(base, target), amount), 0.0, 1.0);
}

float mmdWetHighlight(float original) {
    if (!mmdMaterialEnabled) return original;
    if (mmdOutlineWidth > 0.0) return 0.0;
    float materialHighlight = mmdPbrMaps.y != 0 ? mix(0.04, 1.0, mmdRmo.y) : original;
    return max(materialHighlight, max(0.20 * mmdWetDetail, 0.32 * mmdGelCoverage));
}

float mmdMetalness(float original) {
    return mmdMaterialEnabled && mmdOutlineWidth <= 0.0 && mmdPbrMaps.y != 0 ? mmdRmo.y : original;
}

float mmdPackedReflectance(float original) {
    if (!mmdMaterialEnabled || mmdOutlineWidth > 0.0 || mmdPbrMaps.y == 0) return original;
    // LabPBR's top byte denotes a metal tinted by its albedo. Reserved metal IDs
    // in between are discrete materials, not a continuous metalness scale.
    return mmdRmo.y >= 0.5 ? 1.0 : 0.04;
}

bool mmdUsesToonLighting() {
    return mmdMaterialEnabled && mmdToonEnabled;
}

bool mmdDrawingOutline() {
    return mmdMaterialEnabled && mmdOutlineWidth > 0.0;
}

float mmdBlendDiffuse(float original, float modelValue, float bodyWeight) {
    if (!mmdMaterialEnabled) return original;
    if (mmdDrawingOutline()) return modelValue;
    if (!mmdToonEnabled) return original;
    return mix(original, modelValue, mix(bodyWeight, min(1.0, bodyWeight + 0.15), mmdFaceWeight));
}

vec3 mmdPreserveFaceFeatureLighting(vec3 litColor, vec3 baseColor, vec2 lightmap) {
    if (!mmdMaterialEnabled || !mmdToonEnabled || mmdFaceShading != 2 || mmdDrawingOutline()) return litColor;
    float minimumLight = mix(0.14, 0.34, clamp(lightmap.y, 0.0, 1.0));
    return max(litColor, baseColor * minimumLight);
}

vec3 mmdSmoothNormal(vec3 original, mat3 viewToScene) {
    if (!mmdMaterialEnabled) return original;
    vec3 sourceNormal = mmdFaceWeight > 0.001 ? mmdResolvedShadingNormal : mmdViewNormal;
    vec3 normal = viewToScene * sourceNormal;
    float lengthSquared = dot(normal, normal);
    if (lengthSquared < 1e-10) return original;
    float signFlip = mmdFaceWeight > 0.001 ? 1.0 : (gl_FrontFacing ? 1.0 : -1.0);
    return normal * inversesqrt(lengthSquared) * signFlip;
}

mat3 mmdSmoothBasis(mat3 original, mat3 viewToScene, vec2 uv) {
    if (!mmdMaterialEnabled) return original;
    vec3 normal = mmdSmoothNormal(original[2], viewToScene);
    vec3 dx = viewToScene * dFdx(mmdViewPosition);
    vec3 dy = viewToScene * dFdy(mmdViewPosition);
    vec2 ux = dFdx(uv), uy = dFdy(uv);
    float determinant = ux.x * uy.y - ux.y * uy.x;
    vec3 t = (dx * uy.y - dy * ux.y) * sign(determinant);
    vec3 b = (dy * ux.x - dx * uy.x) * sign(determinant);
    t -= normal * dot(normal, t);
    float lengthSquared = dot(t, t);
    if (abs(determinant) < 1e-12 || lengthSquared < 1e-18) {
        vec3 axis = abs(normal.y) > 0.95 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
        t = normalize(cross(axis, normal));
        return mat3(t, cross(normal, t), normal);
    }
    t *= inversesqrt(lengthSquared);
    float handedness = dot(cross(normal, t), b) < 0.0 ? -1.0 : 1.0;
    return mat3(t, cross(normal, t) * handedness, normal);
}

void mmdTestPackedAlpha(float alpha) {
    if (!mmdMaterialEnabled) return;
    if (alpha < 0.99 && alpha <= mmdBayerThreshold(ivec2(gl_FragCoord.xy))) discard;
}

vec4 mmdApplyMaterial(vec4 color) {
    if (!mmdMaterialEnabled) return color;
    if (mmdOutlineWidth > 0.0) {
        if (mmdHasDiffuse && color.a < 0.5) discard;
        vec4 edge = clamp(mmdEdgeColor, 0.0, 1.0);
        if (HasRainReference && mmdSurfaceCutout(mmdRainData.xyz, edge.rgb)) discard;
        return edge;
    }
    if (!mmdHasDiffuse) color = vec4(1.0);
    color.a = clamp(color.a * mmdMaterialAlpha, 0.0, 1.0);
    if (mmdFaceShading == 1 && color.a < 0.99) {
        float transition = max(fwidth(color.a) * 1.5, 0.08);
        float coverage = smoothstep(0.99 - transition, 0.99, color.a);
        if (coverage <= 0.001) discard;
        color.a = coverage;
    }
    if (HasRainReference) {
        if (mmdSurfaceCutout(mmdRainData.xyz, color.rgb)) discard;
    }
    if (HasRainReference) color.rgb = mmdSurfaceCanvasColor(color.rgb, mmdMaterialUv, mmdRainData.xyz, mmdFaceShading);
    // Decal relief for the normals the pack lights with (mmdShadingNormal, mmdWetNormal); the Toon ramp above is unbumped.
    if (HasRainReference) mmdDecalSlope = mmdDecalNormalOffset(normalize(mmdViewNormal), mmdViewPosition, mmdRainData.xyz);
    mmdEmission = mmdReadEmission(mmdMaterialUv, color.rgb * mmdDiffuse);
    if (mmdEntityGlowing) {
        vec3 albedo = clamp(color.rgb * mmdDiffuse, 0.0, 1.0);
        vec3 unlit = 0.94 * albedo / (0.76 + 0.24 * albedo);
        mmdStatusEmission = vec4(unlit, 1.55);
        color.rgb = mmdEmissionFloor(unlit);
        return color;
    }
    vec3 base = clamp(color.rgb * mmdTint, 0.0, 1.0);
    bool skinRamp = mmdToonEnabled && mmdSkinBody.w > 0.0 && mmdFaceShading != 2 && mmdPbrMaps.y == 0;
    if (skinRamp) base = mmdSkinColor(base, mmdSkinMultiplier);
    if (!mmdPackReadsRmo && !mmdDeferredPackedMaterial && mmdPbrMaps.y != 0) {
        vec3 viewDir = normalize(-mmdViewPosition);
        vec3 albedo = color.rgb * mmdDiffuse;
        base = mmdShadeMappedSurface(base, albedo, mmdDetailNormal, viewDir, mmdPbrLight, mmdEnvironmentUp, mmdRmo);
    } else if (!skinRamp && mmdPbrMaps.y == 0 && mmdPbrMaps.x != 0
            && (!mmdPackReadsNormal || (mmdToonEnabled && !mmdDeferredPackedMaterial))) {
        float bodyLight = clamp(1.0 + 0.50 * mmdDetailRelief, 0.70, 1.16);
        float faceLight = mmdPackReadsNormal ? 1.0 : 1.0 + 0.22 * dot(mmdDetailOffset, mmdPbrLight);
        base *= mix(bodyLight, faceLight, mmdFaceWeight);
    }
    if (mmdToonEnabled && mmdStyleMapMode == 2)
        base += mmdHairHighlight(color.rgb * mmdDiffuse, mmdDetailNormal, normalize(-mmdViewPosition),
                mmdPbrLight, mmdViewPosition, mmdMaterialUv);
    vec3 shaded = base;
    if (!mmdDeferredPackedMaterial) {
        // Forward paths add direct rain clearcoat here; deferred G-buffer paths (e.g. Photon) drive
        // wet specular via normal + smoothness so highlights are not shadow-modulated in albedo.
        vec3 clearcoat = max(mmdClearcoat, vec3(0.0));
        if (mmdGelCoverage > 0.0) clearcoat += mmdGelClearcoat(normalize(mmdDetailNormal + mmdDecalSlope),
                normalize(-mmdViewPosition), mmdPbrLight);
        shaded = clamp(base + clearcoat * (1.0 - 0.55 * base), 0.0, 1.0);
    }
    color.rgb = clamp(mix(shaded, vec3(0.96, 0.98, 1.0), clamp(mmdSnowMask, 0.0, 1.0)), 0.0, 1.0);
    // Per-draw status lighting uses the shaded model color, including its Toon ramp.
    float erosionGlow = max(mmdErosionEmission.r, max(mmdErosionEmission.g, mmdErosionEmission.b));
    mmdStatusEmission = vec4(max(color.rgb * (0.72 * mmdStatusLight), mmdErosionEmission), erosionGlow);
    color.rgb = mmdEmissionFloor(color.rgb);
    return color;
}

float mmdEmissionStrength() {
    return max(mmdEmission.a, mmdStatusEmission.a);
}

vec3 mmdEmissionFloor(vec3 lit) {
    if (mmdEmission.a > 0.0) lit = max(lit, mmdEmission.rgb * mmdEmission.a);
    return max(lit, mmdStatusEmission.rgb);
}

void mmdEvaluateMaterial(vec3 packLight, vec3 packUp) {
    if (!mmdMaterialEnabled) return;
    if (mmdOutlineWidth <= 0.0) mmdEvaluateSurface(packLight, packUp);
}

void mmdApplyCameraFade() {
    if (!mmdMaterialEnabled) return;
    mmdTestCameraFade();
}

vec4 mmdSample(sampler2D diffuse, vec2 uv) { return mmdApplyMaterial(texture(diffuse, uv)); }
vec4 mmdSample(sampler2D diffuse, vec2 uv, float bias) { return mmdApplyMaterial(texture(diffuse, uv, bias)); }
vec4 mmdSampleLod(sampler2D diffuse, vec2 uv, float lod) { return mmdApplyMaterial(textureLod(diffuse, uv, lod)); }
vec4 mmdSampleGrad(sampler2D diffuse, vec2 uv, vec2 dx, vec2 dy) { return mmdApplyMaterial(textureGrad(diffuse, uv, dx, dy)); }
