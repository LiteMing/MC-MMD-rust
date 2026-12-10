package com.shiroha.mmdskin.render.shader;

import org.lwjgl.opengl.GL33C;

/**
 * Uniform locations of the per-material wound and bandage decals in one material program (surface_canvas.glsl).
 * Each decal is three vec4: center xyz with style + 16 * seed, inverse radii with jaggedness, colour with opacity.
 * The shaders evaluate the same five styles the canvas stamper used to bake, so decals take no canvas layers.
 */
public final class SurfaceDecalUniforms {
    private final int count, center, shape, color;

    public SurfaceDecalUniforms(int program) {
        count = GL33C.glGetUniformLocation(program, "mmdDecalCount");
        center = GL33C.glGetUniformLocation(program, "mmdDecalCenter");
        shape = GL33C.glGetUniformLocation(program, "mmdDecalShape");
        color = GL33C.glGetUniformLocation(program, "mmdDecalColor");
    }

    public boolean present() { return count >= 0; }

    /** Uploads the decals for the material about to draw; the program must be current. */
    public void upload(SurfaceCanvasClient.Decals decals) {
        if (count < 0) return;
        int n = decals == null ? 0 : decals.count();
        if (center < 0 || shape < 0 || color < 0) n = 0;
        GL33C.glUniform1i(count, n);
        if (n == 0) return;
        GL33C.glUniform4fv(center, decals.center());
        GL33C.glUniform4fv(shape, decals.shape());
        GL33C.glUniform4fv(color, decals.color());
    }
}
