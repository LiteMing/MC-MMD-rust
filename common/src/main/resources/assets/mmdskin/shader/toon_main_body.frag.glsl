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
uniform float RainWetness;
uniform bool MaterialNoRain;
uniform bool MaterialEmissive;
uniform bool HasRainMesh;
uniform bool HasRainReference;
uniform float RainDroplets;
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

vec3 waterSeed(vec2 cell) {
    vec3 seed = fract(vec3(cell.xyx) * vec3(0.163, 0.127, 0.119));
    seed += dot(seed, seed.yxz + 17.41);
    return fract((seed.xxy + seed.yzz) * seed.zyx);
}

float waterCell(vec2 anchor, vec2 flow, float falling, float rippleFacing, float chart) {
    vec2 grid = anchor * 0.98;
    float footprint = max(length(fwidth(grid)), 0.004);
    float detail = 1.0 - smoothstep(0.13, 0.39, footprint);
    vec2 cell = floor(grid) + vec2(13.0, 67.0) * chart;
    vec3 seed = waterSeed(cell);
    float rate = 0.75 + 0.25 * floor(4.0 * seed.z);
    float phase = RainPhase * rate + seed.y;
    float age = fract(phase);
    float cycle = mod(floor(phase), 128.0 * rate);
    vec3 event = waterSeed(cell + vec2(1.7, 3.1) * cycle);
    float eventMask = 1.0 - step(mix(0.08, 0.39, RainDroplets), event.x);
    float life = smoothstep(0.0, 0.16, age) * (1.0 - smoothstep(0.65, 1.0, age));

    vec2 down = flow * inversesqrt(max(dot(flow, flow), 1e-8));
    vec2 impact = fract(grid) - mix(vec2(0.36), vec2(0.64), event.yz);
    vec2 offset = impact - down * mix(-0.10, 0.22, age) * falling;
    float radius = mix(0.058, 0.112, seed.x);
    float bead = 1.0 - smoothstep(0.0, radius + min(0.045, footprint * 0.55), length(offset));
    float along = -dot(offset, down);
    float side = dot(offset, vec2(-down.y, down.x));
    side += 0.011 * sin(along * 38.0 + seed.x * 6.28) * smoothstep(0.0, 0.10, along);
    float tail = smoothstep(0.0, 0.025, along) * (1.0 - smoothstep(0.065, 0.31, along));
    tail *= 1.0 - smoothstep(0.009, 0.022 + min(0.025, footprint * 0.45), abs(side));
    float rippleRadius = mix(0.040, 0.22, age);
    float ripple = 1.0 - smoothstep(0.011, 0.033 + min(0.04, footprint * 0.6),
                                    abs(length(impact) - rippleRadius));
    ripple *= rippleFacing * (1.0 - smoothstep(0.25, 0.82, age)) * step(0.50, seed.x);
    // Keep the field continuous at chart cell boundaries during the entire slide.
    vec2 cellEdge = min(fract(grid), 1.0 - fract(grid));
    float interior = smoothstep(0.0, 0.055, min(cellEdge.x, cellEdge.y));
    return (bead * bead + tail * falling * 0.46 + ripple * 0.55) * eventMask * life * detail * interior;
}

vec3 waterReflection(vec3 normal, vec3 viewDir, vec3 halfDir, float film, float fresnel) {
    float facing = dot(normal, normalize(viewRainUp));
    float overhead = smoothstep(0.35, 0.92, facing);
    float sheen = 0.20 * pow(saturate(dot(normal, halfDir)), 25.0)
                + 0.115 * fresnel * fresnel + 0.044 * overhead;
    vec3 light = vec3(0.82, 0.90, 1.0) * mix(0.78, 1.0, saturate(LightIntensity));
    if (!HasRainReference || RainDroplets < 0.005) return light * sheen * film;

    vec3 dx = dFdx(viewPos);
    vec3 dy = dFdy(viewPos);
    vec3 ax = dFdx(rainAnchor);
    vec3 ay = dFdy(rainAnchor);
    vec3 perpendicularX = cross(dy, normal);
    vec3 perpendicularY = cross(normal, dx);
    float area = dot(dx, perpendicularX);
    float inverseArea = sign(area) / max(abs(area), 1e-10);
    vec3 down = -normalize(viewRainUp);
    // Project gravity onto the posed surface and express it in the bind-pose charts.
    vec3 flow = inverseArea * (ax * dot(perpendicularX, down) + ay * dot(perpendicularY, down));
    vec3 weight = abs(cross(ax, ay));
    weight /= max(max(weight.x, weight.y), max(weight.z, 1e-12));
    weight *= weight;
    weight *= weight;
    weight /= max(dot(weight, vec3(1.0)), 1e-8);
    float falling = 1.0 - smoothstep(0.37, 0.82, facing);
    float rippleFacing = smoothstep(0.35, 0.77, facing);
    float height = weight.x * waterCell(rainAnchor.zy, flow.zy, falling, rippleFacing, 1.0)
                 + weight.y * waterCell(rainAnchor.xz, flow.xz, falling, rippleFacing, 2.0)
                 + weight.z * waterCell(rainAnchor.xy, flow.xy, falling, rippleFacing, 3.0);
    float rainDistance = 1.0 - smoothstep(7.5, 12.0, length(viewPos));
    height *= RainDroplets * rainDistance * smoothstep(-0.34, 0.04, facing)
            * smoothstep(0.015, 0.64, film);
    vec3 gradient = inverseArea * (perpendicularX * dFdx(height) + perpendicularY * dFdy(height));
    vec3 bump = gradient * 0.016;
    bump *= min(1.0, 0.80 / max(length(bump), 1e-6));
    vec3 wetNormal = normalize(normal - bump);
    float glint = pow(saturate(dot(wetNormal, halfDir)), 36.0);
    float bounce = pow(1.0 - saturate(dot(wetNormal, viewDir)), 4.0);
    float edgeLight = max(0.0, dot(wetNormal - normal, halfDir)) * 0.18;
    float lowerRim = max(0.0, dot(wetNormal - normal, viewDir)) * 0.068;
    return light * (sheen * film + height * (0.18 + 0.64 * glint + 0.13 * bounce + edgeLight + lowerRim));
}

void main() {
    vec3 normal = normalize(viewNormal);
    if (!gl_FrontFacing) normal = -normal;
    vec3 viewDir = normalize(-viewPos);
    vec3 lightDir = normalize(viewLightDir);
    vec3 halfDir = normalize(lightDir + viewDir);
    float fresnel = 1.0 - saturate(dot(viewDir, normal));
    vec3 reflectedRain = vec3(0.0);
    float film = 0.0;
    if (RainWetness > 0.0 && FaceShading == 0 && !MaterialNoRain) {
        film = RainWetness * (HasRainMesh ? 0.84 + 0.16 * saturate(surfaceWater) : 0.92);
        // Evaluate screen derivatives before either alpha pass discards fragments.
        reflectedRain = waterReflection(normal, viewDir, halfDir, film, fresnel);
    }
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
    if (SphereMode != 0 && FaceShading == 0) {
        vec2 uv = SphereMode == 3 ? sphereUV : clamp(normal.xy * 0.5 + 0.5, vec2(0.001), vec2(0.999));
        vec4 sphere = texture(SphereSampler, uv);
        if (SphereMode == 2) {
            additiveSphere = sphere.rgb * sphere.a;
        } else {
            albedo *= mix(vec3(1.0), sphere.rgb, sphere.a);
        }
    }

    albedo *= 1.0 - 0.14 * film;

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

    float rim = pow(fresnel, max(RimPower, 1.0));
    if (FaceShading == 0) {
        finalColor += albedo * rim * RimIntensity * lightFactor * 0.22;
    }

    if (MaterialEmissive) finalColor = max(finalColor, albedo);
    finalColor += reflectedRain;

    fragColor = vec4(finalColor, TranslucentPass ? alpha : 1.0);
    fragData1 = vec4(normal * 0.5 + 0.5, 1.0);
    fragData2 = vec4(0.0, 0.0, 0.0, 1.0);
    fragData3 = vec4(0.0, 0.0, 0.0, 1.0);
}
