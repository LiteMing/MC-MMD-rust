package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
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
 * edge band can reach it, so a fragment evaluates at most four analytic holes whatever the patch count.
 */
public final class SurfaceCutoutGrid {
    static final int SLOTS = 4, NONE = 255, MAX_DIM = 64, MAX_PATCHES = 255, CACHE = 48;
    static final float MIN_CELL = .05f;
    /** Largest drop of the jagged noise term in {@code mmdCutoutEffective}. */
    static final float NOISE_REACH = .475f;

    /** CPU result: cell indices (x fastest, then y, then z) and a three-texel table row per patch. */
    record Build(float[] origin, float cell, int nx, int ny, int nz, byte[] ids, float[] table, int count) {
        int at(int x, int y, int z, int slot) {
            return Byte.toUnsignedInt(ids[(((z * ny) + y) * nx + x) * SLOTS + slot]);
        }
    }

    record Grid(int texture, int table, float ox, float oy, float oz, float invCell, int nx, int ny, int nz) {}

    private record Entry(List<SurfaceCutoutApi.Patch> patches, Grid grid) {}

    private static final Map<String, Entry> GRIDS = new LinkedHashMap<>(16, .75f, true);

    private SurfaceCutoutGrid() {}

    static Build build(List<SurfaceCutoutApi.Patch> patches) {
        var active = new ArrayList<SurfaceCutoutApi.Patch>();
        for (var patch : patches) if (patch.strength() > 0 && active.size() < MAX_PATCHES) active.add(patch);
        if (active.isEmpty()) return null;
        float[] lo = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};
        float[] hi = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (var p : active) {
            float s = (float) Math.sqrt(reach(p));
            float[] c = {p.x(), p.y(), p.z()}, r = {p.rx() * s, p.ry() * s, p.rz() * s};
            for (int a = 0; a < 3; a++) { lo[a] = Math.min(lo[a], c[a] - r[a]); hi[a] = Math.max(hi[a], c[a] + r[a]); }
        }
        float extent = Math.max(hi[0] - lo[0], Math.max(hi[1] - lo[1], hi[2] - lo[2]));
        float cell = Math.max(MIN_CELL, extent / MAX_DIM);
        int nx = dim(hi[0] - lo[0], cell), ny = dim(hi[1] - lo[1], cell), nz = dim(hi[2] - lo[2], cell);
        byte[] ids = new byte[nx * ny * nz * SLOTS];
        float[] scores = new float[ids.length];
        Arrays.fill(ids, (byte) NONE);
        Arrays.fill(scores, Float.MAX_VALUE);
        float[] table = new float[active.size() * 12];
        for (int i = 0; i < active.size(); i++) {
            var p = active.get(i);
            float limit = reach(p), s = (float) Math.sqrt(limit);
            int x0 = clamp((int) Math.floor((p.x() - p.rx() * s - lo[0]) / cell), nx), x1 = clamp((int) Math.floor((p.x() + p.rx() * s - lo[0]) / cell), nx);
            int y0 = clamp((int) Math.floor((p.y() - p.ry() * s - lo[1]) / cell), ny), y1 = clamp((int) Math.floor((p.y() + p.ry() * s - lo[1]) / cell), ny);
            int z0 = clamp((int) Math.floor((p.z() - p.rz() * s - lo[2]) / cell), nz), z1 = clamp((int) Math.floor((p.z() + p.rz() * s - lo[2]) / cell), nz);
            for (int z = z0; z <= z1; z++) for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) {
                // Nearest point of the cell box: scaling each axis keeps the box axis-aligned.
                float dx = (closest(p.x(), lo[0] + x * cell, cell) - p.x()) / p.rx();
                float dy = (closest(p.y(), lo[1] + y * cell, cell) - p.y()) / p.ry();
                float dz = (closest(p.z(), lo[2] + z * cell, cell) - p.z()) / p.rz();
                float d2 = dx * dx + dy * dy + dz * dz;
                if (d2 >= limit) continue;
                insert(ids, scores, ((z * ny + y) * nx + x) * SLOTS, i, d2 - p.strength());
            }
            int seed = (p.seed() ^ p.seed() >>> 12 ^ p.seed() >>> 24) & 4095;
            int jagged = Math.round(p.jagged() * 4095);
            System.arraycopy(new float[]{p.x(), p.y(), p.z(), p.strength(), 1f / p.rx(), 1f / p.ry(), 1f / p.rz(),
                    seed * 4096 + jagged, p.edgeRgb(), p.edgeWidth(), 0, 0}, 0, table, i * 12, 12);
        }
        return new Build(lo, cell, nx, ny, nz, ids, table, active.size());
    }

    /** Matching patches for one material, built and uploaded once per patch-list revision. Binds both units. */
    static Grid bind(List<SurfaceCutoutApi.Patch> patches, String model, String material, int gridUnit, int tableUnit) {
        if (material == null || patches.isEmpty()) return null;
        String key = System.identityHashCode(patches) + "\u0000" + model + "\u0000" + material;
        Entry entry = GRIDS.get(key);
        if (entry == null || entry.patches != patches) {
            if (entry != null) delete(entry.grid);
            var matching = new ArrayList<SurfaceCutoutApi.Patch>();
            for (var patch : patches) if (patch.matches(model, material)) matching.add(patch);
            var build = matching.isEmpty() ? null : build(matching);
            entry = new Entry(patches, build == null ? null : upload(build, gridUnit, tableUnit));
            GRIDS.put(key, entry);
            evict();
        }
        var grid = entry.grid;
        if (grid != null) {
            int active = glGetInteger(GL_ACTIVE_TEXTURE);
            glActiveTexture(GL_TEXTURE0 + gridUnit);
            glBindTexture(GL_TEXTURE_3D, grid.texture);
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
    }

    static int cached() { return GRIDS.size(); }

    private static Grid upload(Build build, int gridUnit, int tableUnit) {
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        int unpackBuffer = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        int[] params = {GL_UNPACK_ROW_LENGTH, GL_UNPACK_SKIP_ROWS, GL_UNPACK_SKIP_PIXELS, GL_UNPACK_IMAGE_HEIGHT,
                GL_UNPACK_SKIP_IMAGES, GL_UNPACK_ALIGNMENT, GL_UNPACK_SWAP_BYTES};
        int[] saved = new int[params.length];
        for (int i = 0; i < params.length; i++) saved[i] = glGetInteger(params[i]);
        try {
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            for (int i = 0; i < params.length; i++) glPixelStorei(params[i], params[i] == GL_UNPACK_ALIGNMENT ? 4 : 0);
            glActiveTexture(GL_TEXTURE0 + gridUnit);
            int texture = glGenTextures();
            glBindTexture(GL_TEXTURE_3D, texture);
            nearest(GL_TEXTURE_3D);
            ByteBuffer ids = BufferUtils.createByteBuffer(build.ids.length).put(build.ids).flip();
            glTexImage3D(GL_TEXTURE_3D, 0, GL_RGBA8UI, build.nx, build.ny, build.nz, 0, GL_RGBA_INTEGER, GL_UNSIGNED_BYTE, ids);
            glActiveTexture(GL_TEXTURE0 + tableUnit);
            int table = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, table);
            nearest(GL_TEXTURE_2D);
            FloatBuffer rows = BufferUtils.createFloatBuffer(build.table.length).put(build.table).flip();
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, 3, build.count, 0, GL_RGBA, GL_FLOAT, rows);
            return new Grid(texture, table, build.origin[0], build.origin[1], build.origin[2], 1f / build.cell,
                    build.nx, build.ny, build.nz);
        } finally {
            for (int i = 0; i < params.length; i++) glPixelStorei(params[i], saved[i]);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
            glActiveTexture(active);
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

    private static float reach(SurfaceCutoutApi.Patch p) { return p.strength() + p.edgeWidth() + NOISE_REACH; }

    private static int dim(float extent, float cell) { return Math.max(1, Math.min(MAX_DIM, (int) Math.ceil(extent / cell))); }

    private static int clamp(int v, int n) { return Math.max(0, Math.min(n - 1, v)); }

    private static float closest(float c, float lo, float cell) { return Math.max(lo, Math.min(lo + cell, c)); }

    /** Keep the four lowest scores, most deeply inside first. */
    private static void insert(byte[] ids, float[] scores, int base, int patch, float score) {
        int slot = SLOTS;
        while (slot > 0 && score < scores[base + slot - 1]) slot--;
        if (slot >= SLOTS) return;
        for (int s = SLOTS - 1; s > slot; s--) {
            ids[base + s] = ids[base + s - 1];
            scores[base + s] = scores[base + s - 1];
        }
        ids[base + slot] = (byte) patch;
        scores[base + slot] = score;
    }
}
