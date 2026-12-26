uniform sampler2D mmdStyleMap;
uniform int mmdStyleMapMode; // 1 RG face shadow chart, 2 authored hair highlight mask

float mmdFaceShadow(float original, vec2 uv, mat3 head, vec3 light) {
    if (mmdStyleMapMode != 1) return original;
    vec2 horizontal = vec2(dot(light, normalize(head[0])), dot(light, -normalize(head[2])));
    float len = length(horizontal);
    if (len < 0.001) return original;
    float threshold = acos(clamp(horizontal.y / len, -1.0, 1.0)) / 3.14159265;
    vec2 chart = texture(mmdStyleMap, vec2(horizontal.x < 0.0 ? 1.0 - uv.x : uv.x, uv.y)).rg;
    float lit = clamp((0.8 * (chart.r + chart.g) - threshold + 0.05) * 10.0, 0.0, 1.0);
    return mix(original, lit, smoothstep(0.04, 0.25, len));
}

// A Kajiya-Kay highlight along the UV strands, shaped by the authored RGB mask.
vec3 mmdHairHighlight(vec3 base, vec3 n, vec3 v, vec3 light, vec3 pos, vec2 uv) {
    if (mmdStyleMapMode != 2) return vec3(0.0);
    vec2 dx = dFdx(uv), dy = dFdy(uv);
    float det = dx.x * dy.y - dx.y * dy.x;
    vec3 strand = (dFdy(pos) * dx.x - dFdx(pos) * dy.x) * sign(det);
    strand -= n * dot(strand, n);
    if (dot(strand,strand) < 1e-14 || abs(det) < 1e-12) return vec3(0.0);
    vec3 mask = 1.0 - texture(mmdStyleMap, uv).rgb;
    vec3 t = normalize(normalize(strand) + n * mix(-0.10, 0.14, mask.b));
    vec3 h = light + v;
    float th = dot(t, h * inversesqrt(max(dot(h,h), 1e-8)));
    float band = pow(max(0.0, 1.0 - th * th), 28.0);
    return mix(base, vec3(1.0), 0.28) * (0.18 * mask.r + 0.08 * mask.g)
            * band * smoothstep(-0.05, 0.55, dot(n, light));
}

uniform sampler2D mmdNormalMap;
uniform sampler2D mmdPackedMap;
uniform sampler2D mmdEmissionMap;
// 0 off, 1 whole material (sidecar), 2 emission texture.
uniform int mmdEmissionMode;

vec4 mmdReadEmission(vec2 uv, vec3 base) {
    if (mmdEmissionMode == 0) return vec4(0.0);
    if (mmdEmissionMode == 1) return vec4(base, 1.0);
    vec4 sampleValue = texture(mmdEmissionMap, uv);
    float peak = max(max(sampleValue.r, sampleValue.g), sampleValue.b);
    float chroma = peak - min(min(sampleValue.r, sampleValue.g), sampleValue.b);
    vec3 tint = mix(base, sampleValue.rgb / max(peak, 0.0001), smoothstep(0.02, 0.10, chroma));
    return vec4(tint, peak * sampleValue.a);
}
// x: normal map Y sign, or zero if absent. y: 1 RMO, 2 MRA, 3 ORM, 4 roughness only.
uniform ivec2 mmdPbrMaps;

vec3 mmdReadRmo(vec2 uv) {
    if (mmdPbrMaps.y == 0) return vec3(0.65, 0.0, 1.0);
    vec3 packedValue = texture(mmdPackedMap, uv).rgb;
    if (mmdPbrMaps.y == 2) return packedValue.grb;
    if (mmdPbrMaps.y == 3) return packedValue.gbr;
    if (mmdPbrMaps.y == 4) return vec3(packedValue.r, 0.0, 1.0);
    return packedValue;
}

vec3 mmdMappedNormal(vec3 n, vec3 viewPos, vec2 uv, float gain) {
    if (mmdPbrMaps.x == 0) return n;
    vec3 dx = dFdx(viewPos), dy = dFdy(viewPos);
    vec2 ux = dFdx(uv), uy = dFdy(uv);
    float det = ux.x * uy.y - ux.y * uy.x;
    vec3 t = (dx * uy.y - dy * ux.y) * sign(det);
    t -= n * dot(n, t);
    float len2 = dot(t, t);
    if (abs(det) < 1e-12 || len2 < 1e-18) return n;
    t *= inversesqrt(len2);
    vec3 b = cross(n, t);
    b *= sign(dot(b, (dy * ux.x - dx * uy.x) * sign(det)));
    vec2 xy = texture(mmdNormalMap, uv).rg * 2.0 - 1.0;
    xy.y *= float(mmdPbrMaps.x);
    return normalize(gain * (t * xy.x + b * xy.y) + n * sqrt(max(0.001, 1.0 - dot(xy, xy))));
}

// Broad hemisphere reflections keep material differences visible in diffuse lighting.
vec3 mmdPbrEnvironment(vec3 albedo, vec3 n, vec3 v, vec3 rmo, vec3 up) {
    float gloss = 1.0 - rmo.x;
    vec3 reflected = reflect(-v, n);
    float upper = smoothstep(-0.6, 0.85, dot(reflected, up));
    float grazing = pow(1.0 - clamp(dot(n, v), 0.0, 1.0), 4.0);
    vec3 reflectance = mix(vec3(0.04), albedo, rmo.y);
    return reflectance * mix(vec3(0.18, 0.16, 0.14), vec3(0.78, 0.84, 0.94), upper)
            * (0.14 + 0.38 * gloss * gloss + 0.26 * grazing) * rmo.z;
}

// Direct GGX lobe. Cap the peak for the LDR Toon target.
vec3 mmdPbrHighlight(vec3 albedo, vec3 n, vec3 v, vec3 l, vec3 rmo) {
    vec3 h = l + v;
    h *= inversesqrt(max(dot(h, h), 1e-7));
    float nl = clamp(dot(n, l), 0.0, 1.0);
    float nv = clamp(dot(n, v), 0.001, 1.0);
    float nh = clamp(dot(n, h), 0.0, 1.0);
    float vh = clamp(dot(v, h), 0.0, 1.0);
    float roughness = max(rmo.x, 0.16);
    float a = roughness * roughness;
    float a2 = a * a;
    float d = nh * nh * (a2 - 1.0) + 1.0;
    float visibility = 0.5 / max(nl * sqrt(nv * nv * (1.0 - a2) + a2)
            + nv * sqrt(nl * nl * (1.0 - a2) + a2), 0.001);
    vec3 f0 = mix(vec3(0.04), albedo, rmo.y);
    vec3 fresnel = mix(f0, vec3(1.0), pow(1.0 - vh, 5.0));
    return fresnel * min(1.8, nl * visibility * a2 / max(3.14159 * d * d, 1e-7));
}

// The Toon ramp defines diffuse irradiance. Metal reflects its base color
// through the specular lobe and contributes no diffuse light.
vec3 mmdShadeMappedSurface(vec3 diffuse, vec3 albedo, vec3 n, vec3 v, vec3 l, vec3 up, vec3 rmo) {
    vec3 reflected = mmdPbrEnvironment(albedo, n, v, rmo, up) + mmdPbrHighlight(albedo, n, v, l, rmo);
    return diffuse * (0.96 * (1.0 - rmo.y) * mix(0.64, 1.0, rmo.z)) + reflected;
}
