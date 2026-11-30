vec3 samplePmxToonRamp(sampler2D rampTexture, float halfLambert, float width, float blurScale) {
    float edge = 0.5 / float(textureSize(rampTexture, 0).y);
    float y = mix(edge, 1.0 - edge, clamp(halfLambert, 0.0, 1.0));
    vec3 center = textureLod(rampTexture, vec2(0.5, y), 0.0).rgb;
    float delta = width * blurScale;
    if (delta <= 0.002) {
        return center;
    }
    vec3 lower = textureLod(rampTexture, vec2(0.5, max(edge, y - delta)), 0.0).rgb;
    vec3 upper = textureLod(rampTexture, vec2(0.5, min(1.0 - edge, y + delta)), 0.0).rgb;
    return center * 0.5 + lower * 0.25 + upper * 0.25;
}

float evaluateCelRamp(float lambert, float edgeWidth, float multiBandThreshold, float multiBandDepth) {
    float w = max(edgeWidth, 0.004);
    float mainStep = smoothstep(0.48 - w, 0.48 + w, lambert);
    if (multiBandDepth <= 0.001) {
        return mainStep;
    }
    float midWidth = w * 1.45;
    float midStep = smoothstep(multiBandThreshold - midWidth, multiBandThreshold + midWidth, lambert);
    return mainStep * mix(1.0 - multiBandDepth, 1.0, midStep);
}

vec3 computeWarmSkinShadow(vec3 shadowColor) {
    float luma = dot(shadowColor, vec3(0.299, 0.587, 0.114));
    return clamp(vec3(
        max(shadowColor.r, luma * 1.06),
        mix(shadowColor.g, luma * 0.96, 0.48),
        mix(shadowColor.b, luma * 0.93, 0.52)
    ), vec3(0.0), vec3(1.0));
}

// Analytic diffuse ramp for PMX materials with no usable authored ramp.
vec3 mmdGeneratedToonTone(float halfLambert, float width, vec4 style, vec3 shadowColor, float warmth) {
    float depth = 1.0 - dot(shadowColor, vec3(0.299, 0.587, 0.114));
    vec3 shift = mix(vec3(-0.76, -0.68, -0.34), vec3(0.62, -0.96, -1.10), warmth);
    vec3 shade = clamp(shadowColor + depth * shift, 0.0, 1.0);
    float band = evaluateCelRamp(halfLambert - 0.065, width, style.x, min(0.5, style.y * 2.2));
    return mix(shade, vec3(1.0), band);
}
