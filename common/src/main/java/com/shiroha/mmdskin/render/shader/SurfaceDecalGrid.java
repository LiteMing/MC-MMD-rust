package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.surface.Decal;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.lwjgl.BufferUtils;
import static org.lwjgl.opengl.GL33C.*;

/**
 * Rest-space index grid of one material's decals, in a single RGBA32F texture read with texelFetch: first two
 * texels per cell naming up to {@link #SLOTS} decals (row offset + 1, 0 = none, oldest first so they composite in
 * order), then the decal rows. A fragment evaluates at most eight decals whatever the count. When more reach a
 * cell, the oldest gives way; when that one is a gap-filling strip or a derived fill ({@link Decal#fillGaps} not
 * 0, layers of one covering), the one of those whose line passes farthest from the cell gives way instead, so a
 * crowd of overlapping wraps does not lose the band that covers the cell for one that barely reaches it. Strips
 * may sample one texture per material draw: the newest strip's; strips naming another texture draw untextured.
 */
public final class SurfaceDecalGrid {
    static final int SLOTS = 8, MAX_DIM = 48, MAX_CELLS = 32768, CACHE = 48, WIDTH = 1024;
    static final int PRESET_ROW = 4, STRIP_HEAD = 5;
    static final float MIN_CELL = .05f;
    /** Units of the Toon program: 14 is free there (11 canvas, 12-13 cutouts, 15 erosion); 16 needs a GPU with more than 16. */
    public static final int TOON_DATA_UNIT = 14, TOON_STRIP_UNIT = 16;

    /** A texture a strip can sample: GL name and size in texels. */
    public record StripTexture(int id, int width, int height) {}

    /** CPU result. {@code texels} holds RGBA floats, {@code count} texels in use. */
    record Build(float ox, float oy, float oz, float cell, int nx, int ny, int nz, float[] texels, int count, boolean textured) {
        int slot(int x, int y, int z, int k) {
            return (int) texels[((((z * ny) + y) * nx + x) * 2) * 4 + k];
        }
    }

    record Grid(int texture, StripTexture strip, float ox, float oy, float oz, float invCell, int nx, int ny, int nz) {}

    private record Entry(List<Decal> decals, Grid grid) {}

    private static final Map<String, Entry> GRIDS = new LinkedHashMap<>(16, .75f, true);
    /** Units this class bound since the last {@link #restore}, with what they held before. */
    private static final Map<Integer, Integer> SAVED = new HashMap<>();
    /** Off while a caller that puts its units back itself binds (the guide capture). */
    private static boolean saving = true;

    private SurfaceDecalGrid() {}

    /** Conservative rest-space reach of a decal around its points. */
    static float reach(Decal d) {
        if (d.isStrip()) return (float) (d.halfWidth() * 1.05 + 0.02);
        return (float) (Math.max(d.rx(), Math.max(d.ry(), d.rz())) * (1.15 + 0.5 * d.jagged()));
    }

    static Build build(List<Decal> decals, String texture, StripTexture size) {
        if (decals.isEmpty()) return null;
        float[] lo = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE}, hi = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (var d : decals) {
            float r = reach(d);
            float[] p = d.isStrip() ? d.points() : new float[]{(float) d.x(), (float) d.y(), (float) d.z()};
            for (int i = 0; i < p.length; i += 3) for (int a = 0; a < 3; a++) {
                lo[a] = Math.min(lo[a], p[i + a] - r);
                hi[a] = Math.max(hi[a], p[i + a] + r);
            }
        }
        float ex = hi[0] - lo[0], ey = hi[1] - lo[1], ez = hi[2] - lo[2];
        float volume = Math.max(ex, MIN_CELL) * Math.max(ey, MIN_CELL) * Math.max(ez, MIN_CELL);
        float cell = Math.max(MIN_CELL, Math.max(Math.max(ex, Math.max(ey, ez)) / MAX_DIM, (float) Math.cbrt(volume / MAX_CELLS)));
        int nx = dim(ex, cell), ny = dim(ey, cell), nz = dim(ez, cell);
        while ((long) nx * ny * nz > MAX_CELLS) { cell *= 1.05f; nx = dim(ex, cell); ny = dim(ey, cell); nz = dim(ez, cell); }
        int cells = nx * ny * nz;
        int rows = 0;
        for (var d : decals) rows += d.isStrip() ? STRIP_HEAD + 2 * d.pointCount() : PRESET_ROW;
        int count = cells * 2 + rows;
        float[] texels = new float[count * 4];
        int[] filled = new int[cells];
        // Per slot: how far the named decal's line passes from the cell centre, and whether it is a covering layer.
        float[] distance = new float[cells * SLOTS];
        boolean[] covering = new boolean[cells * SLOTS];
        int base = cells * 2;
        boolean textured = false;
        for (var d : decals) {
            int row = base;
            base += write(d, texels, row, texture, size);
            textured |= d.isStrip() && texture != null && texture.equals(d.texture());
            float r = reach(d);
            boolean layer = d.isStrip() && d.fillGaps() != 0;
            if (d.isStrip()) {
                float[] p = d.points();
                for (int i = 0; i + 5 < p.length; i += 3)
                    mark(texels, filled, distance, covering, layer, row, lo, cell, nx, ny, nz,
                            p[i], p[i + 1], p[i + 2], p[i + 3], p[i + 4], p[i + 5], r);
            } else {
                float x = (float) d.x(), y = (float) d.y(), z = (float) d.z();
                mark(texels, filled, distance, covering, false, row, lo, cell, nx, ny, nz, x, y, z, x, y, z, r);
            }
        }
        return new Build(lo[0], lo[1], lo[2], cell, nx, ny, nz, texels, count, textured);
    }

    /** Names {@code row} in every cell within {@code r} of segment a-b. A full cell drops a decal (see the class). */
    private static void mark(float[] texels, int[] filled, float[] distance, boolean[] covering, boolean layer, int row,
                             float[] lo, float cell, int nx, int ny, int nz,
                             float ax, float ay, float az, float bx, float by, float bz, float r) {
        int x0 = clamp((int) Math.floor((Math.min(ax, bx) - r - lo[0]) / cell), nx), x1 = clamp((int) Math.floor((Math.max(ax, bx) + r - lo[0]) / cell), nx);
        int y0 = clamp((int) Math.floor((Math.min(ay, by) - r - lo[1]) / cell), ny), y1 = clamp((int) Math.floor((Math.max(ay, by) + r - lo[1]) / cell), ny);
        int z0 = clamp((int) Math.floor((Math.min(az, bz) - r - lo[2]) / cell), nz), z1 = clamp((int) Math.floor((Math.max(az, bz) + r - lo[2]) / cell), nz);
        float abx = bx - ax, aby = by - ay, abz = bz - az, length2 = abx * abx + aby * aby + abz * abz;
        float limit = r + cell * .8661f;
        for (int z = z0; z <= z1; z++) for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) {
            float cx = lo[0] + (x + .5f) * cell, cy = lo[1] + (y + .5f) * cell, cz = lo[2] + (z + .5f) * cell;
            float t = length2 > 1e-12f ? Math.max(0, Math.min(1, ((cx - ax) * abx + (cy - ay) * aby + (cz - az) * abz) / length2)) : 0;
            float dx = cx - (ax + abx * t), dy = cy - (ay + aby * t), dz = cz - (az + abz * t);
            float d2 = dx * dx + dy * dy + dz * dz;
            if (d2 > limit * limit) continue;
            float away = (float) Math.sqrt(d2);
            int index = (z * ny + y) * nx + x, at = index * 8;
            float value = row + 1;
            int n = filled[index];
            // A strip's segments revisit cells: name it once, at its nearest pass.
            if (n > 0 && texels[at + n - 1] == value) {
                distance[index * SLOTS + n - 1] = Math.min(distance[index * SLOTS + n - 1], away);
                continue;
            }
            if (n == SLOTS) {
                int drop = 0;
                if (covering[index * SLOTS]) {
                    // Among the covering layers here (the newcomer too), the farthest gives way.
                    float farthest = layer ? away : -1;
                    drop = layer ? SLOTS : -1;
                    for (int k = 0; k < SLOTS; k++) {
                        if (covering[index * SLOTS + k] && distance[index * SLOTS + k] > farthest) {
                            farthest = distance[index * SLOTS + k];
                            drop = k;
                        }
                    }
                    if (drop == SLOTS) continue;
                }
                int tail = SLOTS - 1 - drop;
                System.arraycopy(texels, at + drop + 1, texels, at + drop, tail);
                System.arraycopy(distance, index * SLOTS + drop + 1, distance, index * SLOTS + drop, tail);
                System.arraycopy(covering, index * SLOTS + drop + 1, covering, index * SLOTS + drop, tail);
                texels[at + SLOTS - 1] = value;
                distance[index * SLOTS + SLOTS - 1] = away;
                covering[index * SLOTS + SLOTS - 1] = layer;
            } else {
                texels[at + n] = value;
                distance[index * SLOTS + n] = away;
                covering[index * SLOTS + n] = layer;
                filled[index] = n + 1;
            }
        }
    }

    /** Writes the decal's row at texel {@code at}; returns its texel count. */
    private static int write(Decal d, float[] t, int at, String texture, StripTexture size) {
        int seed = Math.floorMod(d.seed(), 1 << 19), i = at * 4;
        int rgb = d.rgb();
        float r = ((rgb >> 16) & 255) / 255f, g = ((rgb >> 8) & 255) / 255f, b = (rgb & 255) / 255f;
        if (!d.isStrip()) {
            put(t, i, (float) d.x(), (float) d.y(), (float) d.z(), d.style() + 16f * seed);
            put(t, i + 4, 1f / (float) d.rx(), 1f / (float) d.ry(), 1f / (float) d.rz(), (float) d.jagged());
            put(t, i + 8, r, g, b, (float) d.opacity());
            float[] n = d.normal();
            put(t, i + 12, n.length == 3 ? n[0] : 0, n.length == 3 ? n[1] : 0, n.length == 3 ? n[2] : 0, (float) d.relief());
            return PRESET_ROW;
        }
        float[] p = d.points(), pn = d.pointNormals();
        int points = d.pointCount();
        boolean textured = texture != null && texture.equals(d.texture()) && size != null;
        float[] uv = d.uv();
        put(t, i, p[0], p[1], p[2], Decal.STRIP + 16f * seed);
        put(t, i + 4, (float) d.halfWidth(), points, (float) d.relief(), textured ? 1 : 0);
        put(t, i + 8, r, g, b, (float) d.opacity());
        float tile = 1;
        if (textured) {
            put(t, i + 12, uv[0], uv[1], uv[2], uv[3]);
            // One repeat of the texture region along the band keeps its aspect at this band width.
            tile = (float) (2 * d.halfWidth() * ((uv[2] - uv[0]) * size.width()) / ((uv[3] - uv[1]) * size.height()));
        }
        float length = 0;
        for (int k = 0; k < points; k++) {
            if (k > 0) {
                float dx = p[k*3] - p[k*3-3], dy = p[k*3+1] - p[k*3-2], dz = p[k*3+2] - p[k*3-1];
                length += (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            }
            put(t, i + (STRIP_HEAD + 2 * k) * 4, p[k*3], p[k*3+1], p[k*3+2], length);
            put(t, i + (STRIP_HEAD + 2 * k + 1) * 4, pn[k*3], pn[k*3+1], pn[k*3+2], 0);
        }
        put(t, i + 16, Math.max(tile, 1e-3f), length, 0, 0);
        return STRIP_HEAD + 2 * points;
    }

    private static void put(float[] t, int i, float a, float b, float c, float d) { t[i] = a; t[i+1] = b; t[i+2] = c; t[i+3] = d; }
    private static int dim(float extent, float cell) { return Math.max(1, (int) Math.ceil(Math.max(extent, 1e-4f) / cell)); }
    private static int clamp(int v, int n) { return Math.max(0, Math.min(n - 1, v)); }

    /** The texture the newest textured strip names, or null. */
    static String stripTexture(List<Decal> decals) {
        for (int i = decals.size() - 1; i >= 0; i--) if (decals.get(i).isStrip() && decals.get(i).texture() != null) return decals.get(i).texture();
        return null;
    }

    /**
     * Builds (once per decal list), uploads and binds this material's grid on {@code dataUnit} and its strip texture
     * on {@code stripUnit} (-1: strips draw untextured). Null when there is nothing to draw or it does not fit.
     */
    static Grid bind(List<Decal> decals, String key, int dataUnit, int stripUnit, Function<String, StripTexture> textures) {
        if (decals.isEmpty() || dataUnit < 0) return null;
        Entry entry = GRIDS.get(key);
        if (entry == null || entry.decals != decals) {
            if (entry != null) delete(entry.grid);
            String texture = stripUnit >= 0 ? stripTexture(decals) : null;
            StripTexture strip = texture == null ? null : textures.apply(texture);
            var build = build(decals, strip == null ? null : texture, strip);
            entry = new Entry(decals, build == null ? null : upload(build, dataUnit, build.textured() ? strip : null));
            GRIDS.put(key, entry);
            while (GRIDS.size() > CACHE) {
                var eldest = GRIDS.entrySet().iterator().next();
                delete(eldest.getValue().grid);
                GRIDS.remove(eldest.getKey());
            }
        }
        var grid = entry.grid;
        if (grid == null) return null;
        bindUnit(dataUnit, grid.texture);
        if (stripUnit >= 0 && grid.strip != null) bindUnit(stripUnit, grid.strip.id());
        return grid;
    }

    private static Grid upload(Build b, int unit, StripTexture strip) {
        int height = (b.count() + WIDTH - 1) / WIDTH;
        if (height > glGetInteger(GL_MAX_TEXTURE_SIZE)) return null;
        FloatBuffer data = BufferUtils.createFloatBuffer(WIDTH * height * 4);
        data.put(b.texels(), 0, b.count() * 4);
        data.position(0);
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0 + unit);
        int previous = glGetInteger(GL_TEXTURE_BINDING_2D);
        int texture = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, texture);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 0);
        int alignment = glGetInteger(GL_UNPACK_ALIGNMENT), rowLength = glGetInteger(GL_UNPACK_ROW_LENGTH);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, WIDTH, height, 0, GL_RGBA, GL_FLOAT, data);
        glPixelStorei(GL_UNPACK_ALIGNMENT, alignment);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, rowLength);
        glBindTexture(GL_TEXTURE_2D, previous);
        glActiveTexture(active);
        return new Grid(texture, strip, b.ox(), b.oy(), b.oz(), 1f / b.cell(), b.nx(), b.ny(), b.nz());
    }

    private static void bindUnit(int unit, int texture) {
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0 + unit);
        if (saving && !SAVED.containsKey(unit)) SAVED.put(unit, glGetInteger(GL_TEXTURE_BINDING_2D));
        glBindTexture(GL_TEXTURE_2D, texture);
        glActiveTexture(active);
    }

    /** Runs {@code bind} without recording the units for {@link #restore}: the caller restores them. */
    static void withoutSaving(Runnable bind) {
        boolean was = saving;
        saving = false;
        try {
            bind.run();
        } finally {
            saving = was;
        }
    }

    /** Puts back what the units this class bound held before; call once the model's draw is done. */
    public static void restore() {
        if (SAVED.isEmpty()) return;
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        for (var e : SAVED.entrySet()) {
            glActiveTexture(GL_TEXTURE0 + e.getKey());
            glBindTexture(GL_TEXTURE_2D, e.getValue());
        }
        SAVED.clear();
        glActiveTexture(active);
    }

    private static void delete(Grid grid) { if (grid != null) glDeleteTextures(grid.texture); }

    /** Deletes every uploaded grid, e.g. on resource reload. */
    public static void clear() {
        for (var e : GRIDS.values()) delete(e.grid);
        GRIDS.clear();
    }

    /** Forgets resolved strip textures (their GL names change when resource packs reload). */
    public static void clearTextures() { Textures.clear(); }

    static int cached() { return GRIDS.size(); }

    /** Strip textures from the resource packs, resolved on the render thread; a missing one stays untextured. */
    static final class Textures {
        private static final Map<String, StripTexture> RESOLVED = new HashMap<>();
        private static final StripTexture MISSING = new StripTexture(0, 0, 0);

        static StripTexture resolve(String location) {
            var cached = RESOLVED.get(location);
            if (cached == null) {
                cached = load(location);
                RESOLVED.put(location, cached);
            }
            return cached == MISSING ? null : cached;
        }

        private static StripTexture load(String location) {
            try {
                var id = net.minecraft.resources.ResourceLocation.tryParse(location);
                var mc = net.minecraft.client.Minecraft.getInstance();
                if (id == null || mc.getResourceManager().getResource(id).isEmpty()) return MISSING;
                int name = mc.getTextureManager().getTexture(id).getId();
                int active = glGetInteger(GL_ACTIVE_TEXTURE);
                glActiveTexture(GL_TEXTURE0);
                int previous = glGetInteger(GL_TEXTURE_BINDING_2D);
                glBindTexture(GL_TEXTURE_2D, name);
                int width = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_WIDTH);
                int height = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_HEIGHT);
                glBindTexture(GL_TEXTURE_2D, previous);
                glActiveTexture(active);
                return width > 0 && height > 0 ? new StripTexture(name, width, height) : MISSING;
            } catch (RuntimeException | LinkageError unavailable) {
                return MISSING;
            }
        }

        static void clear() { RESOLVED.clear(); }
    }

    /** All rows in order, for tests. */
    static List<Integer> rows(Build b) {
        var out = new ArrayList<Integer>();
        int cells = b.nx() * b.ny() * b.nz();
        for (int i = cells * 2; i < b.count(); ) {
            out.add(i);
            int style = (int) (b.texels()[i * 4 + 3] - 16 * Math.floor(b.texels()[i * 4 + 3] / 16) + .5f);
            i += style == Decal.STRIP ? STRIP_HEAD + 2 * (int) b.texels()[(i + 1) * 4 + 1] : PRESET_ROW;
        }
        return out;
    }
}
