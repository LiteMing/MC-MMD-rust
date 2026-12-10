package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.player.render.PlayerBoneRenderFrame;
import com.shiroha.mmdskin.render.shader.SurfaceCanvasClient;
import com.shiroha.mmdskin.surface.Decal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.world.entity.LivingEntity;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4d;

/**
 * Small gaps between strips that ask for it ({@link Decal#fillGaps} above 0) are drawn over in their look, at mesh
 * precision, the way {@link SurfaceCutoutIslands} finds floating cloth. Whenever an entity model's decals change,
 * a worker thread takes the rest mesh of each material such strips lie on and tests, with the shader's own strip
 * coverage ({@link #across}), the triangle centres, welded corners and edge midpoints. Uncovered samples join their
 * triangles into patches (through a shared uncovered corner or edge midpoint). A patch is a gap when its uncovered
 * area (each triangle's area times its share of uncovered samples) is at most the largest {@code fillGaps} of the
 * material's strips and it reaches neither an open edge of the mesh (one no triangle of any material continues)
 * nor skin away from the strips. An edge where the material meets another one closes a patch like a covered rim:
 * the strips wrap up to a nail or a sleeve. Each gap is covered by short derived strips ({@link Decal#GAP_FILL})
 * with the texture, uv, colour, opacity and relief of the nearest strip, as wide as it where no other uncovered
 * skin lies within reach, narrower where some does.
 *
 * <p>The fills draw just before the material's oldest gap-filling strip: above older marks (wounds under the
 * wrap), below every strip, so they show only inside the gaps. They are covering layers to the decal grid, which
 * makes the farthest of those give way in a crowded cell (see SurfaceDecalGrid). At most {@link #MAX_FILLS} per
 * entity model, largest gaps first. Until a new result lands, the previous fills whose source strip is still
 * there stay; fills of removed strips never come back.
 */
public final class SurfaceDecalGaps {
    static final int MAX_FILLS = 256;
    /** A strip covers where its shader coverage is full: inside this share of the half width (before the soft rim). */
    public static final float COVER = 0.96f;
    /** Strips this transparent do not hide the skin and enclose nothing. */
    static final double MIN_OPACITY = 0.5;
    /** Skin farther than this beyond any strip's reach counts as open skin (and is never sampled). */
    static final float REGION_CELL = 0.5f, REGION_PAD = 0.5f;
    /** A fill gathers uncovered samples near its first one in this slab of its plane. */
    static final float FILL_SLAB = 0.1f, MARGIN = 0.02f, CLEAR = 0.015f, MIN_HALF_WIDTH = 0.02f;
    private static final Logger LOGGER = LogManager.getLogger();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        var thread = new Thread(r, "MmdSkin-DecalGaps");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    private record Key(UUID entity, String model) {}

    /** Fills per material (and all of them for "*"), with the strip each one copies. */
    record Result(Map<String, List<Decal>> byMaterial, List<Decal> all, Map<Decal, Decal> sourceOf) {
        static final Result EMPTY = new Result(Map.of(), List.of(), Map.of());

        static Result of(Map<String, List<Decal>> byMaterial, Map<Decal, Decal> sourceOf) {
            if (byMaterial.isEmpty()) return EMPTY;
            var all = new ArrayList<Decal>();
            var copy = new HashMap<String, List<Decal>>();
            for (var e : byMaterial.entrySet()) { copy.put(e.getKey(), List.copyOf(e.getValue())); all.addAll(e.getValue()); }
            return new Result(Map.copyOf(copy), List.copyOf(all), Collections.unmodifiableMap(new IdentityHashMap<>(sourceOf)));
        }

        /** The fills whose source strip is among {@code kept}. */
        Result keeping(Set<Decal> kept) {
            if (all.isEmpty()) return this;
            var byMat = new HashMap<String, List<Decal>>();
            var sources = new IdentityHashMap<Decal, Decal>();
            for (var e : byMaterial.entrySet()) for (Decal fill : e.getValue()) {
                Decal source = sourceOf.get(fill);
                if (source == null || !kept.contains(source)) continue;
                byMat.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(fill);
                sources.put(fill, source);
            }
            return byMat.isEmpty() ? EMPTY : of(byMat, sources);
        }
    }

    /**
     * Per entity model: the decal lists last seen (by identity) and their opted strips; the pass in flight (a token,
     * null when none); whether {@code result} belongs to those strips; and what the shaders draw now.
     */
    private static final class State {
        List<Decal> synced, preview, opted;
        Object job;
        boolean computed;
        Result shown = Result.EMPTY, result = Result.EMPTY;

        boolean settled() { return computed || job != null; }
    }

    private static final Map<Key, State> STATES = new LinkedHashMap<>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Key, State> eldest) { return size() > 64; }
    };

    private SurfaceDecalGaps() {}

    /**
     * Called once a model's world draw is recorded (so its rest mesh can be read): schedules a new fill pass when
     * the entity model's decals changed. Cheap otherwise.
     */
    public static void observe(LivingEntity entity, String model) {
        if (entity == null || model == null) return;
        UUID id = entity.getUUID();
        List<Decal> synced = SurfaceCanvasClient.syncedDecals(id, model), preview = SurfaceCanvasClient.previewDecals(id, model);
        var key = new Key(id, model);
        State state;
        synchronized (STATES) {
            state = STATES.get(key);
            if (state == null) {
                if (!anyOpted(synced) && !anyOpted(preview)) return;
                state = new State();
                STATES.put(key, state);
            }
        }
        synchronized (state) {
            if (state.synced == synced && state.preview == preview && state.settled()) return;
        }
        List<Decal> opted = opted(synced, preview);
        synchronized (state) {
            // Another stroke rebuilt the lists but the strips are the same: keep the result (or the pass in flight).
            if (state.opted != null && state.opted.equals(opted) && state.settled()) {
                state.synced = synced;
                state.preview = preview;
                return;
            }
            if (opted.isEmpty()) {
                state.synced = synced;
                state.preview = preview;
                state.opted = opted;
                state.job = null;
                state.computed = true;
                state.result = state.shown = Result.EMPTY;
                return;
            }
        }
        var draw = PlayerBoneRenderFrame.copySurfaceDraw(entity, model, new Matrix4d());
        // Not drawn in this pass yet: try again on a later call.
        if (draw == null) return;
        var api = NativeFunc.GetInst();
        var mesh = ClothFragmentApi.restMesh(api, draw);
        if (mesh == null) return;
        var byMaterial = new LinkedHashMap<String, List<Decal>>();
        for (Decal d : opted) byMaterial.computeIfAbsent(d.material(), k -> new ArrayList<>()).add(d);
        var ranges = new HashMap<String, List<int[]>>();
        for (long i = 0, n = api.GetSubMeshCount(draw.handle()); i < n; i++) {
            String name = api.GetMaterialName(draw.handle(), api.GetSubMeshMaterialID(draw.handle(), i));
            if (!byMaterial.containsKey(name)) continue;
            int first = api.GetSubMeshBeginIndex(draw.handle(), i);
            ranges.computeIfAbsent(name, k -> new ArrayList<>()).add(new int[]{first, first + api.GetSubMeshVertexCount(draw.handle(), i)});
        }
        var job = new Object();
        final State owner = state;
        synchronized (state) {
            state.synced = synced;
            state.preview = preview;
            state.opted = opted;
            state.job = job;
            state.computed = false;
            // Until the new result lands: the old fills whose strip is still there.
            state.shown = state.result.keeping(new HashSet<>(opted));
        }
        WORKER.execute(() -> {
            synchronized (owner) { if (owner.job != job) return; }
            long start = System.nanoTime();
            Result result;
            try {
                var fills = new LinkedHashMap<String, List<Decal>>();
                var sources = new IdentityHashMap<Decal, Decal>();
                int left = MAX_FILLS;
                for (var e : byMaterial.entrySet()) {
                    var r = ranges.get(e.getKey());
                    if (r == null || left <= 0) continue;
                    var out = new ArrayList<Decal>();
                    left -= fill(topology(mesh, e.getKey(), r.toArray(int[][]::new)), e.getValue(), left, out, sources);
                    if (!out.isEmpty()) fills.put(e.getKey(), out);
                }
                result = Result.of(fills, sources);
            } catch (RuntimeException failure) {
                LOGGER.debug("Decal gap fill failed", failure);
                result = Result.EMPTY;
            }
            if (LOGGER.isDebugEnabled())
                LOGGER.debug("Decal gaps over {} strips: {} fills in {} ms", opted.size(), result.all().size(),
                        String.format("%.1f", (System.nanoTime() - start) / 1e6));
            synchronized (owner) {
                if (owner.job != job) return;
                owner.job = null;
                owner.computed = true;
                owner.result = owner.shown = result;
            }
        });
    }

    /** The derived fills of a material ("*": all), the same list while nothing changes; never null. */
    public static List<Decal> fills(UUID entity, String model, String material) {
        if (entity == null || model == null) return List.of();
        State state;
        synchronized (STATES) { state = STATES.get(new Key(entity, model)); }
        if (state == null) return List.of();
        synchronized (state) {
            return "*".equals(material) ? state.shown.all() : state.shown.byMaterial().getOrDefault(material, List.of());
        }
    }

    public static void forget(UUID entity) {
        synchronized (STATES) { STATES.keySet().removeIf(key -> key.entity.equals(entity)); }
    }

    public static void clear() {
        synchronized (STATES) { STATES.clear(); }
        synchronized (TOPOLOGY) { TOPOLOGY.clear(); }
    }

    private static boolean anyOpted(List<Decal> decals) {
        for (Decal d : decals) if (d.fillsGaps()) return true;
        return false;
    }

    /** Strips that ask for gap filling and hide the skin, in order; a "*" material names no mesh and is left out. */
    static List<Decal> opted(List<Decal> synced, List<Decal> preview) {
        var out = new ArrayList<Decal>();
        for (var list : List.of(synced, preview)) for (Decal d : list)
            if (d.fillsGaps() && d.opacity() >= MIN_OPACITY && !"*".equals(d.material())) out.add(d);
        return List.copyOf(out);
    }

    private record TopologyKey(ClothFragmentApi.RestMesh mesh, String material) {
        @Override public boolean equals(Object o) { return o instanceof TopologyKey k && k.mesh == mesh && k.material.equals(material); }
        @Override public int hashCode() { return System.identityHashCode(mesh) * 31 + material.hashCode(); }
    }
    private static final Map<TopologyKey, Topology> TOPOLOGY = new LinkedHashMap<>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<TopologyKey, Topology> eldest) { return size() > 24; }
    };

    private static Topology topology(ClothFragmentApi.RestMesh mesh, String material, int[][] ranges) {
        var key = new TopologyKey(mesh, material);
        synchronized (TOPOLOGY) {
            var cached = TOPOLOGY.get(key);
            if (cached != null) return cached;
        }
        var built = Topology.of(mesh.positions(), mesh.indices(), ranges);
        synchronized (TOPOLOGY) { TOPOLOGY.put(key, built); }
        return built;
    }

    /**
     * One material's triangles over welded vertices (by position: UV seams split them in the index buffer): corner
     * and edge ids, centres, unit normals and areas; welded vertex and edge midpoint positions with averaged normals;
     * and which edges are open (no triangle of the whole mesh continues them) and which vertices lie on one.
     */
    record Topology(int count, int[] corners, int[] sides, float[] center, float[] normal, float[] area,
                    float[] vertex, float[] vertexNormal, float[] mid, float[] midNormal,
                    boolean[] openEdge, boolean[] openVertex) {
        int vertices() { return vertex.length / 3; }
        int edges() { return mid.length / 3; }

        static Topology of(float[] p, int[] indices, int[][] ranges) {
            int n = p.length / 3;
            int[] weld = new int[n];
            var ids = new HashMap<Long, Integer>();
            for (int v = 0; v < n; v++) {
                long key = (Math.round(p[v*3] * 2000) & 0x1fffffL) << 42 | (Math.round(p[v*3+1] * 2000) & 0x1fffffL) << 21
                        | (Math.round(p[v*3+2] * 2000) & 0x1fffffL);
                Integer id = ids.putIfAbsent(key, ids.size());
                weld[v] = id == null ? ids.size() - 1 : id;
            }
            int[] local = new int[ids.size()];
            Arrays.fill(local, -1);
            var vertexList = new ArrayList<float[]>();
            var tris = new ArrayList<int[]>();
            for (int[] r : ranges) for (int i = r[0]; i + 2 < Math.min(r[1], indices.length); i += 3) {
                int a = indices[i], b = indices[i+1], c = indices[i+2];
                if (a < 0 || b < 0 || c < 0 || a >= n || b >= n || c >= n) continue;
                int ga = weld[a], gb = weld[b], gc = weld[c];
                if (ga == gb || gb == gc || ga == gc) continue;
                int[] corner = new int[3];
                int[] source = {a, b, c}, global = {ga, gb, gc};
                for (int k = 0; k < 3; k++) {
                    if (local[global[k]] < 0) {
                        local[global[k]] = vertexList.size();
                        int s = source[k] * 3;
                        vertexList.add(new float[]{p[s], p[s+1], p[s+2], global[k]});
                    }
                    corner[k] = local[global[k]];
                }
                tris.add(corner);
            }
            int count = tris.size(), vertices = vertexList.size();
            float[] vertex = new float[vertices * 3], vertexNormal = new float[vertices * 3];
            int[] globalOf = new int[vertices];
            for (int v = 0; v < vertices; v++) {
                float[] e = vertexList.get(v);
                vertex[v*3] = e[0]; vertex[v*3+1] = e[1]; vertex[v*3+2] = e[2];
                globalOf[v] = (int) e[3];
            }
            int[] corners = new int[count * 3], sides = new int[count * 3];
            float[] center = new float[count * 3], normal = new float[count * 3], area = new float[count];
            var edgeIds = new HashMap<Long, Integer>();
            var edgeUse = new ArrayList<int[]>();
            for (int t = 0; t < count; t++) {
                int[] c = tris.get(t);
                System.arraycopy(c, 0, corners, t * 3, 3);
                float ux = vertex[c[1]*3]-vertex[c[0]*3], uy = vertex[c[1]*3+1]-vertex[c[0]*3+1], uz = vertex[c[1]*3+2]-vertex[c[0]*3+2];
                float wx = vertex[c[2]*3]-vertex[c[0]*3], wy = vertex[c[2]*3+1]-vertex[c[0]*3+1], wz = vertex[c[2]*3+2]-vertex[c[0]*3+2];
                float nx = uy*wz-uz*wy, ny = uz*wx-ux*wz, nz = ux*wy-uy*wx, length = (float) Math.sqrt(nx*nx+ny*ny+nz*nz);
                area[t] = length / 2;
                if (length > 1e-12f) { normal[t*3] = nx/length; normal[t*3+1] = ny/length; normal[t*3+2] = nz/length; }
                for (int k = 0; k < 3; k++) {
                    for (int a = 0; a < 3; a++) {
                        center[t*3+a] += vertex[c[k]*3+a] / 3;
                        vertexNormal[c[k]*3+a] += normal[t*3+a] * area[t];
                    }
                    int a = globalOf[c[k]], b = globalOf[c[(k+1)%3]];
                    long key = (long) Math.min(a, b) << 32 | Math.max(a, b);
                    Integer e = edgeIds.get(key);
                    if (e == null) {
                        e = edgeUse.size();
                        edgeIds.put(key, e);
                        edgeUse.add(new int[]{c[k], c[(k+1)%3], 0});
                    }
                    edgeUse.get(e)[2]++;
                    sides[t*3+k] = e;
                }
            }
            for (int v = 0; v < vertices; v++) normalize(vertexNormal, v);
            int edges = edgeUse.size();
            float[] mid = new float[edges * 3], midNormal = new float[edges * 3];
            for (int t = 0; t < count; t++) for (int k = 0; k < 3; k++)
                for (int a = 0; a < 3; a++) midNormal[sides[t*3+k]*3+a] += normal[t*3+a];
            // Edges one triangle of this material uses: open unless a triangle of another material continues them.
            var lone = new HashMap<Long, int[]>();
            for (var e : edgeIds.entrySet()) if (edgeUse.get(e.getValue())[2] == 1) lone.put(e.getKey(), new int[]{e.getValue(), 0});
            if (!lone.isEmpty()) for (int i = 0; i + 2 < indices.length; i += 3) for (int k = 0; k < 3; k++) {
                int x = indices[i + k], y = indices[i + (k + 1) % 3];
                if (x < 0 || y < 0 || x >= n || y >= n) continue;
                int a = weld[x], b = weld[y];
                if (a == b) continue;
                int[] hit = lone.get((long) Math.min(a, b) << 32 | Math.max(a, b));
                if (hit != null) hit[1]++;
            }
            boolean[] openEdge = new boolean[edges], openVertex = new boolean[vertices];
            for (int[] hit : lone.values()) if (hit[1] <= 1) {
                openEdge[hit[0]] = true;
                openVertex[edgeUse.get(hit[0])[0]] = true;
                openVertex[edgeUse.get(hit[0])[1]] = true;
            }
            for (int e = 0; e < edges; e++) {
                int[] use = edgeUse.get(e);
                for (int a = 0; a < 3; a++) mid[e*3+a] = (vertex[use[0]*3+a] + vertex[use[1]*3+a]) / 2;
                normalize(midNormal, e);
            }
            return new Topology(count, corners, sides, center, normal, area, vertex, vertexNormal, mid, midNormal, openEdge, openVertex);
        }
    }

    private static void normalize(float[] v, int i) {
        float x = v[i*3], y = v[i*3+1], z = v[i*3+2], l = (float) Math.sqrt(x*x+y*y+z*z);
        if (l > 1e-12f) { v[i*3] = x/l; v[i*3+1] = y/l; v[i*3+2] = z/l; }
    }

    /**
     * Distance from (x, y, z) to the strip's band in half widths, as mmdDecalStrip in surface_canvas.glsl: the
     * nearest segment whose slab (the interpolated normal, max(half width, 0.12) deep) holds the point, measured in
     * that segment's surface plane. At or beyond 1 the strip draws nothing; below {@link #COVER} it covers fully.
     */
    public static float across(Decal d, float x, float y, float z) {
        float[] p = d.points(), pn = d.pointNormals();
        float halfWidth = (float) d.halfWidth(), slab = Math.max(halfWidth, 0.12f), best = 1e9f;
        int count = d.pointCount();
        for (int i = 0; i + 1 < count && i < 31; i++) {
            float ax = p[i*3], ay = p[i*3+1], az = p[i*3+2];
            float abx = p[i*3+3]-ax, aby = p[i*3+4]-ay, abz = p[i*3+5]-az, length2 = abx*abx+aby*aby+abz*abz;
            if (length2 < 1e-10f) continue;
            float t = Math.max(0, Math.min(1, ((x-ax)*abx + (y-ay)*aby + (z-az)*abz) / length2));
            float nx = pn[i*3]*(1-t) + pn[i*3+3]*t, ny = pn[i*3+1]*(1-t) + pn[i*3+4]*t, nz = pn[i*3+2]*(1-t) + pn[i*3+5]*t;
            float nl = nx*nx+ny*ny+nz*nz;
            if (nl < 1e-6f) continue;
            float inv = (float) (1 / Math.sqrt(nl));
            nx *= inv; ny *= inv; nz *= inv;
            float dx = x-(ax+abx*t), dy = y-(ay+aby*t), dz = z-(az+abz*t), depth = dx*nx+dy*ny+dz*nz;
            if (Math.abs(depth) > slab) continue;
            float px = dx-nx*depth, py = dy-ny*depth, pz = dz-nz*depth;
            best = Math.min(best, (float) Math.sqrt(px*px+py*py+pz*pz));
        }
        return best / Math.max(halfWidth, 1e-4f);
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x1fffff) << 42) | ((long) (y & 0x1fffff) << 21) | (z & 0x1fffff);
    }

    private static long cell(float x, float y, float z, float size) {
        return key((int) Math.floor(x / size), (int) Math.floor(y / size), (int) Math.floor(z / size));
    }

    /** The strips of one material bucketed by the cells their slabs reach, and the region near them. */
    static final class Strips {
        static final float CELL = 0.25f;
        final Map<Long, List<Decal>> grid = new HashMap<>();
        final Set<Long> region = new HashSet<>();
        final List<Decal> all;
        final double threshold;

        Strips(List<Decal> strips) {
            all = strips;
            double most = 0;
            for (Decal d : strips) {
                most = Math.max(most, d.fillGaps());
                float halfWidth = (float) d.halfWidth(), r = halfWidth + Math.max(halfWidth, 0.12f) + 0.01f;
                float[] p = d.points();
                for (int i = 0; i + 5 < p.length; i += 3) {
                    add(grid, d, p, i, r, CELL);
                    add(null, d, p, i, r + REGION_PAD, REGION_CELL);
                }
            }
            threshold = most;
        }

        private void add(Map<Long, List<Decal>> into, Decal d, float[] p, int i, float r, float size) {
            int x0 = (int) Math.floor((Math.min(p[i], p[i+3]) - r) / size), x1 = (int) Math.floor((Math.max(p[i], p[i+3]) + r) / size);
            int y0 = (int) Math.floor((Math.min(p[i+1], p[i+4]) - r) / size), y1 = (int) Math.floor((Math.max(p[i+1], p[i+4]) + r) / size);
            int z0 = (int) Math.floor((Math.min(p[i+2], p[i+5]) - r) / size), z1 = (int) Math.floor((Math.max(p[i+2], p[i+5]) + r) / size);
            if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 4096) return;
            for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) {
                if (into == null) { region.add(key(x, y, z)); continue; }
                var list = into.computeIfAbsent(key(x, y, z), k -> new ArrayList<>(4));
                if (list.isEmpty() || list.get(list.size() - 1) != d) list.add(d);
            }
        }

        boolean near(float x, float y, float z) { return region.contains(cell(x, y, z, REGION_CELL)); }

        boolean covered(float x, float y, float z) {
            var list = grid.get(cell(x, y, z, CELL));
            if (list != null) for (Decal d : list) if (across(d, x, y, z) < COVER) return true;
            return false;
        }

        /** The strip whose line passes nearest the point. */
        Decal nearest(float x, float y, float z) {
            Decal best = null;
            float least = Float.MAX_VALUE;
            var list = grid.get(cell(x, y, z, CELL));
            for (Decal d : list == null || list.isEmpty() ? all : list) {
                float dist = lineDistance(d.points(), x, y, z);
                if (dist < least) { least = dist; best = d; }
            }
            return best;
        }
    }

    private static float lineDistance(float[] p, float x, float y, float z) {
        float best = Float.MAX_VALUE;
        for (int i = 0; i + 5 < p.length; i += 3) best = Math.min(best, segmentDistance(p[i], p[i+1], p[i+2], p[i+3], p[i+4], p[i+5], x, y, z));
        return best;
    }

    private static float segmentDistance(float ax, float ay, float az, float bx, float by, float bz, float x, float y, float z) {
        float abx = bx-ax, aby = by-ay, abz = bz-az, l2 = abx*abx+aby*aby+abz*abz;
        float t = l2 > 1e-12f ? Math.max(0, Math.min(1, ((x-ax)*abx+(y-ay)*aby+(z-az)*abz) / l2)) : 0;
        float dx = x-(ax+abx*t), dy = y-(ay+aby*t), dz = z-(az+abz*t);
        return (float) Math.sqrt(dx*dx+dy*dy+dz*dz);
    }

    /** Uncovered sample points: x, y, z, nx, ny, nz each. */
    private static final class Samples {
        float[] data = new float[48];
        int size;
        void add(float[] p, int i, float[] n, int j) {
            if (size * 6 + 6 > data.length) data = Arrays.copyOf(data, data.length * 2);
            for (int a = 0; a < 3; a++) { data[size*6+a] = p[i*3+a]; data[size*6+3+a] = n[j*3+a]; }
            size++;
        }
    }

    /** What {@link #gaps} finds on one material: the gaps' uncovered samples (largest first) and their areas. */
    record Gaps(List<float[]> samples, List<Float> areas, float[] others, float openArea, float gapArea) {}

    /** Patches of uncovered skin on the topology, split into gaps (filled) and the rest. */
    static Gaps gaps(Topology t, Strips strips) {
        int count = t.count, vertices = t.vertices(), edges = t.edges();
        boolean[] active = new boolean[count], farVertex = new boolean[vertices], farEdge = new boolean[edges];
        for (int i = 0; i < count; i++) {
            active[i] = strips.near(t.center[i*3], t.center[i*3+1], t.center[i*3+2]);
            if (!active[i]) for (int k = 0; k < 3; k++) { farVertex[t.corners[i*3+k]] = true; farEdge[t.sides[i*3+k]] = true; }
        }
        // 0 unknown, 1 covered, 2 uncovered.
        byte[] vs = new byte[vertices], es = new byte[edges], cs = new byte[count];
        int[] parent = new int[count], vOwner = new int[vertices], eOwner = new int[edges];
        for (int i = 0; i < count; i++) parent[i] = i;
        Arrays.fill(vOwner, -1);
        Arrays.fill(eOwner, -1);
        boolean[] open = new boolean[count], leaks = new boolean[count];
        float[] uncovered = new float[count];
        for (int i = 0; i < count; i++) {
            if (!active[i]) continue;
            int un = 0;
            boolean leak = false;
            cs[i] = strips.covered(t.center[i*3], t.center[i*3+1], t.center[i*3+2]) ? (byte) 1 : 2;
            if (cs[i] == 2) un++;
            for (int k = 0; k < 3; k++) {
                int v = t.corners[i*3+k], e = t.sides[i*3+k];
                if (vs[v] == 0) vs[v] = strips.covered(t.vertex[v*3], t.vertex[v*3+1], t.vertex[v*3+2]) ? (byte) 1 : 2;
                if (es[e] == 0) es[e] = strips.covered(t.mid[e*3], t.mid[e*3+1], t.mid[e*3+2]) ? (byte) 1 : 2;
                if (vs[v] == 2) { un++; leak |= t.openVertex[v] || farVertex[v]; }
                if (es[e] == 2) { un++; leak |= t.openEdge[e] || farEdge[e]; }
            }
            if (un == 0) continue;
            open[i] = true;
            leaks[i] = leak;
            uncovered[i] = t.area[i] * un / 7f;
            for (int k = 0; k < 3; k++) {
                int v = t.corners[i*3+k], e = t.sides[i*3+k];
                if (vs[v] == 2) { if (vOwner[v] < 0) vOwner[v] = i; else union(parent, vOwner[v], i); }
                if (es[e] == 2) { if (eOwner[e] < 0) eOwner[e] = i; else union(parent, eOwner[e], i); }
            }
        }
        float[] area = new float[count];
        boolean[] leaking = new boolean[count];
        float openArea = 0;
        for (int i = 0; i < count; i++) if (open[i]) {
            int r = root(parent, i);
            area[r] += uncovered[i];
            leaking[r] |= leaks[i];
        }
        // Gaps, largest first.
        var roots = new ArrayList<Integer>();
        for (int i = 0; i < count; i++) if (open[i] && root(parent, i) == i && !leaking[i] && area[i] > 0 && area[i] <= strips.threshold) roots.add(i);
        roots.sort((a, b) -> Float.compare(area[b], area[a]));
        int[] gapOf = new int[count];
        Arrays.fill(gapOf, -1);
        for (int g = 0; g < roots.size(); g++) gapOf[roots.get(g)] = g;
        var samples = new ArrayList<Samples>();
        for (int g = 0; g < roots.size(); g++) samples.add(new Samples());
        var others = new Samples();
        boolean[] vTaken = new boolean[vertices], eTaken = new boolean[edges];
        float gapArea = 0;
        for (int i = 0; i < count; i++) {
            if (!open[i]) continue;
            int g = gapOf[root(parent, i)];
            if (g >= 0) gapArea += uncovered[i]; else openArea += uncovered[i];
            Samples into = g >= 0 ? samples.get(g) : others;
            if (cs[i] == 2) into.add(t.center, i, t.normal, i);
            for (int k = 0; k < 3; k++) {
                int v = t.corners[i*3+k], e = t.sides[i*3+k];
                if (vs[v] == 2 && !vTaken[v]) { vTaken[v] = true; into.add(t.vertex, v, t.vertexNormal, v); }
                if (es[e] == 2 && !eTaken[e]) { eTaken[e] = true; into.add(t.mid, e, t.midNormal, e); }
            }
        }
        var lists = new ArrayList<float[]>(samples.size());
        var areas = new ArrayList<Float>(samples.size());
        for (int g = 0; g < samples.size(); g++) {
            lists.add(Arrays.copyOf(samples.get(g).data, samples.get(g).size * 6));
            areas.add(area[roots.get(g)]);
        }
        return new Gaps(lists, areas, Arrays.copyOf(others.data, others.size * 6), openArea, gapArea);
    }

    /**
     * Derived fills for the gaps of one material's strips, at most {@code budget}, appended to {@code out} with the
     * strip each copies in {@code sourceOf}. Returns how many.
     */
    static int fill(Topology t, List<Decal> strips, int budget, List<Decal> out, Map<Decal, Decal> sourceOf) {
        if (strips.isEmpty() || budget <= 0) return 0;
        var index = new Strips(strips);
        var found = gaps(t, index);
        if (found.samples().isEmpty()) return 0;
        // Uncovered skin that stays open, bucketed: no fill may draw over it.
        float[] others = found.others();
        var open = new HashMap<Long, List<Integer>>();
        for (int s = 0; s * 6 < others.length; s++)
            open.computeIfAbsent(cell(others[s*6], others[s*6+1], others[s*6+2], Strips.CELL), k -> new ArrayList<>()).add(s);
        int made = 0;
        for (float[] gap : found.samples()) {
            int n = gap.length / 6;
            float mx = 0, my = 0, mz = 0;
            for (int s = 0; s < n; s++) { mx += gap[s*6] / n; my += gap[s*6+1] / n; mz += gap[s*6+2] / n; }
            Decal source = index.nearest(mx, my, mz);
            if (source == null) continue;
            float wide = (float) source.halfWidth();
            boolean[] done = new boolean[n];
            for (int seed = 0; seed < n && made < budget; seed++) {
                if (done[seed]) continue;
                done[seed] = true;
                Decal fill = fillAt(gap, done, seed, source, wide, others, open);
                if (fill == null) continue;
                for (int s = 0; s < n; s++) if (!done[s] && across(fill, gap[s*6], gap[s*6+1], gap[s*6+2]) < COVER) done[s] = true;
                out.add(fill);
                sourceOf.put(fill, source);
                made++;
            }
            if (made >= budget) break;
        }
        return made;
    }

    /** One short strip over the uncovered samples near {@code seed}, or null where open skin leaves no room. */
    private static Decal fillAt(float[] gap, boolean[] done, int seed, Decal source, float wide, float[] others,
                                Map<Long, List<Integer>> open) {
        int n = gap.length / 6;
        float px = gap[seed*6], py = gap[seed*6+1], pz = gap[seed*6+2], nx = gap[seed*6+3], ny = gap[seed*6+4], nz = gap[seed*6+5];
        if (nx*nx + ny*ny + nz*nz < 0.25f) return null;
        float reach = 2 * wide;
        var near = new ArrayList<Integer>();
        float cx = 0, cy = 0, cz = 0;
        for (int s = 0; s < n; s++) {
            if (s != seed && done[s]) continue;
            float dx = gap[s*6]-px, dy = gap[s*6+1]-py, dz = gap[s*6+2]-pz;
            if (dx*dx+dy*dy+dz*dz > reach*reach || Math.abs(dx*nx+dy*ny+dz*nz) > FILL_SLAB
                    || gap[s*6+3]*nx + gap[s*6+4]*ny + gap[s*6+5]*nz < 0.2f) continue;
            near.add(s);
            cx += gap[s*6]; cy += gap[s*6+1]; cz += gap[s*6+2];
        }
        cx /= near.size(); cy /= near.size(); cz /= near.size();
        // Along the farthest sample from their middle, in the seed's plane.
        float dirX = 0, dirY = 0, dirZ = 0, far = -1;
        for (int s : near) {
            float dx = gap[s*6]-cx, dy = gap[s*6+1]-cy, dz = gap[s*6+2]-cz, h = dx*nx+dy*ny+dz*nz;
            dx -= nx*h; dy -= ny*h; dz -= nz*h;
            float l = dx*dx+dy*dy+dz*dz;
            if (l > far) { far = l; dirX = dx; dirY = dy; dirZ = dz; }
        }
        float dl = (float) Math.sqrt(Math.max(far, 0));
        if (dl < 1e-4f) {
            // Any tangent.
            dirX = ny; dirY = -nx; dirZ = 0;
            if (dirX*dirX + dirY*dirY < 1e-4f) { dirX = 0; dirY = nz; dirZ = -ny; }
            dl = (float) Math.sqrt(dirX*dirX + dirY*dirY + dirZ*dirZ);
        }
        dirX /= dl; dirY /= dl; dirZ /= dl;
        float lo = 0, hi = 0;
        for (int s : near) {
            float along = (gap[s*6]-cx)*dirX + (gap[s*6+1]-cy)*dirY + (gap[s*6+2]-cz)*dirZ;
            lo = Math.min(lo, along);
            hi = Math.max(hi, along);
        }
        if (hi - lo < 0.01f) { lo -= 0.005f; hi += 0.005f; }
        float ax = cx + dirX*lo, ay = cy + dirY*lo, az = cz + dirZ*lo, bx = cx + dirX*hi, by = cy + dirY*hi, bz = cz + dirZ*hi;
        float need = 0;
        for (int s : near) need = Math.max(need, planar(ax, ay, az, bx, by, bz, nx, ny, nz, gap[s*6], gap[s*6+1], gap[s*6+2]));
        need += MARGIN;
        // The nearest open skin in the slab the fill would draw on.
        float slab = Math.max(wide, 0.12f), clearance = Float.MAX_VALUE, search = wide + slab;
        int x0 = (int) Math.floor((Math.min(ax, bx) - search) / Strips.CELL), x1 = (int) Math.floor((Math.max(ax, bx) + search) / Strips.CELL);
        int y0 = (int) Math.floor((Math.min(ay, by) - search) / Strips.CELL), y1 = (int) Math.floor((Math.max(ay, by) + search) / Strips.CELL);
        int z0 = (int) Math.floor((Math.min(az, bz) - search) / Strips.CELL), z1 = (int) Math.floor((Math.max(az, bz) + search) / Strips.CELL);
        for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) {
            var list = open.get(key(x, y, z));
            if (list == null) continue;
            for (int o : list) {
                float ox = others[o*6], oy = others[o*6+1], oz = others[o*6+2];
                float abx = bx-ax, aby = by-ay, abz = bz-az, l2 = abx*abx+aby*aby+abz*abz;
                float t = Math.max(0, Math.min(1, ((ox-ax)*abx+(oy-ay)*aby+(oz-az)*abz) / l2));
                float dx = ox-(ax+abx*t), dy = oy-(ay+aby*t), dz = oz-(az+abz*t), depth = dx*nx+dy*ny+dz*nz;
                if (Math.abs(depth) > slab) continue;
                float qx = dx-nx*depth, qy = dy-ny*depth, qz = dz-nz*depth;
                clearance = Math.min(clearance, (float) Math.sqrt(qx*qx+qy*qy+qz*qz));
            }
        }
        float room = clearance - CLEAR;
        float halfWidth = Math.min(wide, room);
        if (halfWidth < need) halfWidth = Math.min(need, room);
        if (!(halfWidth >= MIN_HALF_WIDTH)) return null;
        return new Decal(source.material(), Decal.STRIP, 0, 0, 0, 1, 1, 1, source.rgb(), source.opacity(), 0, source.seed(), null,
                new float[]{ax, ay, az, bx, by, bz}, new float[]{nx, ny, nz, nx, ny, nz}, Math.min(2, halfWidth),
                source.texture(), source.texture() == null ? null : source.uv(), source.relief(), Decal.GAP_FILL);
    }

    private static float planar(float ax, float ay, float az, float bx, float by, float bz, float nx, float ny, float nz,
                                float x, float y, float z) {
        float abx = bx-ax, aby = by-ay, abz = bz-az, l2 = abx*abx+aby*aby+abz*abz;
        float t = l2 > 1e-12f ? Math.max(0, Math.min(1, ((x-ax)*abx+(y-ay)*aby+(z-az)*abz) / l2)) : 0;
        float dx = x-(ax+abx*t), dy = y-(ay+aby*t), dz = z-(az+abz*t), h = dx*nx+dy*ny+dz*nz;
        dx -= nx*h; dy -= ny*h; dz -= nz*h;
        return (float) Math.sqrt(dx*dx+dy*dy+dz*dz);
    }

    private static int root(int[] parent, int i) {
        while (parent[i] != i) { parent[i] = parent[parent[i]]; i = parent[i]; }
        return i;
    }

    private static void union(int[] parent, int a, int b) {
        int ra = root(parent, a), rb = root(parent, b);
        if (ra != rb) parent[Math.max(ra, rb)] = Math.min(ra, rb);
    }
}
