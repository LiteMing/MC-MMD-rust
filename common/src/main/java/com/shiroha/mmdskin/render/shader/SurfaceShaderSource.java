package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.util.AssetsUtil;

/** Expands shader includes shared by the Toon passes and the Iris material patch. */
public final class SurfaceShaderSource {
    private SurfaceShaderSource() {}

    public static String load(String template) {
        return expand(resource(template));
    }

    static String expand(String source) {
        source = include(source, "MMD_RAIN_SURFACE", "rain_surface.glsl");
        source = include(source, "MMD_RAIN_CLEARCOAT", "rain_clearcoat.glsl");
        source = include(source, "MMD_TOON_RAMP", "toon_ramp.glsl");
        source = include(source, "MMD_SURFACE_NOISE", "surface_noise.glsl");
        source = include(source, "MMD_SURFACE_OVERLAY", "surface_overlay.glsl");
        source = include(source, "MMD_SURFACE_CUTOUT", "surface_cutout.glsl");
        return include(source, "MMD_PBR", "material_pbr.glsl");
    }

    private static String include(String source, String marker, String name) {
        String token = "/* " + marker + " */";
        return source.contains(token) ? source.replace(token, resource(name)) : source;
    }

    private static String resource(String name) {
        String source = AssetsUtil.getAssetsAsString("shader/" + name);
        if (source == null) throw new IllegalStateException("Missing shader resource " + name);
        return source;
    }
}
