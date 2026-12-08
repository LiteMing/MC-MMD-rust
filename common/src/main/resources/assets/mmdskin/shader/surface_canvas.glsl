uniform sampler2DArray mmdSurfaceCanvas;
uniform int mmdSurfaceCanvasFlags;

vec3 mmdSurfaceCanvasColor(vec3 albedo, vec2 uv, vec3 rest, int faceShading) {
    if (mmdSurfaceCanvasFlags == 0) return albedo;
    float side = rest.x >= 0.0 ? 1.0 : 0.0;
    if ((mmdSurfaceCanvasFlags & 1) != 0) {
        vec4 mask = texture(mmdSurfaceCanvas, vec3(uv, side));
        if (faceShading != 2) {
            float dirt = clamp(mask.r, 0.0, 1.0);
            float grain = fract(sin(dot(floor(rest * 48.0), vec3(12.9898, 78.233, 37.719))) * 43758.5453);
            albedo *= mix(vec3(1.0), vec3(0.34, 0.27, 0.18) * mix(0.92, 1.08, grain), dirt * 0.72);
        }
        albedo = mix(albedo, vec3(1.0, 0.48, 0.46), clamp(mask.b, 0.0, 1.0) * 0.24);
        albedo = mix(albedo, vec3(0.20, 0.17, 0.15), clamp(mask.a, 0.0, 1.0) * 0.72);
        float blood = clamp(mask.g, 0.0, 1.0);
        if (blood > 0.02) {
            float bloodMask = smoothstep(0.06, 0.42, blood);
            vec3 bloodColor = mix(vec3(0.54, 0.04, 0.07), vec3(0.24, 0.015, 0.03), smoothstep(0.45, 1.0, blood));
            albedo = mix(albedo, mix(albedo * bloodColor, bloodColor, 0.78), bloodMask);
        }
    }
    if ((mmdSurfaceCanvasFlags & 4) != 0) {
        vec4 decal = texture(mmdSurfaceCanvas, vec3(uv, 4.0 + side));
        if (decal.a >= 2.0 / 255.0) albedo = decal.rgb + albedo * (1.0 - decal.a);
    }
    if ((mmdSurfaceCanvasFlags & 2) != 0) {
        vec4 paint = texture(mmdSurfaceCanvas, vec3(uv, 2.0 + side));
        if (paint.a >= 2.0 / 255.0) albedo = paint.rgb + albedo * (1.0 - paint.a);
    }
    return albedo;
}
