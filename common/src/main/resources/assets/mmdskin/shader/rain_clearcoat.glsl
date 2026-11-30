float rainSaturate(float value) {
    return clamp(value, 0.0, 1.0);
}

vec3 rainClearcoat(RainSurfaceState rain, vec3 normal, vec3 viewDir, vec3 halfDir,
                   float fresnel, float faceWeight, vec3 rainUp, float lightIntensity) {
    if (rain.wetFilm <= 0.0) return vec3(0.0);
    vec3 up = normalize(rainUp);
    float overhead = smoothstep(0.35, 0.92, dot(normal, up));
    float bodySheen = 0.11 * pow(rainSaturate(dot(normal, halfDir)), 52.0)
            + 0.055 * fresnel * fresnel + 0.016 * overhead;
    float faceSheen = 0.06 * pow(rainSaturate(dot(normal, halfDir)), 42.0)
            + 0.035 * fresnel * fresnel + 0.010 * overhead;
    float sheen = mix(bodySheen, faceSheen, faceWeight);
    vec3 light = vec3(0.90, 0.94, 1.0) * mix(0.78, 1.0, rainSaturate(lightIntensity));
    if (rain.beadMask + rain.trailMask + rain.splashMask <= 0.0) return light * sheen * rain.wetFilm;

    vec3 wetNormal = normalize(normal + rain.normalOffset);
    vec3 reflected = reflect(-viewDir, wetNormal);
    float sky = smoothstep(-0.26, 0.64, dot(reflected, up));
    float smoothSky = smoothstep(-0.26, 0.64, dot(reflect(-viewDir, normal), up));
    float skyArc = rainSaturate((sky - smoothSky) * 1.8);
    float waterFresnel = 0.02 + 0.98 * pow(1.0 - rainSaturate(dot(wetNormal, viewDir)), 5.0);
    vec3 skyColor = mix(vec3(0.25, 0.26, 0.27), vec3(0.66, 0.71, 0.75), sky);
    float specAngle = rainSaturate(dot(wetNormal, halfDir));
    float pinGlint = pow(specAngle, 108.0);
    float filmGlint = pow(specAngle, 72.0);
    float edge = rainSaturate(dot(wetNormal - normal, halfDir) * 2.0);
    float beads = rain.beadMask * mix(1.0, 0.58, faceWeight);
    float lens = rainSaturate(beads + 0.18 * rain.splashMask);
    float flash = beads * (0.92 * pinGlint + 0.16 * edge);
    float runnel = rain.trailMask * (0.52 * filmGlint + 0.14 * edge + 0.16 * skyArc + 0.006 * sky);
    float splash = rain.splashMask * (0.32 * filmGlint + 0.15 * edge);
    float skyReflection = lens * (0.24 * skyArc + 0.18 * waterFresnel * sky);
    skyReflection += 0.035 * faceWeight * rain.beadMask * sky;
    return light * (sheen * rain.wetFilm + flash + runnel + splash) + skyColor * skyReflection;
}

