package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.surface.SurfaceChannels;
import java.util.HashMap;
import java.util.Map;
import org.lwjgl.opengl.GL33C;

/**
 * Per-program uniforms of surface_canvas.glsl besides the canvas sampler and flags: the channel looks and decal
 * palette from {@link SurfaceChannels} (uploaded once per registry revision), and the per-material wound and
 * bandage decals (three vec4 each: center xyz + style + 16 * seed, inverse radii + jaggedness, colour + opacity).
 */
public final class SurfaceCanvasUniforms {
    private final int program, count, center, shape, color, lookCount, look, palette;
    private int uploadedRevision = -1;
    /** Fallback for programs bound without their own instance; cleared with {@link #forget}. */
    private static final Map<Integer, SurfaceCanvasUniforms> BY_PROGRAM = new HashMap<>();

    public SurfaceCanvasUniforms(int program) {
        this.program = program;
        count = GL33C.glGetUniformLocation(program, "mmdDecalCount");
        center = GL33C.glGetUniformLocation(program, "mmdDecalCenter");
        shape = GL33C.glGetUniformLocation(program, "mmdDecalShape");
        color = GL33C.glGetUniformLocation(program, "mmdDecalColor");
        lookCount = GL33C.glGetUniformLocation(program, "mmdCanvasLookCount");
        look = GL33C.glGetUniformLocation(program, "mmdCanvasLook");
        palette = GL33C.glGetUniformLocation(program, "mmdDecalPalette");
    }

    /** The instance for the current program, for callers that bind a canvas without one. */
    static synchronized SurfaceCanvasUniforms current() {
        int program = GL33C.glGetInteger(GL33C.GL_CURRENT_PROGRAM);
        if (program == 0) return null;
        SurfaceCanvasUniforms cached = BY_PROGRAM.get(program);
        // A deleted program's name can be reused: re-query when the cached locations no longer match.
        if (cached == null || cached.lookCount != GL33C.glGetUniformLocation(program, "mmdCanvasLookCount")) {
            cached = new SurfaceCanvasUniforms(program);
            BY_PROGRAM.put(program, cached);
        }
        return cached;
    }

    static synchronized void forget() { BY_PROGRAM.clear(); }

    /** Whether the program declares the decal uniforms. */
    public boolean present() { return count >= 0 && center >= 0 && shape >= 0 && color >= 0; }

    /** Whether the program draws canvas mask channels through registry looks. */
    public boolean hasLooks() { return lookCount >= 0 && look >= 0; }

    private boolean isCurrent() { return GL33C.glGetInteger(GL33C.GL_CURRENT_PROGRAM) == program; }

    /** Uploads the channel looks and decal palette when the registry changed since the last upload. */
    public void ensureLooks() {
        int revision = SurfaceChannels.revision();
        if (revision == uploadedRevision || !isCurrent()) return;
        if (lookCount >= 0) {
            float[] looks = SurfaceChannels.lookUniforms();
            GL33C.glUniform1i(lookCount, looks.length / 16);
            if (look >= 0 && looks.length > 0) GL33C.glUniform4fv(look, looks);
        }
        if (palette >= 0) GL33C.glUniform4fv(palette, SurfaceChannels.decalPalette());
        uploadedRevision = revision;
    }

    /** Uploads the decals for the material about to draw; the program must be current. */
    public void upload(SurfaceCanvasClient.Decals decals) {
        if (count < 0 || !isCurrent()) return;
        ensureLooks();
        int n = decals == null || !present() ? 0 : decals.count();
        GL33C.glUniform1i(count, n);
        if (n == 0) return;
        GL33C.glUniform4fv(center, decals.center());
        GL33C.glUniform4fv(shape, decals.shape());
        GL33C.glUniform4fv(color, decals.color());
    }
}
