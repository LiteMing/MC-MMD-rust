package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.surface.SurfaceChannels;
import java.util.HashMap;
import java.util.Map;
import org.lwjgl.opengl.GL33C;

/**
 * Per-program uniforms of surface_canvas.glsl besides the canvas sampler and flags: the channel looks and decal
 * palette from {@link SurfaceChannels} (uploaded once per registry revision), and the per-material decals. With
 * units for the decal grid (see {@link #setUnits}) every decal draws through {@link SurfaceDecalGrid}; otherwise the
 * newest 24 preset decals go to the uniform arrays (three vec4 each: center xyz + style + 16 * seed, inverse radii +
 * jaggedness, colour + opacity), without normals or strips.
 */
public final class SurfaceCanvasUniforms {
    private final int program, count, center, shape, color, lookCount, look, palette;
    private final int gridOn, dataSampler, stripSampler, stripTextured, origin, invCell, size, width;
    private int dataUnit = -1, stripUnit = -1, uploadedRevision = -1;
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
        gridOn = GL33C.glGetUniformLocation(program, "mmdDecalGridOn");
        dataSampler = GL33C.glGetUniformLocation(program, "mmdDecalData");
        stripSampler = GL33C.glGetUniformLocation(program, "mmdDecalStripTexture");
        stripTextured = GL33C.glGetUniformLocation(program, "mmdDecalStripTextured");
        origin = GL33C.glGetUniformLocation(program, "mmdDecalGridOrigin");
        invCell = GL33C.glGetUniformLocation(program, "mmdDecalGridInvCell");
        size = GL33C.glGetUniformLocation(program, "mmdDecalGridSize");
        width = GL33C.glGetUniformLocation(program, "mmdDecalDataWidth");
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

    public int dataSamplerLocation() { return dataSampler; }
    public int stripSamplerLocation() { return stripSampler; }

    /**
     * Texture units for the decal grid and the strip texture, e.g. free units of a shader-pack program. A data unit
     * below 0 keeps the uniform fallback; a strip unit below 0 draws strips untextured.
     */
    public void setUnits(int data, int strip) {
        boolean usable = data >= 0 && gridOn >= 0 && dataSampler >= 0 && data != strip;
        dataUnit = usable ? data : -1;
        stripUnit = usable && strip >= 0 && stripSampler >= 0 ? strip : -1;
        int previous = GL33C.glGetInteger(GL33C.GL_CURRENT_PROGRAM);
        if (previous != program) GL33C.glUseProgram(program);
        if (dataSampler >= 0 && dataUnit >= 0) GL33C.glUniform1i(dataSampler, dataUnit);
        if (stripSampler >= 0) GL33C.glUniform1i(stripSampler, stripUnit >= 0 ? stripUnit : (dataUnit >= 0 ? dataUnit : 0));
        if (gridOn >= 0) GL33C.glUniform1i(gridOn, 0);
        if (previous != program) GL33C.glUseProgram(previous);
    }

    public boolean usesGrid() { return dataUnit >= 0; }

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

    /** Uploads the decals for the material about to draw ({@code key} names it for the grid cache). */
    public void upload(SurfaceCanvasClient.DecalSet decals, String key) {
        upload(decals, key, SurfaceDecalGrid.Textures::resolve);
    }

    /** As {@link #upload(SurfaceCanvasClient.DecalSet, String)} with another strip texture source (tests). */
    void upload(SurfaceCanvasClient.DecalSet decals, String key,
                java.util.function.Function<String, SurfaceDecalGrid.StripTexture> textures) {
        if (!isCurrent() || (count < 0 && gridOn < 0)) return;
        ensureLooks();
        if (decals == null || decals.isEmpty() || !present()) {
            setGrid(0);
            if (count >= 0) GL33C.glUniform1i(count, 0);
            return;
        }
        if (dataUnit >= 0) {
            var grid = SurfaceDecalGrid.bind(decals.all(), key, dataUnit, stripUnit, textures);
            if (grid != null) {
                GL33C.glUniform3f(origin, grid.ox(), grid.oy(), grid.oz());
                GL33C.glUniform1f(invCell, grid.invCell());
                GL33C.glUniform3i(size, grid.nx(), grid.ny(), grid.nz());
                GL33C.glUniform1i(width, SurfaceDecalGrid.WIDTH);
                if (stripTextured >= 0) GL33C.glUniform1i(stripTextured, grid.strip() != null ? 1 : 0);
                setGrid(1);
                GL33C.glUniform1i(count, 0);
                return;
            }
        }
        setGrid(0);
        var fallback = decals.fallback();
        GL33C.glUniform1i(count, fallback.count());
        if (fallback.count() == 0) return;
        GL33C.glUniform4fv(center, fallback.center());
        GL33C.glUniform4fv(shape, fallback.shape());
        GL33C.glUniform4fv(color, fallback.color());
    }

    private void setGrid(int value) { if (gridOn >= 0) GL33C.glUniform1i(gridOn, value); }
}
