package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.lwjgl.BufferUtils;
import static org.lwjgl.opengl.GL33C.*;

/**
 * Rest-space index grid of the cutouts on one material. Each cell names up to {@link #SLOTS} patches whose
 * edge band can reach it, so a fragment evaluates at most eight analytic holes whatever the patch count.
 * Eight, not four: a heavy burn stacks a dozen overlapping holes, server fills and island patches on one cell, and
 * the slots keep those that reach deepest anywhere in the cell. With four, a patch that alone covers another corner
 * of the cell was dropped and that cloth was drawn although every CPU check (island cleanup, fragments) had it cut.
 * Patch indices are 16-bit and the cell count has a fixed budget, so memory does not grow with the hole count.
 * The grid is a plain 2D RGBA16 (normalized) texture, column x + y * nx, rows 2z (slots 0-3) and 2z + 1 (slots
 * 4-7), so it is read through a {@code sampler2D}: shader-pack programs leave unassigned samplers on unit 0, where
 * a different sampler type would be invalid.
 */
public final class SurfaceCutoutGrid {
    static final int SLOTS = 8, NONE = 0xffff, MAX_DIM = 64, MAX_CELLS = 65536, CACHE = 48;
    /** Texel rows per z slice: four slots per RGBA16 texel. */
    static final int ROWS_PER_CELL = SLOTS / 4;
    /** Rows of the cutout table; also bounded by GL_MAX_TEXTURE_SIZE. */
    /** Keep every legal path segment alongside the full patch budget. A path is one cut, not a patch per segment. */
    static final int MAX_ROWS = SurfaceCutoutApi.LIMIT
            + SurfaceCutoutApi.PATH_LIMIT * (SurfaceCutoutApi.PATH_POINT_LIMIT - 1);
    static final float MIN_CELL = .05f;
    /** Largest drop of the jagged noise term in {@code mmdCutoutEffective}. */
    static final float NOISE_REACH = .475f;
    /** Floats per table row: center/strength, shape, edge, plane, animation (start, grow, from, cool), glow. */
    static final int ROW = 24;
    /** An animated edge band widens by up to this factor while it glows. */
    static final float EMBER_WIDEN = 1.8f;

    /** A table row is either an existing ellipsoid patch or one segment of a persistent path cut. */
    record Row(SurfaceCutoutApi.Patch patch, SurfaceCutoutApi.CutSegment segment) {}

    /** CPU result: cell indices (x fastest, then y, then z), a three-texel table row per cutout primitive. */
    record Build(float[] origin, float cell, int nx, int ny, int nz, short[] ids, float[] table, int count,
                 List<Row> rows) {
        int at(int x, int y, int z, int slot) {
            return Short.toUnsignedInt(ids[(((z * ny) + y) * nx + x) * SLOTS + slot]);
        }
    }

    /** {@code rows} lists cutout primitives in table order, so callers can attach per-row guide data. */
    record Grid(int texture, int table, float ox, float oy, float oz, float invCell, int nx, int ny, int nz,
                List<Row> rows) {}

    private record Entry(List<SurfaceCutoutApi.Patch> patches, List<SurfaceCutoutApi.PathCutout> paths,
                         Grid grid, double base) {}

    private static final Map<String, Entry> GRIDS = new LinkedHashMap<>(16, .75f, true);
    private static int maxRows = -1, maxWidth = -1;

    private SurfaceCutoutGrid() {}

    static Build build(List<SurfaceCutoutApi.Patch> patches) {
        return build(patches, List.of(), MAX_ROWS);
    }

    static Build build(List<SurfaceCutoutApi.Patch> patches, int limit) {
        return build(patches, List.of(), limit);
    }

    static Build build(List<SurfaceCutoutApi.Patch> patches, List<SurfaceCutoutApi.PathCutout> paths) {
        return build(patches, paths, MAX_ROWS);
    }

    static Build build(List<SurfaceCutoutApi.Patch> patches, List<SurfaceCutoutApi.PathCutout> paths, int limit) {
        var active = new ArrayList<Row>();
        // Path segments must not disappear when round cutouts have already filled the patch budget. Otherwise the
        // guide still draws the cut line, while the material shader receives no row with which to discard it.
        for (var path : paths) {
            for (int i = 0; i < path.segmentCount() && active.size() < limit; i++)
                active.add(new Row(null, path.segment(i)));
        }
        for (var patch : patches) {
            if (patch.strength() > 0 && active.size() < limit) active.add(new Row(patch, null));
        }
        if (active.isEmpty()) return null;
        float[] lo = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};
        float[] hi = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (var row : active) {
            if (row.patch() != null) {
                var p = row.patch();
                float s = (float) Math.sqrt(reach(p));
                float[] c = {p.x(), p.y(), p.z()}, r = {p.rx() * s, p.ry() * s, p.rz() * s};
                for (int a = 0; a < 3; a++) { lo[a] = Math.min(lo[a], c[a] - r[a]); hi[a] = Math.max(hi[a], c[a] + r[a]); }
            } else {
                var s = row.segment();
                float radius = s.halfWidth() + s.edgeWidth() + s.halfThickness();
                float[] a = {s.ax(), s.ay(), s.az()}, b = {s.bx(), s.by(), s.bz()};
                for (int axis = 0; axis < 3; axis++) {
                    lo[axis] = Math.min(lo[axis], Math.min(a[axis], b[axis]) - radius);
                    hi[axis] = Math.max(hi[axis], Math.max(a[axis], b[axis]) + radius);
                }
            }
        }
        float ex = hi[0] - lo[0], ey = hi[1] - lo[1], ez = hi[2] - lo[2];
        float extent = Math.max(ex, Math.max(ey, ez));
        float volume = Math.max(ex, MIN_CELL) * Math.max(ey, MIN_CELL) * Math.max(ez, MIN_CELL);
        float cell = Math.max(MIN_CELL, Math.max(extent / MAX_DIM, (float) Math.cbrt(volume / MAX_CELLS)));
        int nx = dim(ex, cell), ny = dim(ey, cell), nz = dim(ez, cell);
        while ((long) nx * ny * nz > MAX_CELLS) {
            cell *= 1.05f;
            nx = dim(ex, cell); ny = dim(ey, cell); nz = dim(ez, cell);
        }
        short[] ids = new short[nx * ny * nz * SLOTS];
        float[] scores = new float[ids.length];
        Arrays.fill(ids, (short) NONE);
        Arrays.fill(scores, Float.MAX_VALUE);
        float base = (float) SurfaceCutoutApi.timeBase();
        float[] table = new float[active.size() * ROW];
        for (int i = 0; i < active.size(); i++) {
            var row = active.get(i);
            if (row.patch() != null) {
                var p = row.patch();
                float limitD = reach(p), s = (float) Math.sqrt(limitD);
                int x0 = clamp((int) Math.floor((p.x() - p.rx() * s - lo[0]) / cell), nx), x1 = clamp((int) Math.floor((p.x() + p.rx() * s - lo[0]) / cell), nx);
                int y0 = clamp((int) Math.floor((p.y() - p.ry() * s - lo[1]) / cell), ny), y1 = clamp((int) Math.floor((p.y() + p.ry() * s - lo[1]) / cell), ny);
                int z0 = clamp((int) Math.floor((p.z() - p.rz() * s - lo[2]) / cell), nz), z1 = clamp((int) Math.floor((p.z() + p.rz() * s - lo[2]) / cell), nz);
                for (int z = z0; z <= z1; z++) for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) {
                    float dx = (closest(p.x(), lo[0] + x * cell, cell) - p.x()) / p.rx();
                    float dy = (closest(p.y(), lo[1] + y * cell, cell) - p.y()) / p.ry();
                    float dz = (closest(p.z(), lo[2] + z * cell, cell) - p.z()) / p.rz();
                    float d2 = dx * dx + dy * dy + dz * dz;
                    if (d2 >= limitD) continue;
                    if (p.thickness() > 0 && p.planeDistance(lo[0] + (x + .5f) * cell, lo[1] + (y + .5f) * cell,
                            lo[2] + (z + .5f) * cell) > p.thickness() + cell * .8661f) continue;
                    insert(ids, scores, ((z * ny + y) * nx + x) * SLOTS, i, d2 - p.strength());
                }
                writePatch(table, i, p, base);
            } else {
                var s = row.segment();
                float radius = s.halfWidth() + s.edgeWidth() + s.halfThickness();
                int x0 = clamp((int) Math.floor((Math.min(s.ax(), s.bx()) - radius - lo[0]) / cell), nx);
                int x1 = clamp((int) Math.floor((Math.max(s.ax(), s.bx()) + radius - lo[0]) / cell), nx);
                int y0 = clamp((int) Math.floor((Math.min(s.ay(), s.by()) - radius - lo[1]) / cell), ny);
                int y1 = clamp((int) Math.floor((Math.max(s.ay(), s.by()) + radius - lo[1]) / cell), ny);
                int z0 = clamp((int) Math.floor((Math.min(s.az(), s.bz()) - radius - lo[2]) / cell), nz);
                int z1 = clamp((int) Math.floor((Math.max(s.az(), s.bz()) + radius - lo[2]) / cell), nz);
                for (int z = z0; z <= z1; z++) for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) {
                    float cx = lo[0] + (x + .5f) * cell, cy = lo[1] + (y + .5f) * cell, cz = lo[2] + (z + .5f) * cell;
                    float distance = s.distanceToCenterline(cx, cy, cz);
                // Strokes outrank round patches in crowded cells. Rank by projected distance because a cell center
                // may lie just outside a thin surface slab while fragments inside the cell still cross the cut.
                    float score = -1024f + (Float.isFinite(distance) ? distance : 32f);
                    insert(ids, scores, ((z * ny + y) * nx + x) * SLOTS, i, score);
                }
                writeSegment(table, i, s);
            }
        }
        return new Build(lo, cell, nx, ny, nz, ids, table, active.size(), List.copyOf(active));
    }

    private static void writePatch(float[] table, int row, SurfaceCutoutApi.Patch p, float base) {
        int seed = (p.seed() ^ p.seed() >>> 12 ^ p.seed() >>> 24) & 4095;
        int jagged = Math.round(p.jagged() * 4095);
        var animation = p.animation();
        System.arraycopy(new float[]{p.x(), p.y(), p.z(), p.strength(), 1f / p.rx(), 1f / p.ry(), 1f / p.rz(),
                seed * 4096 + jagged, p.edgeRgb(), p.edgeWidth(), 0, 0,
                p.nx(), p.ny(), p.nz(), p.thickness() > 0 ? 1f / p.thickness() : 0,
                animation == null ? 0 : (float) (animation.start() - base), animation == null ? 0 : animation.growTicks(),
                animation == null ? 1 : animation.growFrom(), animation == null ? 0 : animation.coolTicks(),
                animation == null ? 0 : animation.glowLow(), animation == null ? 0 : animation.glowHigh(),
                animation == null ? 0 : animation.glow(), 0}, 0, table, row * ROW, ROW);
    }

    private static void writeSegment(float[] table, int row, SurfaceCutoutApi.CutSegment segment) {
        System.arraycopy(new float[]{segment.ax(), segment.ay(), segment.az(), -1f,
                segment.bx(), segment.by(), segment.bz(), segment.halfWidth(),
                segment.edgeRgb(), segment.edgeWidth(), 0, 0,
                segment.nx(), segment.ny(), segment.nz(), 1f / segment.halfThickness(),
                0, 0, 0, 0, 0, 0, 0, 0}, 0, table, row * ROW, ROW);
    }

    /** Matching patches for one material, built and uploaded once per patch-list revision. Binds both units. */
    static Grid bind(List<SurfaceCutoutApi.Patch> patches, List<SurfaceCutoutApi.PathCutout> paths,
                     String model, String material, int gridUnit, int tableUnit) {
        if (material == null || patches.isEmpty() && paths.isEmpty()) return null;
        String key = System.identityHashCode(patches) + "\u0000" + System.identityHashCode(paths) + "\u0000" + model + "\u0000" + material;
        Entry entry = GRIDS.get(key);
        double base = SurfaceCutoutApi.timeBase();
        // Animation starts are uploaded relative to the time base; a moved base re-uploads the table.
        if (entry == null || entry.patches != patches || entry.paths != paths || entry.base != base) {
            if (entry != null) delete(entry.grid);
            var matching = new ArrayList<SurfaceCutoutApi.Patch>();
            for (var patch : patches) if (patch.matches(model, material)) matching.add(patch);
            var matchingPaths = new ArrayList<SurfaceCutoutApi.PathCutout>();
            for (var path : paths) if (path.model().equals(model) && path.materials().contains(material)) matchingPaths.add(path);
            if (maxRows < 0) {
                maxWidth = glGetInteger(GL_MAX_TEXTURE_SIZE);
                maxRows = Math.min(MAX_ROWS, maxWidth);
            }
            var build = matching.isEmpty() && matchingPaths.isEmpty() ? null : build(matching, matchingPaths, maxRows);
            // The grid is nx * ny texels wide; a GPU below that width keeps the uniform loop.
            if (build != null && build.nx() * build.ny() > maxWidth) build = null;
            entry = new Entry(patches, paths, build == null ? null : upload(build, gridUnit, tableUnit), base);
            GRIDS.put(key, entry);
            evict();
        }
        var grid = entry.grid;
        if (grid != null) {
            int active = glGetInteger(GL_ACTIVE_TEXTURE);
            glActiveTexture(GL_TEXTURE0 + gridUnit);
            glBindTexture(GL_TEXTURE_2D, grid.texture);
            glActiveTexture(GL_TEXTURE0 + tableUnit);
            glBindTexture(GL_TEXTURE_2D, grid.table);
            glActiveTexture(active);
        }
        return grid;
    }

    /** Deletes every uploaded grid, e.g. on resource reload. */
    public static void clear() {
        for (var entry : GRIDS.values()) delete(entry.grid);
        GRIDS.clear();
        maxRows = maxWidth = -1;
    }

    static int cached() { return GRIDS.size(); }

    /** Uploads one signed integer per row into a 1-wide R32I texture on {@code unit}; leaves it bound there. */
    static void uploadColumn(int texture, int unit, int[] values, int count) {
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        withUnpackDefaults(() -> {
            glActiveTexture(GL_TEXTURE0 + unit);
            glBindTexture(GL_TEXTURE_2D, texture);
            nearest(GL_TEXTURE_2D);
            IntBuffer rows = BufferUtils.createIntBuffer(Math.max(1, count)).put(values, 0, Math.max(1, count)).flip();
            glTexImage2D(GL_TEXTURE_2D, 0, GL_R32I, 1, Math.max(1, count), 0, GL_RED_INTEGER, GL_INT, rows);
        });
        glActiveTexture(active);
    }

    private static Grid upload(Build build, int gridUnit, int tableUnit) {
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        int[] textures = new int[2];
        withUnpackDefaults(() -> {
            glActiveTexture(GL_TEXTURE0 + gridUnit);
            textures[0] = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, textures[0]);
            nearest(GL_TEXTURE_2D);
            short[] texels = texels(build);
            ShortBuffer ids = BufferUtils.createShortBuffer(texels.length).put(texels).flip();
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA16, build.nx * build.ny, build.nz * ROWS_PER_CELL, 0, GL_RGBA,
                    GL_UNSIGNED_SHORT, ids);
            glActiveTexture(GL_TEXTURE0 + tableUnit);
            textures[1] = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, textures[1]);
            nearest(GL_TEXTURE_2D);
            FloatBuffer rows = BufferUtils.createFloatBuffer(build.table.length).put(build.table).flip();
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, ROW / 4, build.count, 0, GL_RGBA, GL_FLOAT, rows);
        });
        glActiveTexture(active);
        return new Grid(textures[0], textures[1], build.origin[0], build.origin[1], build.origin[2], 1f / build.cell,
                build.nx, build.ny, build.nz, build.rows);
    }

    /**
     * The cell slots in texture order: row {@code z * ROWS_PER_CELL + k}, column {@code x + y * nx}, holding slots
     * {@code 4k .. 4k + 3} of that cell.
     */
    static short[] texels(Build build) {
        int width = build.nx * build.ny;
        short[] out = new short[build.ids.length];
        for (int z = 0; z < build.nz; z++) for (int k = 0; k < ROWS_PER_CELL; k++) for (int c = 0; c < width; c++)
            System.arraycopy(build.ids, ((z * width) + c) * SLOTS + k * 4, out, (((z * ROWS_PER_CELL + k) * width) + c) * 4, 4);
        return out;
    }

    private static void withUnpackDefaults(Runnable upload) {
        int unpackBuffer = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        int[] params = {GL_UNPACK_ROW_LENGTH, GL_UNPACK_SKIP_ROWS, GL_UNPACK_SKIP_PIXELS, GL_UNPACK_IMAGE_HEIGHT,
                GL_UNPACK_SKIP_IMAGES, GL_UNPACK_ALIGNMENT, GL_UNPACK_SWAP_BYTES};
        int[] saved = new int[params.length];
        for (int i = 0; i < params.length; i++) saved[i] = glGetInteger(params[i]);
        try {
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            for (int i = 0; i < params.length; i++) glPixelStorei(params[i], params[i] == GL_UNPACK_ALIGNMENT ? 4 : 0);
            upload.run();
        } finally {
            for (int i = 0; i < params.length; i++) glPixelStorei(params[i], saved[i]);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
        }
    }

    private static void nearest(int target) {
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        if (target == GL_TEXTURE_3D) glTexParameteri(target, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
        glTexParameteri(target, GL_TEXTURE_MAX_LEVEL, 0);
    }

    private static void evict() {
        Iterator<Entry> it = GRIDS.values().iterator();
        while (GRIDS.size() > CACHE && it.hasNext()) {
            delete(it.next().grid);
            it.remove();
        }
    }

    private static void delete(Grid grid) {
        if (grid == null) return;
        glDeleteTextures(grid.texture);
        glDeleteTextures(grid.table);
    }

    private static float reach(SurfaceCutoutApi.Patch p) {
        var a = p.animation();
        return p.strength() + p.edgeWidth() * (a != null && a.glow() > 0 ? EMBER_WIDEN : 1) + NOISE_REACH;
    }

    private static int dim(float extent, float cell) { return Math.max(1, Math.min(MAX_DIM, (int) Math.ceil(extent / cell))); }

    private static int clamp(int v, int n) { return Math.max(0, Math.min(n - 1, v)); }

    private static float closest(float c, float lo, float cell) { return Math.max(lo, Math.min(lo + cell, c)); }

    /** Keep the {@link #SLOTS} lowest scores, most deeply inside first. */
    private static void insert(short[] ids, float[] scores, int base, int patch, float score) {
        int slot = SLOTS;
        while (slot > 0 && score < scores[base + slot - 1]) slot--;
        if (slot >= SLOTS) return;
        for (int s = SLOTS - 1; s > slot; s--) {
            ids[base + s] = ids[base + s - 1];
            scores[base + s] = scores[base + s - 1];
        }
        ids[base + slot] = (short) patch;
        scores[base + slot] = score;
    }
}
