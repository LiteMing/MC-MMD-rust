package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import java.util.List;
import java.util.function.ObjIntConsumer;
import static org.lwjgl.opengl.GL33C.*;

/**
 * Binds per-material cutouts for one program. Programs compiled with {@code MMD_CUTOUT_GRID} read a rest-space
 * index grid, so their fragment cost does not grow with the hole count. Others (Iris passes, the mending guide)
 * keep the uniform loop over the first {@link #LEGACY_LIMIT} matching patches.
 * Both packed integers are exactly representable as floats.
 */
final class SurfaceCutoutUniforms {
    static final int LEGACY_LIMIT = 24;
    /** Texture units for the grid path; the Toon canvas uses 11. */
    static final int GRID_UNIT = 12, TABLE_UNIT = 13;
    private final int count;
    private final int[] centers = new int[LEGACY_LIMIT];
    private final int[] shapes = new int[LEGACY_LIMIT];
    private final int[] edges = new int[LEGACY_LIMIT];
    private final int gridOn, gridOrigin, gridInvCell, gridSize, gridUnit, tableUnit;
    private List<SurfaceCutoutApi.Patch> patches = List.of();
    private String model;
    private int previousCount = -1, previousGrid = -1;

    SurfaceCutoutUniforms(int program) {
        this(program, -1, -1);
    }

    /** With units, a program that declares the grid uniforms uses the grid path. */
    SurfaceCutoutUniforms(int program, int gridUnit, int tableUnit) {
        count = glGetUniformLocation(program, "mmdCutoutCount");
        for (int i = 0; i < centers.length; i++) {
            centers[i] = glGetUniformLocation(program, "mmdCutoutCenter[" + i + "]");
            shapes[i] = glGetUniformLocation(program, "mmdCutoutShape[" + i + "]");
            edges[i] = glGetUniformLocation(program, "mmdCutoutEdge[" + i + "]");
        }
        int on = gridUnit >= 0 ? glGetUniformLocation(program, "mmdCutoutGridOn") : -1;
        int gridSampler = glGetUniformLocation(program, "mmdCutoutGrid");
        int tableSampler = glGetUniformLocation(program, "mmdCutoutTable");
        gridOrigin = glGetUniformLocation(program, "mmdCutoutGridOrigin");
        gridInvCell = glGetUniformLocation(program, "mmdCutoutGridInvCell");
        gridSize = glGetUniformLocation(program, "mmdCutoutGridSize");
        gridOn = on >= 0 && gridSampler >= 0 && tableSampler >= 0 ? on : -1;
        this.gridUnit = gridUnit;
        this.tableUnit = tableUnit;
        if (gridSampler >= 0 || tableSampler >= 0) {
            // Samplers of different types must never share a unit, even when unused, so assign them up front.
            int previous = glGetInteger(GL_CURRENT_PROGRAM);
            glUseProgram(program);
            if (gridSampler >= 0) glUniform1i(gridSampler, gridUnit >= 0 ? gridUnit : GRID_UNIT);
            if (tableSampler >= 0) glUniform1i(tableSampler, tableUnit >= 0 ? tableUnit : TABLE_UNIT);
            if (on >= 0) glUniform1i(on, 0);
            glUseProgram(previous);
        }
    }

    boolean usesGrid() { return gridOn >= 0; }

    void select(List<SurfaceCutoutApi.Patch> patches, String model) {
        this.patches = patches;
        this.model = model;
    }

    void bind(String material) {
        bind(material, null);
    }

    void bind(String material, ObjIntConsumer<SurfaceCutoutApi.Patch> onBind) {
        if (count < 0) return;
        if (gridOn >= 0 && onBind == null) {
            var grid = SurfaceCutoutGrid.bind(patches, model, material, gridUnit, tableUnit);
            if (grid != null) {
                glUniform3f(gridOrigin, grid.ox(), grid.oy(), grid.oz());
                glUniform1f(gridInvCell, grid.invCell());
                glUniform3i(gridSize, grid.nx(), grid.ny(), grid.nz());
                setGrid(1);
                setCount(0);
                return;
            }
            setGrid(0);
        }
        int n = 0;
        for (var patch : patches) {
            if (n >= LEGACY_LIMIT) break;
            if (!patch.matches(model, material)) continue;
            glUniform4f(centers[n], patch.x(), patch.y(), patch.z(), patch.strength());
            int seed = (patch.seed() ^ patch.seed() >>> 12 ^ patch.seed() >>> 24) & 4095;
            int jagged = Math.round(patch.jagged() * 4095);
            glUniform4f(shapes[n], 1f / patch.rx(), 1f / patch.ry(), 1f / patch.rz(), seed * 4096 + jagged);
            glUniform2f(edges[n], patch.edgeRgb(), patch.edgeWidth());
            if (onBind != null) onBind.accept(patch, n);
            n++;
        }
        setCount(n);
    }

    void clear() {
        setCount(0);
        setGrid(0);
        patches = List.of();
        model = null;
    }

    private void setCount(int value) {
        if (count >= 0 && value != previousCount) {
            glUniform1i(count, value);
            previousCount = value;
        }
    }

    private void setGrid(int value) {
        if (gridOn >= 0 && value != previousGrid) {
            glUniform1i(gridOn, value);
            previousGrid = value;
        }
    }
}
