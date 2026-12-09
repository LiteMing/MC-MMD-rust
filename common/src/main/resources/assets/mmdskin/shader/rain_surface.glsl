// Shared rain material modifier. Values are scene-linear; normalOffset is view-space.
uniform sampler2D RainTrailSampler;
uniform sampler2D RainNormalSampler;
uniform bool HasRainAtlas;
uniform bool HasRainReference;
uniform bool HasRainMesh;
uniform bool MaterialNoRain;
uniform float RainWetness;
uniform float RainDroplets;
uniform float SnowSpecks;
uniform float RainPhase;
uniform vec2 RainDropSettings;

struct RainSurfaceState {
    float albedoDarken;
    vec3 normalOffset;
    float wetFilm;
    float beadMask;
    float trailMask;
    float splashMask;
    float dropLip;
    float snowMask;
};

// A rest-space capsule suppresses detail, water film and snow independently.
uniform int mmdStrokeCount;
uniform vec4 mmdStrokeStart[32];
uniform vec3 mmdStrokeEnd[32];
uniform vec4 mmdStrokeChannels[32];

vec4 surfaceWeatherMask(vec3 rest) {
    vec4 mask = vec4(0.0);
    for (int i = 0; i < mmdStrokeCount; i++) {
        vec3 a = mmdStrokeStart[i].xyz, b = mmdStrokeEnd[i];
        float radius = mmdStrokeStart[i].w;
        vec3 ab = b - a;
        float t = clamp(dot(rest - a, ab) / max(dot(ab, ab), 1e-10), 0.0, 1.0);
        float d = length(rest - (a + t * ab)) / radius;
        mask.xyz = max(mask.xyz, mmdStrokeChannels[i].xyz * (1.0 - smoothstep(.5, 1.0, d)));
        // Narrow raised end of the stroke. The weather pass supplies the available water.
        vec3 tip = b + ab * (0.8 * radius * inversesqrt(max(dot(ab, ab), 1e-10)));
        float edge = 1.0 - smoothstep(.12, .55, length(rest - tip) / radius);
        mask.w = max(mask.w, mmdStrokeChannels[i].w * edge);
    }
    mask.w *= 1.0 - mask.x;
    return mask;
}

// Doused water (a bucket or a wet tool) as rest-space capsules: start.w radius, end.w wetness.
uniform int mmdWaterCount;
uniform vec4 mmdWaterStart[16];
uniform vec4 mmdWaterEnd[16];

float surfaceDousedWater(vec3 rest) {
    float water = 0.0;
    for (int i = 0; i < mmdWaterCount; i++) {
        vec3 a = mmdWaterStart[i].xyz, b = mmdWaterEnd[i].xyz;
        vec3 ab = b - a;
        float r = max(mmdWaterStart[i].w, 1e-5);
        float t = clamp(dot(rest - a, ab) / max(dot(ab, ab), 1e-10), 0.0, 1.0);
        float d = length(rest - (a + t * ab)) / r;
        // Water runs down, so the rim reaches a little further below the capsule than above it.
        float below = clamp((a.y + t * ab.y - rest.y) / r, 0.0, 1.0);
        water = max(water, mmdWaterEnd[i].w * (1.0 - smoothstep(0.55, 1.0 + 0.25 * below, d)));
    }
    return water;
}

// Droplet density for this fragment: rain, or the doused water left on the surface.
float mmdDropDensity = 0.0;

struct RainChart {
    vec2 uv;
    vec2 dx;
    vec2 dy;
    vec3 slopeU;
    vec3 slopeV;
    float gravity;
};

const float RAIN_TAU = 6.283185307;
const int RAIN_ATLAS_SIZE = 512;

vec3 rainSeed(vec2 cell) {
    vec3 seed = fract(vec3(cell.xyx) * vec3(0.163, 0.127, 0.119));
    seed += dot(seed, seed.yxz + 17.41);
    return fract((seed.xxy + seed.yzz) * seed.zyx);
}

float speckPulse(float seed, vec2 tile, vec2 shift, bool snow) {
    // One pulse per cycle on average. Change its onset, duration and brightness
    // every cycle, and wrap the cycle ID with the same period as RainPhase.
    vec3 offset = rainSeed(tile + seed * vec2(87.7, 127.3) + shift * 31.0);
    float cycleCount = 176.0 + floor(offset.x * 33.0);
    if (snow) cycleCount = floor(cycleCount * 0.5);
    float time = RainPhase * (cycleCount / 128.0) + offset.y;
    vec3 event = rainSeed(vec2(seed * 251.0 + offset.z * 63.0, mod(floor(time), cycleCount)));
    float age = fract(time) - 0.34 * event.x;
    float peak = mix(0.055, 0.135, event.y);
    float finish = mix(0.38, 0.65, event.z);
    return smoothstep(0.0, peak, age) * (1.0 - smoothstep(peak, finish, age)) * mix(0.72, 1.0, event.x);
}

RainChart rainChart(vec2 uv, vec2 ax, vec2 ay, vec3 screenX, vec3 screenY, vec3 down) {
    // Apply the inverse-transpose chart Jacobian to the pre-baked slopes.
    // Keeping signed gradients preserves the handedness of XY, ZY and XZ.
    vec3 gu = ax.x * screenX + ay.x * screenY;
    vec3 gv = ax.y * screenX + ay.y * screenY;
    float scale = inversesqrt(max(max(dot(gu, gu), dot(gv, gv)), 1e-12));
    vec3 tu = gu * inversesqrt(max(dot(gu, gu), 1e-12));
    vec3 bv = gv - tu * dot(tu, gv);
    bv *= inversesqrt(max(dot(bv, bv), 1e-12));
    return RainChart(uv, ax, ay, gu * scale, gv * scale, dot(bv, down));
}

float rainCoverage(float seed, float density, float footprint) {
    float width = mix(0.012, 0.12, smoothstep(1.0, 6.0, footprint));
    return smoothstep(seed - width, seed + width, density);
}

vec4 rainPhaseTexel(ivec2 pixel) {
    return texelFetch(RainTrailSampler, pixel & ivec2(RAIN_ATLAS_SIZE - 1), 0);
}

vec2 rainTrackPhase(vec2 uv, out float support) {
    // The G channel stores one turn per closed path. Bilinear interpolation in
    // scalar space would create a false droplet at the 0/1 seam.
    vec2 pixel = uv * float(RAIN_ATLAS_SIZE) - 0.5;
    ivec2 base = ivec2(floor(pixel));
    vec2 f = fract(pixel);
    vec4 a = rainPhaseTexel(base);
    vec4 b = rainPhaseTexel(base + ivec2(1, 0));
    vec4 c = rainPhaseTexel(base + ivec2(0, 1));
    vec4 d = rainPhaseTexel(base + ivec2(1, 1));
    vec4 coverage = vec4(a.r, b.r, c.r, d.r)
                  * vec4((1.0 - f.x) * (1.0 - f.y), f.x * (1.0 - f.y), (1.0 - f.x) * f.y, f.x * f.y);
    vec4 owner = coverage.x >= coverage.y ? a : b;
    if (max(coverage.z, coverage.w) > max(coverage.x, coverage.y)) owner = coverage.z >= coverage.w ? c : d;
    vec4 phases = vec4(a.g, b.g, c.g, d.g);
    vec4 relative = fract(phases - owner.g + 0.5) - 0.5;
    // Avoid blending unrelated crossing branches. Wrapped offsets are local to the dominant track.
    coverage *= vec4(1.0) - smoothstep(vec4(0.022), vec4(0.075), abs(relative));
    support = dot(coverage, vec4(1.0));
    float phase = owner.g + dot(relative, coverage) / max(support, 1e-5);
    return vec2(phase, owner.a);
}

void sampleRainOctave(RainChart chart, float repeatScale, vec2 shift, float speed, float chartWeight,
                      float trailVisibility, float beadVisibility, float snowVisibility, bool face,
                      inout RainSurfaceState rain) {
    vec2 uv = chart.uv * repeatScale + shift;
    vec2 ax = chart.dx * repeatScale;
    vec2 ay = chart.dy * repeatScale;
    float footprint = float(RAIN_ATLAS_SIZE) * max(length(ax), length(ay));
    vec4 tracks = textureGrad(RainTrailSampler, uv, ax, ay);
    // Use the nearest seed for timing so filtering the bead's edges does
    // not assign a different event to neighboring fragments.
    bool hasSpeck = tracks.b > 0.002;
    float seed = hasSpeck ? rainPhaseTexel(ivec2(floor(uv * float(RAIN_ATLAS_SIZE)))).a : 0.0;
    vec2 tile = floor(uv);
    if (snowVisibility > 0.0 && hasSpeck) {
        float snowDensity = 0.5 * clamp(SnowSpecks * RainDropSettings.y * (face ? 0.50 : 0.86), 0.0, 1.0);
        float snow = smoothstep(0.045, 0.48, tracks.b) * rainCoverage(tracks.a, snowDensity, footprint);
        rain.snowMask += chartWeight * snowVisibility * snow * speckPulse(seed, tile, shift, true);
    }
    if (mmdDropDensity < 0.005) return;

    vec4 bakedNormal = textureGrad(RainNormalSampler, uv, ax, ay);
    vec2 slopes = (bakedNormal.rg * 255.0 - 128.0) / 127.0;

    float density = mmdDropDensity * RainDropSettings.y;
    float beadProbability = (face ? 0.55 : 0.92) * density;
    float spark = hasSpeck ? speckPulse(seed, tile, shift, false) : 0.0;
    // Static beads and the wet track residue share the atlas, but only drops affect the lip.
    float beadCoverage = rainCoverage(tracks.a, beadProbability, footprint) * mix(0.42, 1.0, spark);
    float pinned = pow(tracks.b, 0.66) * beadVisibility * beadCoverage;
    float trailCoverage = rainCoverage(tracks.a, density * 0.67, footprint);
    float falling = trailVisibility * smoothstep(0.12, 0.72, chart.gravity);
    float track = sqrt(tracks.r);
    float wetTrack = track * bakedNormal.a * falling * trailCoverage;
    float head = 0.0;
    float wake = 0.0;
    if (falling > 0.001 && tracks.r > 0.001 && footprint < 13.0) {
        float support;
        vec2 phaseSeed = rainTrackPhase(uv, support);
        // The base speed closes at the 128-second phase wrap. The oscillation
        // adds a brief hold per cycle without making the droplet reverse.
        float rate = step(0.49, phaseSeed.y) * (3.0 / 128.0);
        float motion = RainPhase * (speed + rate);
        float eventPhase = fract(motion + phaseSeed.y * 0.17 + shift.y);
        float advance = motion - 0.141 * sin(RAIN_TAU * eventPhase);
        float travel = fract(advance - phaseSeed.x + 0.012);
        float radius = 0.021 * RainDropSettings.x;
        float filterWidth = min(0.014, footprint * 0.0018);
        float headPulse = 1.0 - smoothstep(radius * 0.27, radius + filterWidth,
                                          min(travel, 1.0 - travel));
        float tailPulse = 1.0 - smoothstep(radius, radius * 5.8, travel);
        float confidence = smoothstep(0.015, 0.22, support) * (1.0 - smoothstep(5.0, 13.0, footprint));
        float dropActive = rainCoverage(phaseSeed.y, density * 0.72, footprint) * falling * confidence;
        head = headPulse * dropActive;
        wake = max(0.0, tailPulse - headPulse * 0.48) * dropActive;
        rain.dropLip += 0.062 * chartWeight * head * bakedNormal.b * smoothstep(0.07, 0.30, slopes.y);
    }

    float movingBead = head * track * (0.50 + 0.50 * bakedNormal.b);
    float trail = wetTrack * 0.16 + track * (0.58 * wake);
    float normalGate = max(beadVisibility * beadCoverage
                           * smoothstep(0.015, 0.23, tracks.b),
                           max(0.18 * wetTrack, head + 0.55 * wake) * smoothstep(0.012, 0.16, tracks.r));
    float normalDetail = 1.0 - smoothstep(6.0, 19.0, footprint);
    rain.normalOffset += (slopes.x * chart.slopeU + slopes.y * chart.slopeV) * chartWeight
                       * normalGate * normalDetail * (face ? 0.52 : 1.1);
    rain.beadMask += chartWeight * (pinned * 0.80 + movingBead * 1.27);
    rain.trailMask += chartWeight * trail;
}

void impactSplash(RainChart chart, float visibility, inout RainSurfaceState rain) {
    vec2 grid = chart.uv * 1.42;
    vec2 cell = floor(grid);
    vec3 seed = rainSeed(cell);
    float phase = RainPhase + seed.z;
    float age = fract(phase);
    if (age >= 0.22) return;
    vec3 event = rainSeed(cell + vec2(1.9, 3.7) * mod(floor(phase), 128.0));
    float density = rainCoverage(event.x, 0.34 * RainDroplets * RainDropSettings.y, 0.0);
    float flatten = smoothstep(0.04, 0.22, age);
    float radius = mix(0.038, 0.082, flatten) * RainDropSettings.x;
    float footprint = 1.42 * max(length(chart.dx), length(chart.dy));
    radius += min(0.45 * radius, 0.5 * footprint);
    vec2 offset = (fract(grid) - 0.5 - (event.yz - 0.5) * 0.65) / radius;
    float profile = max(0.0, 1.0 - dot(offset, offset));
    float amplitude = density * visibility * smoothstep(0.0, 0.036, age) * (1.0 - flatten)
                    * (1.0 - smoothstep(0.09, 0.24, footprint));
    rain.splashMask += profile * profile * amplitude;
    rain.normalOffset += 1.6 * amplitude * profile * (offset.x * chart.slopeU + offset.y * chart.slopeV);
}

RainSurfaceState evaluateRainSurface(vec3 normal, vec3 position, vec3 anchor, vec3 rainUp,
                                    float surfaceWater, int faceShading, float faceWeight) {
    RainSurfaceState rain = RainSurfaceState(0.0, vec3(0.0), 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
    if (MaterialNoRain || faceShading == 2) return rain;
    float doused = HasRainReference && mmdWaterCount > 0 ? surfaceDousedWater(anchor) : 0.0;
    if (RainWetness <= 0.0 && SnowSpecks < 0.005 && doused <= 0.002) return rain;
    vec4 wipe = HasRainReference ? surfaceWeatherMask(anchor) : vec4(0.0);
    float localWater = clamp(surfaceWater, 0.0, 1.0);
    float rainFilm = RainWetness * (HasRainMesh ? mix(0.32, 1.0, smoothstep(0.02, 0.65, localWater)) : 0.92);
    // Wipes clear the rain film; doused water dries or is soaked up on the CPU side.
    float film = max(rainFilm * (1.0 - wipe.y), doused);
    rain.albedoDarken = mix(0.065, 0.035, faceWeight) * film;
    rain.wetFilm = film;
    mmdDropDensity = max(RainDroplets, 0.85 * doused);
    if (!HasRainAtlas || !HasRainReference || RainDropSettings.y <= 0.0) return rain;

    vec3 dx = dFdx(position), dy = dFdy(position);
    vec3 ax = dFdx(anchor), ay = dFdy(anchor);
    vec3 perpendicularX = cross(dy, normal), perpendicularY = cross(normal, dx);
    float area = dot(dx, perpendicularX);
    float geometricArea = length(cross(dx, dy));
    if (abs(area) < max(1e-12, geometricArea * 0.035)) return rain;
    vec3 screenX = perpendicularX / area, screenY = perpendicularY / area;
    vec3 weight = abs(cross(ax, ay));
    weight /= max(max(weight.x, max(weight.y, weight.z)), 1e-12);
    weight *= weight;
    weight *= weight;
    weight /= max(dot(weight, vec3(1.0)), 1e-8);
    weight *= smoothstep(vec3(0.002), vec3(0.012), weight);

    vec3 up = normalize(rainUp);
    float facing = dot(normal, up);
    float distanceToEye = length(position);
    float exposed = smoothstep(-0.34, 0.06, facing);
    float localDropletMask = HasRainMesh ? smoothstep(0.08, 0.36, localWater) : 1.0;
    // Rain beads only where the sky reaches; doused water beads on every face it covers.
    float wet = max(RainDroplets * smoothstep(0.015, 0.64, rainFilm) * exposed * localDropletMask,
                    0.85 * doused * smoothstep(0.015, 0.64, doused));
    bool face = faceShading == 1;
    float beadDistance = face ? 1.0 - smoothstep(2.6, 4.8, distanceToEye)
                              : 1.0 - smoothstep(4.5, 8.0, distanceToEye);
    float localSnowMask = HasRainMesh ? smoothstep(0.04, 0.22, localWater) : 1.0;
    float snowVisibility = SnowSpecks * localSnowMask * beadDistance * smoothstep(-0.18, 0.42, facing);
    float trailDistance = face ? 0.0 : 1.0 - smoothstep(7.3, 12.2, distanceToEye);
    float vertical = 1.0 - smoothstep(0.65, 0.85, facing);
    float splashVisibility = face || wet < 0.001 ? 0.0 : smoothstep(0.80, 0.94, facing)
                                           * (1.0 - smoothstep(5.5, 8.5, distanceToEye));
    if (snowVisibility < 0.001 && (wet < 0.001 || beadDistance + trailDistance + splashVisibility < 0.001)) return rain;

    float scale = 0.087 * inversesqrt(max(0.30, RainDropSettings.x));
    RainChart x = rainChart(vec2(anchor.z, -anchor.y), vec2(ax.z, -ax.y), vec2(ay.z, -ay.y), screenX, screenY, -up);
    RainChart z = rainChart(vec2(anchor.x, -anchor.y), vec2(ax.x, -ax.y), vec2(ay.x, -ay.y), screenX, screenY, -up);
    RainChart y = rainChart(anchor.xz, ax.xz, ay.xz, screenX, screenY, -up);
    if (weight.x > 0.0) {
        sampleRainOctave(x, scale, vec2(0.08, 0.47), 0.2421875, weight.x,
                         trailDistance * vertical, beadDistance, snowVisibility, face, rain);
        if (!face) sampleRainOctave(x, scale * 1.78, vec2(0.43, 0.73), 0.4140625, 0.47 * weight.x,
                                    trailDistance * vertical, beadDistance * 0.73, snowVisibility * 0.74, face, rain);
    }
    if (weight.z > 0.0) {
        sampleRainOctave(z, scale, vec2(0.63, 0.19), 0.2421875, weight.z,
                         trailDistance * vertical, beadDistance, snowVisibility, face, rain);
        if (!face) sampleRainOctave(z, scale * 1.78, vec2(0.27, 0.84), 0.4140625, 0.47 * weight.z,
                                    trailDistance * vertical, beadDistance * 0.73, snowVisibility * 0.74, face, rain);
    }
    if (weight.y > 0.0) {
        sampleRainOctave(y, scale * 1.27, vec2(0.31, 0.57), 0.0, weight.y,
                         0.0, beadDistance, snowVisibility, face, rain);
        if (!face) sampleRainOctave(y, scale * 2.04, vec2(0.76, 0.11), 0.0, 0.46 * weight.y,
                                    0.0, beadDistance * 0.68, snowVisibility * 0.78, face, rain);
        if (splashVisibility > 0.0) impactSplash(y, weight.y * splashVisibility, rain);
    }

    float crest = wipe.w * wet;
    wet *= 1.0 - wipe.x;
    rain.normalOffset *= wet * min(1.0, 0.83 / max(length(rain.normalOffset), 1e-6));
    rain.beadMask = clamp(rain.beadMask * wet + crest, 0.0, 1.0);
    rain.trailMask = clamp(rain.trailMask * wet, 0.0, 1.0);
    rain.splashMask = clamp(rain.splashMask * wet, 0.0, 1.0);
    rain.dropLip = min(0.075, rain.dropLip * wet + 0.045 * crest);
    rain.snowMask = clamp(rain.snowMask, 0.0, 1.0) * (1.0 - wipe.z);
    return rain;
}
