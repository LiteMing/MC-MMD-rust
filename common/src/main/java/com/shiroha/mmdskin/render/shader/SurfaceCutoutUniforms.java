package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.ObjIntConsumer;
import org.lwjgl.system.MemoryStack;
import net.minecraft.world.entity.Entity;
import static org.lwjgl.opengl.GL33C.*;

/**
 * Binds per-material cutouts for one program. Programs compiled with {@code MMD_CUTOUT_GRID} read a rest-space
 * index grid, so their fragment cost does not grow with the hole count and there is no per-material limit.
 * A program without the grid (or without free texture units for it) falls back to the uniform loop over the
 * first {@link #LEGACY_LIMIT} matching patches. Both packed integers are exactly representable as floats.
 */
final class SurfaceCutoutUniforms {
    static final int LEGACY_LIMIT = 24;
    /** Texture units for our own programs; the Toon canvas uses 11. Iris programs get free units instead. */
    static final int GRID_UNIT = 12, TABLE_UNIT = 13;
    private final int program, count;
    private final int[] centers = new int[LEGACY_LIMIT];
    private final int[] shapes = new int[LEGACY_LIMIT];
    private final int[] edges = new int[LEGACY_LIMIT];
    private final int[] planes = new int[LEGACY_LIMIT];
    private final int onLocation, gridSampler, tableSampler, gridOrigin, gridInvCell, gridSize, gridTime;
    private int gridOn = -1, gridUnit = -1, tableUnit = -1;
    private List<SurfaceCutoutApi.Patch> patches = List.of();
    private List<SurfaceCutoutApi.PathCutout> paths = List.of();
    private final Set<String> affected = new HashSet<>();
    private String model;
    private Entity entity;
    private final SurfaceErosionUniforms erosion;
    private int previousCount = -1, previousGrid = -1;
    private boolean saved, lastGrid;
    private int savedGrid, savedTable;

    SurfaceCutoutUniforms(int program) {
        this(program, -1, -1);
    }

    /** With units, a program that declares the grid uniforms uses the grid path. */
    SurfaceCutoutUniforms(int program, int gridUnit, int tableUnit) {
        this.program = program;
        erosion = new SurfaceErosionUniforms(program);
        count = glGetUniformLocation(program, "mmdCutoutCount");
        for (int i = 0; i < centers.length; i++) {
            centers[i] = glGetUniformLocation(program, "mmdCutoutCenter[" + i + "]");
            shapes[i] = glGetUniformLocation(program, "mmdCutoutShape[" + i + "]");
            edges[i] = glGetUniformLocation(program, "mmdCutoutEdge[" + i + "]");
            planes[i] = glGetUniformLocation(program, "mmdCutoutPlane[" + i + "]");
        }
        onLocation = glGetUniformLocation(program, "mmdCutoutGridOn");
        gridSampler = glGetUniformLocation(program, "mmdCutoutGrid");
        tableSampler = glGetUniformLocation(program, "mmdCutoutTable");
        gridOrigin = glGetUniformLocation(program, "mmdCutoutGridOrigin");
        gridInvCell = glGetUniformLocation(program, "mmdCutoutGridInvCell");
        gridSize = glGetUniformLocation(program, "mmdCutoutGridSize");
        gridTime = glGetUniformLocation(program, "mmdCutoutTime");
        // Shader-pack programs get their units later from freeUnits(); both samplers are plain sampler2D, so the
        // default unit 0 never mixes sampler types in the meantime.
        if (gridUnit >= 0 && tableUnit >= 0) {
            setUnits(gridUnit, tableUnit, true);
            erosion.setUnit(SurfaceErosionUniforms.TEXTURE_UNIT);
        }
    }

    /** Units chosen at draw time, e.g. free units of a shader pack program. Enables the grid path when possible. */
    void setUnits(int gridUnit, int tableUnit) {
        setUnits(gridUnit, tableUnit, gridUnit >= 0 && tableUnit >= 0 && gridUnit != tableUnit);
    }

    private void setUnits(int gridUnit, int tableUnit, boolean enable) {
        if (gridUnit < 0 || tableUnit < 0) return;
        int previous = glGetInteger(GL_CURRENT_PROGRAM);
        if (previous != program) glUseProgram(program);
        if (gridSampler >= 0) glUniform1i(gridSampler, gridUnit);
        if (tableSampler >= 0) glUniform1i(tableSampler, tableUnit);
        if (onLocation >= 0) glUniform1i(onLocation, 0);
        if (previous != program) glUseProgram(previous);
        previousGrid = 0;
        boolean usable = enable && onLocation >= 0 && gridSampler >= 0 && tableSampler >= 0;
        this.gridOn = usable ? onLocation : -1;
        this.gridUnit = usable ? gridUnit : -1;
        this.tableUnit = usable ? tableUnit : -1;
    }

    boolean usesGrid() { return gridOn >= 0; }

    /** True when the last {@link #bind} used the grid; its {@code onBind} slots were then grid table rows. */
    boolean boundGrid() { return lastGrid; }

    void select(List<SurfaceCutoutApi.Patch> patches, String model) {
        select(null, patches, model);
    }

    void select(Entity entity, List<SurfaceCutoutApi.Patch> patches, String model) {
        this.entity = entity;
        this.patches = patches;
        this.model = model;
        this.paths = entity == null ? List.of() : SurfaceCutoutApi.pathsForDraw(entity);
        affected.clear();
        for (var patch : patches) if (patch.model().equals(model)) affected.addAll(patch.materials());
        for (var path : paths) if (path.model().equals(model)) affected.addAll(path.materials());
    }

    int erosionSamplerLocation() { return erosion.samplerLocation(); }
    void setErosionUnit(int unit) { erosion.setUnit(unit); }

    void bind(String material) {
        bind(material, null);
    }

    /**
     * {@code onBind} receives every bound patch with its slot: the uniform array index on the loop path, or
     * the grid table row on the grid path.
     */
    void bind(String material, ObjIntConsumer<SurfaceCutoutApi.Patch> onBind) {
        lastGrid = false;
        erosion.bind(entity, model, material);
        if (count < 0 && gridOn < 0) return;
        if (!affected.contains(material)) {
            setGrid(0);
            setCount(0);
            return;
        }
        if (gridOn >= 0) {
            int active = glGetInteger(GL_ACTIVE_TEXTURE);
            SurfaceCutoutGrid.Grid grid;
            try {
                if (!saved) saveBindings();
                grid = SurfaceCutoutGrid.bind(patches, paths, model, material, gridUnit, tableUnit);
            } finally {
                glActiveTexture(active);
            }
            if (grid != null) {
                glUniform3f(gridOrigin, grid.ox(), grid.oy(), grid.oz());
                glUniform1f(gridInvCell, grid.invCell());
                glUniform3i(gridSize, grid.nx(), grid.ny(), grid.nz());
                // Animated patches grow and glow in the shader against this clock (ticks since the time base).
                if (gridTime >= 0) glUniform1f(gridTime, (float) (SurfaceCutoutApi.now() - SurfaceCutoutApi.timeBase()));
                setGrid(1);
                setCount(0);
                lastGrid = true;
                if (onBind != null) for (int i = 0; i < grid.rows().size(); i++) {
                    var patch = grid.rows().get(i).patch();
                    if (patch != null) onBind.accept(patch, i);
                }
                return;
            }
            setGrid(0);
        }
        if (count < 0) return;
        int n = 0;
        var matchingPaths = new java.util.ArrayList<SurfaceCutoutApi.PathCutout>();
        for (var path : paths) if (path.model().equals(model) && path.materials().contains(material)) matchingPaths.add(path);
        // Shader-pack programs without spare grid samplers retain each stroke as a coarsened continuous polyline.
        int pathSlots = matchingPaths.isEmpty() ? 0 : LEGACY_LIMIT / matchingPaths.size();
        for (var path : matchingPaths) for (var segment : path.segments(pathSlots)) {
            glUniform4f(centers[n], segment.ax(), segment.ay(), segment.az(), -1f);
            glUniform4f(shapes[n], segment.bx(), segment.by(), segment.bz(), segment.halfWidth());
            glUniform2f(edges[n], segment.edgeRgb(), segment.edgeWidth());
            if (planes[n] >= 0) glUniform4f(planes[n], segment.nx(), segment.ny(), segment.nz(),
                    1f / segment.halfThickness());
            n++;
        }
        for (var patch : patches) {
            if (n >= LEGACY_LIMIT) break;
            if (!patch.matches(model, material)) continue;
            glUniform4f(centers[n], patch.x(), patch.y(), patch.z(), patch.strength());
            int seed = (patch.seed() ^ patch.seed() >>> 12 ^ patch.seed() >>> 24) & 4095;
            int jagged = Math.round(patch.jagged() * 4095);
            glUniform4f(shapes[n], 1f / patch.rx(), 1f / patch.ry(), 1f / patch.rz(), seed * 4096 + jagged);
            glUniform2f(edges[n], patch.edgeRgb(), patch.edgeWidth());
            if (planes[n] >= 0) glUniform4f(planes[n], patch.nx(), patch.ny(), patch.nz(),
                    patch.thickness() > 0 ? 1f / patch.thickness() : 0);
            if (onBind != null) onBind.accept(patch, n);
            n++;
        }
        setCount(n);
    }

    /** Clears the uniforms and restores whatever the grid units held before this draw. */
    void clear() {
        erosion.end();
        entity = null;
        setCount(0);
        setGrid(0);
        lastGrid = false;
        patches = List.of();
        paths = List.of();
        affected.clear();
        model = null;
        if (saved) {
            int active = glGetInteger(GL_ACTIVE_TEXTURE);
            glActiveTexture(GL_TEXTURE0 + gridUnit);
            glBindTexture(GL_TEXTURE_2D, savedGrid);
            glActiveTexture(GL_TEXTURE0 + tableUnit);
            glBindTexture(GL_TEXTURE_2D, savedTable);
            glActiveTexture(active);
            saved = false;
        }
    }

    private void saveBindings() {
        glActiveTexture(GL_TEXTURE0 + gridUnit);
        savedGrid = glGetInteger(GL_TEXTURE_BINDING_2D);
        glActiveTexture(GL_TEXTURE0 + tableUnit);
        savedTable = glGetInteger(GL_TEXTURE_BINDING_2D);
        saved = true;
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

    /**
     * Highest texture units that no active sampler of {@code program} uses, skipping {@code skipLocations}.
     * Call after the pack or Iris has assigned its sampler units. Missing units are -1.
     */
    static int[] freeUnits(int program, int wanted, int... skipLocations) {
        boolean[] used = new boolean[glGetInteger(GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS)];
        Arrays.fill(used, 0, Math.min(3, used.length), true);
        try (var stack = MemoryStack.stackPush()) {
            var size = stack.mallocInt(1);
            var type = stack.mallocInt(1);
            int uniforms = glGetProgrami(program, GL_ACTIVE_UNIFORMS);
            for (int i = 0; i < uniforms; i++) {
                String name = glGetActiveUniform(program, i, size, type);
                if (!isSampler(type.get(0))) continue;
                int base = name.indexOf("[0]");
                for (int element = 0; element < size.get(0); element++) {
                    String sampler = base < 0 ? name : name.substring(0, base) + "[" + element + "]" + name.substring(base + 3);
                    int location = glGetUniformLocation(program, sampler);
                    boolean skip = location < 0;
                    for (int s : skipLocations) skip |= location == s;
                    if (skip) continue;
                    int unit = glGetUniformi(program, location);
                    if (unit >= 0 && unit < used.length) used[unit] = true;
                }
            }
        }
        int[] result = new int[wanted];
        Arrays.fill(result, -1);
        int found = 0;
        for (int i = used.length - 1; i >= 3 && found < wanted; i--) if (!used[i]) result[found++] = i;
        return result;
    }

    int gridSamplerLocation() { return gridSampler; }
    int tableSamplerLocation() { return tableSampler; }

    private static boolean isSampler(int type) {
        return switch (type) {
            case GL_SAMPLER_1D, GL_SAMPLER_2D, GL_SAMPLER_3D, GL_SAMPLER_CUBE,
                 GL_SAMPLER_1D_SHADOW, GL_SAMPLER_2D_SHADOW, GL_SAMPLER_2D_RECT, GL_SAMPLER_2D_RECT_SHADOW,
                 GL_SAMPLER_1D_ARRAY, GL_SAMPLER_2D_ARRAY, GL_SAMPLER_BUFFER, GL_SAMPLER_1D_ARRAY_SHADOW,
                 GL_SAMPLER_2D_ARRAY_SHADOW, GL_SAMPLER_CUBE_SHADOW, GL_SAMPLER_2D_MULTISAMPLE, GL_SAMPLER_2D_MULTISAMPLE_ARRAY,
                 GL_INT_SAMPLER_1D, GL_INT_SAMPLER_2D, GL_INT_SAMPLER_3D, GL_INT_SAMPLER_CUBE, GL_INT_SAMPLER_2D_RECT,
                 GL_INT_SAMPLER_1D_ARRAY, GL_INT_SAMPLER_2D_ARRAY, GL_INT_SAMPLER_BUFFER,
                 GL_INT_SAMPLER_2D_MULTISAMPLE, GL_INT_SAMPLER_2D_MULTISAMPLE_ARRAY,
                 GL_UNSIGNED_INT_SAMPLER_1D, GL_UNSIGNED_INT_SAMPLER_2D, GL_UNSIGNED_INT_SAMPLER_3D,
                 GL_UNSIGNED_INT_SAMPLER_CUBE, GL_UNSIGNED_INT_SAMPLER_2D_RECT, GL_UNSIGNED_INT_SAMPLER_1D_ARRAY,
                 GL_UNSIGNED_INT_SAMPLER_2D_ARRAY, GL_UNSIGNED_INT_SAMPLER_BUFFER,
                 GL_UNSIGNED_INT_SAMPLER_2D_MULTISAMPLE, GL_UNSIGNED_INT_SAMPLER_2D_MULTISAMPLE_ARRAY -> true;
            default -> false;
        };
    }
}
