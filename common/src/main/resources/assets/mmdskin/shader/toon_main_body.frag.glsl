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
uniform vec2 RainDropSettings;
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

// A smooth height profile broadens by at most a fraction of a pixel.
float waterDome(float radius, float distance, float footprint) {
    float profile = 1.0 - smoothstep(0.0, radius + min(0.45 * radius, 0.5 * footprint), distance);
    return profile * profile;
}

float cellInterior(vec2 local) {
    vec2 edge = 0.5 - abs(local);
    return smoothstep(0.0, 0.065, min(edge.x, edge.y));
}

float waterPulse(float age, float rise, float fade) {
    return smoothstep(0.0, rise, age) * (1.0 - smoothstep(fade, 1.0, age));
}

const float TAU = 6.2831853;

float dropProbability(float probability, float cluster) {
    return saturate(probability * cluster * RainDropSettings.y);
}

float microBead(vec2 warped, vec2 chartId, float chartFootprint, float cluster) {
    bool facialSkin = FaceShading == 1;
    float gridScale = facialSkin ? 1.95 : 2.40;
    vec2 grid = warped * gridScale;
    float footprint = chartFootprint * gridScale;
    vec2 local = fract(grid) - 0.5;
    vec3 seed = waterSeed(floor(grid) + chartId);
    float age = fract(RainPhase * 0.125 + seed.z);
    float probability = mix(0.25, 0.67, RainDroplets) * (facialSkin ? 0.52 : 1.0);
    float density = step(seed.x, dropProbability(probability, cluster));
    vec2 center = vec2(seed.y, seed.z) * 0.52 - 0.26;
    float radius = mix(0.065, 0.128, seed.x) * RainDropSettings.x;
    float bead = waterDome(radius, length(local - center), footprint);
    return bead * density * waterPulse(age, 0.23, 0.62) * (1.0 - smoothstep(0.15, 0.51, footprint));
}

float heavyDrop(vec2 warped, vec2 chartId, float chartFootprint, float cluster,
                vec2 down, vec2 across, out float dropLip) {
    vec2 grid = warped * 0.65;
    float footprint = chartFootprint * 0.65;
    vec2 local = fract(grid) - 0.5;
    vec2 cell = floor(grid) + chartId + 17.0;
    vec3 seed = waterSeed(cell);
    // Integer cycles over RainPhase's 128-second period.
    float rate = mix(0.50, 0.75, step(0.5, seed.y));
    float phase = RainPhase * rate + seed.z;
    float age = fract(phase);
    vec3 event = waterSeed(cell + vec2(2.3, 3.7) * mod(floor(phase), 128.0 * rate));
    float density = step(event.x, dropProbability(mix(0.16, 0.53, RainDroplets), cluster));
    float dropLife = waterPulse(age, 0.13, 0.72);
    float slide = age - 0.11 * sin(TAU * age + 0.36 * sin(TAU * age));
    float sway = TAU * seed.x;
    vec2 center = (event.yz - 0.5) * 0.27;
    vec2 path = local - center;
    float along = dot(path, down);
    float side = dot(path, across);
    float progress = mix(-0.17, 0.26, slide);
    float tip = along - progress;
    float lateral = side - 0.048 * sin(progress * 9.0 + sway);
    float radius = mix(0.079, 0.131, seed.z) * RainDropSettings.x;
    float width = radius * mix(0.64, 1.0, smoothstep(-0.85, 0.22, tip / radius));
    vec2 shape = vec2(lateral / width, tip / (radius * mix(1.55, 0.87, step(0.0, tip))));
    float shapeDistance = length(shape);
    float body = waterDome(1.0, shapeDistance, footprint / radius);
    float lip = smoothstep(0.39, 0.68, shapeDistance) * (1.0 - smoothstep(0.80, 1.05, shapeDistance));
    float dropMask = density * dropLife * cellInterior(local)
                   * (1.0 - smoothstep(0.17, 0.46, footprint));
    dropLip = lip * smoothstep(0.16, 0.66, shape.y) * dropMask;
    // Residual beads stay fixed on the path until the event ends.
    for (int i = 0; i < 3; i++) {
        float index = float(i);
        float trail = -0.14 + (0.092 + 0.027 * seed.x) * index;
        float released = smoothstep(radius * 0.95, radius * 1.5, progress - trail);
        float residual = length(vec2(side - 0.048 * sin(trail * 9.0 + sway), along - trail));
        body += 0.63 * released * waterDome(radius * (0.27 + 0.13 * index), residual, footprint);
    }
    return body * dropMask;
}

float rivulet(vec2 warped, vec2 chartId, float chartFootprint, float cluster, vec2 down, vec2 across) {
    vec2 grid = warped * 0.25;
    float footprint = chartFootprint * 0.25;
    vec2 local = fract(grid) - 0.5;
    vec3 seed = waterSeed(floor(grid) + chartId + 41.0);
    float along = dot(local, down);
    float side = dot(local, across) - (seed.y - 0.5) * 0.37
         - 0.039 * sin(along * 10.0 + TAU * seed.z)
         - 0.013 * sin(along * 24.0 + TAU * seed.y);
    float age = fract(1.125 * RainPhase - along * 1.16 + seed.x);
    float width = mix(0.008, 0.017, seed.z) * (0.86 + 0.14 * sin(18.0 * along + TAU * seed.y));
    float stream = 1.0 - smoothstep(0.36 * width, width + min(0.6 * footprint, 0.013), abs(side));
    float density = step(seed.x, dropProbability(mix(0.17, 0.45, RainDroplets), cluster));
    return stream * waterPulse(age, 0.13, 0.48) * cellInterior(local) * density
             * (1.0 - smoothstep(0.25, 0.43, abs(along))) * (1.0 - smoothstep(0.035, 0.16, footprint));
}

float impactSplash(vec2 warped, vec2 chartId, float chartFootprint, float cluster) {
    vec2 grid = warped * 1.42;
    float footprint = chartFootprint * 1.42;
    vec2 local = fract(grid) - 0.5;
    vec2 cell = floor(grid) + chartId + 59.0;
    vec3 seed = waterSeed(cell);
    float phase = RainPhase + seed.z;
    float age = fract(phase);
    vec3 event = waterSeed(cell + vec2(1.9, 3.7) * mod(floor(phase), 128.0));
    float density = step(event.x, dropProbability(mix(0.13, 0.40, RainDroplets), cluster));
    vec2 impact = local - (event.yz - 0.5) * 0.65;
    // A rain impact on a thin film flattens within a fraction of a second.
    float flatten = smoothstep(0.04, 0.22, age);
    float radius = mix(0.038, 0.082, flatten) * RainDropSettings.x;
    float pulse = smoothstep(0.0, 0.036, age) * (1.0 - flatten);
    return waterDome(radius, length(impact), footprint) * pulse * density
         * (1.0 - smoothstep(0.09, 0.24, footprint));
}

vec4 waterChart(vec2 anchor, vec2 flow, vec4 visibility, float chart, out float dropLip) {
    vec2 bend = anchor * 0.27 + vec2(2.1, 4.7) * chart;
    vec2 warped = anchor + 0.29 * sin(bend.yx + 0.67 * sin(bend));
    vec2 chartId = chart * vec2(23.0, 71.0);
    float cluster = mix(0.35, 1.0, smoothstep(-0.62, 0.63, sin(bend.x) * cos(bend.y)));
    float chartFootprint = length(fwidth(warped));
    vec2 down = flow * inversesqrt(max(dot(flow, flow), 1e-8));
    vec2 across = vec2(-down.y, down.x);

    vec4 height = vec4(0.0);
    dropLip = 0.0;
    if (visibility.x > 0.0) height.x = microBead(warped, chartId, chartFootprint, cluster);
    if (visibility.y > 0.0) height.y = heavyDrop(warped, chartId, chartFootprint, cluster, down, across, dropLip);
    if (visibility.z > 0.0) height.z = rivulet(warped, chartId, chartFootprint, cluster, down, across);
    if (visibility.w > 0.0) height.w = impactSplash(warped, chartId, chartFootprint, cluster);
    dropLip *= visibility.y;
    return height * visibility;
}

vec3 waterReflection(vec3 normal, vec3 viewDir, vec3 halfDir, float film, float fresnel, out float dropShade) {
    dropShade = 0.0;
    vec3 up = normalize(viewRainUp);
    float facing = dot(normal, up);
    float overhead = smoothstep(0.35, 0.92, facing);
    float sheen = 0.20 * pow(saturate(dot(normal, halfDir)), 25.0)
                + 0.115 * fresnel * fresnel + 0.044 * overhead;
    vec3 light = vec3(0.82, 0.90, 1.0) * mix(0.78, 1.0, saturate(LightIntensity));
    bool facialSkin = FaceShading == 1;
    if (facialSkin) {
        sheen = 0.14 * pow(saturate(dot(normal, halfDir)), 18.0)
              + 0.080 * fresnel * fresnel + 0.031 * overhead;
    }
    if (!HasRainReference || RainDroplets < 0.005 || RainDropSettings.y <= 0.0) {
        return light * sheen * film;
    }

    vec3 dx = dFdx(viewPos);
    vec3 dy = dFdy(viewPos);
    vec3 ax = dFdx(rainAnchor);
    vec3 ay = dFdy(rainAnchor);
    vec3 perpendicularX = cross(dy, normal);
    vec3 perpendicularY = cross(normal, dx);
    float area = dot(dx, perpendicularX);
    float inverseArea = sign(area) / max(abs(area), 1e-10);
    // Project gravity onto the posed surface and express it in the bind-pose charts.
    vec3 flow = -inverseArea * (ax * dot(perpendicularX, up) + ay * dot(perpendicularY, up));
    vec3 weight = abs(cross(ax, ay));
    weight /= max(max(weight.x, weight.y), max(weight.z, 1e-12));
    weight *= weight;
    weight *= weight;
    weight /= max(dot(weight, vec3(1.0)), 1e-8);
    float distance = length(viewPos);
    float exposed = smoothstep(-0.34, 0.04, facing);
    vec4 visibility = exposed * vec4(
        1.0 - smoothstep(4.5, 7.0, distance),
        (1.0 - smoothstep(0.55, 0.88, facing)) * (1.0 - smoothstep(7.5, 12.0, distance)),
        (1.0 - smoothstep(0.29, 0.55, abs(facing))) * (1.0 - smoothstep(6.5, 11.0, distance)),
        smoothstep(0.80, 0.94, facing) * (1.0 - smoothstep(5.5, 8.5, distance)));
    if (facialSkin) {
        visibility = vec4(visibility.x * (1.0 - smoothstep(2.6, 4.8, distance)), 0.0, 0.0, 0.0);
    }
    float lipX, lipY, lipZ;
    vec4 x = waterChart(rainAnchor.zy, flow.zy, visibility, 1.0, lipX);
    vec4 y = waterChart(rainAnchor.xz, flow.xz, visibility, 2.0, lipY);
    vec4 z = waterChart(rainAnchor.xy, flow.xy, visibility, 3.0, lipZ);
    float wetness = RainDroplets * smoothstep(0.015, 0.64, film);
    vec4 height = (weight.x * x + weight.y * y + weight.z * z) * wetness;
    float relief = dot(height, vec4(0.43, 1.0, 0.36, 0.48));
    vec3 gradient = inverseArea * (perpendicularX * dFdx(relief) + perpendicularY * dFdy(relief));
    vec3 bump = gradient * 0.020;
    bump *= min(1.0, 0.83 / max(length(bump), 1e-6));
    vec3 wetNormal = normalize(normal - bump);

    vec3 reflected = reflect(-viewDir, wetNormal);
    float sky = smoothstep(-0.26, 0.64, dot(reflected, up));
    float smoothSky = smoothstep(-0.26, 0.64, dot(reflect(-viewDir, normal), up));
    float skyArc = saturate((sky - smoothSky) * 1.8);
    float waterFresnel = 0.02 + 0.98 * pow(1.0 - saturate(dot(wetNormal, viewDir)), 5.0);
    vec3 skyColor = mix(vec3(0.23, 0.25, 0.27), vec3(0.80, 0.93, 1.0), sky);
    float specAngle = saturate(dot(wetNormal, halfDir));
    float pinGlint = pow(specAngle, 108.0);
    float filmGlint = pow(specAngle, 34.0);
    float edge = saturate(dot(wetNormal - normal, halfDir) * 2.0);
    float beads = saturate(0.90 * height.x + 1.42 * sqrt(max(height.y, 0.0)));
    // Glints on facial skin stay soft and localized.
    if (facialSkin) beads *= 0.58;
    float lens = saturate(beads + 0.18 * height.w);
    float flash = beads * (1.00 * pinGlint + 0.13 * edge);
    float runnel = height.z * (0.48 * filmGlint + 0.18 * edge + 0.22 * skyArc + 0.09 * waterFresnel * sky);
    float splash = height.w * (0.32 * filmGlint + 0.15 * edge);
    dropShade = 0.085 * wetness * dot(weight, vec3(lipX, lipY, lipZ))
              * (0.35 + 0.65 * (1.0 - sky));
    float skyReflection = lens * (0.39 * skyArc + 0.32 * waterFresnel * sky);
    if (facialSkin) skyReflection += 0.09 * height.x * sky;
    return light * (sheen * film + flash + runnel + splash) + skyColor * skyReflection;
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
    float dropShade = 0.0;
    if (RainWetness > 0.0 && !MaterialNoRain) {
        film = RainWetness * (HasRainMesh ? 0.84 + 0.16 * saturate(surfaceWater) : 0.92);
        if (FaceShading != 2) {
            // Evaluate screen derivatives before either alpha pass discards fragments.
            reflectedRain = waterReflection(normal, viewDir, halfDir, film, fresnel, dropShade);
        }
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

    albedo *= 1.0 - (FaceShading == 2 ? 0.045 : 0.14) * film;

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

    float floorLight = FaceShading == 0 ? 0.22 : mix(0.38, 0.30, saturate(film));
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
    finalColor = finalColor * (1.0 - dropShade) + reflectedRain;

    fragColor = vec4(finalColor, TranslucentPass ? alpha : 1.0);
    fragData1 = vec4(normal * 0.5 + 0.5, 1.0);
    fragData2 = vec4(0.0, 0.0, 0.0, 1.0);
    fragData3 = vec4(0.0, 0.0, 0.0, 1.0);
}
