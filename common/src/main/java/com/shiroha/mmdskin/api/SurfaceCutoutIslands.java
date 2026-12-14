package com.shiroha.mmdskin.api;

import com.google.common.collect.MapMaker;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.player.render.PlayerBoneRenderFrame;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Matrix4d;

/**
 * Cloth that cutouts sever from where a garment hangs is cut away too, at mesh precision. A caller registers each
 * garment as a cloth: the materials that form one piece of fabric and rest points where it hangs. Whenever an
 * entity's patch list changes, the visible triangles (same cut test as the shaders, at final size) are joined
 * through shared edges whose midpoint is uncut; visible bits that reach no anchor (in a piece of the intact mesh
 * without anchors: all but the largest) are covered with plain derived patches. Every pass reads them through
 * {@link SurfaceCutoutApi#forDraw}. The work runs on a worker thread; until it lands, the previous derived patches
 * stay in place. Scripted continuous erosion fields are not included.
 */
public final class SurfaceCutoutIslands {
    /** Derived patches per entity; beyond this the smallest floating bits stay. */
    static final int MAX_PATCHES = 512;
    /** Largest derived patch radius, and the half-thickness of its slab. */
    static final float MAX_RADIUS = 1.0f, SLAB = 0.12f, MARGIN = 0.04f;
    /** Triangles whose centroid lies this close to an anchor point hang the cloth. */
    static final float ANCHOR_REACH = 0.25f;
    /** A derived patch takes the growth of an animated cutout whose rim lies this close. */
    static final float ANIMATION_REACH = 1.5f;
    static final String KEY_PREFIX = "\u0000island:";

    record Cloth(String model, Set<String> materials, float[] anchors) {}

    private static final Map<String, List<Cloth>> CLOTHS = new ConcurrentHashMap<>();
    private static final Map<Entity, State> STATES = new MapMaker().weakKeys().makeMap();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        var thread = new Thread(r, "MmdSkin-CutoutIslands");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    /**
     * Per entity: the source list of the derived patches in use and the list handed to the shaders; while a newer
     * source is computing, that source with the previous derived patches (one list, so the GPU grid is built once).
     */
    private static final class State {
        List<SurfaceCutoutApi.Patch> source = null, combined = List.of(), derived = List.of();
        List<SurfaceCutoutApi.Patch> previous = List.of();
        List<SurfaceCutoutApi.Patch> pending = null, staleFor = null, stale = List.of();
        List<SurfaceCutoutApi.PathCutout> sourcePaths = null, pendingPaths = null, stalePathsFor = null;
    }

    private SurfaceCutoutIslands() {}

    /**
     * Registers (or replaces, for the same model and material set) a cloth. {@code anchors} holds rest-space
     * points x, y, z where it hangs; empty keeps the largest visible bit of each intact piece instead.
     */
    static boolean setCloth(String model, String[] materials, float[] anchors) {
        if (model == null || model.isBlank() || materials == null || materials.length == 0 || materials.length > 64
                || anchors == null || anchors.length % 3 != 0 || anchors.length > 3 * 65536) return false;
        var names = new LinkedHashSet<String>();
        for (String material : materials) {
            if (material == null || material.isBlank()) return false;
            names.add(material);
        }
        for (float v : anchors) if (!Float.isFinite(v)) return false;
        var cloth = new Cloth(model, Set.copyOf(names), anchors.clone());
        CLOTHS.compute(model, (key, list) -> {
            var next = new ArrayList<Cloth>(list == null ? List.of() : list);
            next.removeIf(c -> c.materials.equals(cloth.materials));
            next.add(cloth);
            return List.copyOf(next);
        });
        synchronized (TOPOLOGY) { TOPOLOGY.clear(); }
        return true;
    }

    static void clearCloths(String model) {
        if (model != null && CLOTHS.remove(model) != null) synchronized (TOPOLOGY) { TOPOLOGY.clear(); }
    }

    /** {@code base} plus this entity's derived patches. Cheap when nothing changed; called from every pass. */
    static List<SurfaceCutoutApi.Patch> withIslands(Entity entity, List<SurfaceCutoutApi.Patch> base,
                                                    List<SurfaceCutoutApi.PathCutout> paths) {
        if (base.isEmpty() && paths.isEmpty() || CLOTHS.isEmpty() || !(entity instanceof LivingEntity living)) return base;
        State state;
        synchronized (STATES) { state = STATES.computeIfAbsent(entity, e -> new State()); }
        synchronized (state) {
            if (state.source == base && state.sourcePaths == paths) return state.combined;
            if (state.pending != base || state.pendingPaths != paths) schedule(living, state, base, paths);
            if (state.source == base && state.sourcePaths == paths) return state.combined;
            // Still computing: keep the previous islands so a new patch list does not bring the slivers back.
            if (state.derived.isEmpty()) return base;
            if (state.staleFor != base || state.stalePathsFor != paths) {
                state.stale = join(base, state.derived);
                state.staleFor = base;
                state.stalePathsFor = paths;
            }
            return state.stale;
        }
    }

    record Change(List<SurfaceCutoutApi.Patch> before, List<SurfaceCutoutApi.Patch> after) {
        static final Change EMPTY = new Change(List.of(), List.of());
    }

    /** A scissors event must see the same mesh islands as the shader. Null requests a later world draw. */
    static Change forEmission(LivingEntity entity, String model) {
        var paths = SurfaceCutoutApi.paths(entity);
        if (!CLOTHS.containsKey(model) || paths.isEmpty()) return Change.EMPTY;
        var base = SurfaceCutoutApi.patches(entity);
        withIslands(entity, base, paths);
        var state = STATES.get(entity);
        if (state == null) return Change.EMPTY;
        synchronized (state) {
            if (state.source != base || state.sourcePaths != paths) return null;
            return new Change(state.previous, state.derived);
        }
    }

    static void clear(Entity entity) {
        STATES.remove(entity);
    }

    private static List<SurfaceCutoutApi.Patch> join(List<SurfaceCutoutApi.Patch> base, List<SurfaceCutoutApi.Patch> derived) {
        if (derived.isEmpty()) return base;
        var all = new ArrayList<SurfaceCutoutApi.Patch>(base.size() + derived.size());
        all.addAll(base);
        all.addAll(derived);
        return List.copyOf(all);
    }

    /** Called holding the state's lock. Publishes at once when no cloth applies; leaves it unscheduled without a draw. */
    private static void schedule(LivingEntity entity, State state, List<SurfaceCutoutApi.Patch> base,
                                 List<SurfaceCutoutApi.PathCutout> paths) {
        var models = new LinkedHashSet<String>();
        for (var patch : base) if (CLOTHS.containsKey(patch.model())) models.add(patch.model());
        for (var path : paths) if (CLOTHS.containsKey(path.model())) models.add(path.model());
        if (models.isEmpty()) { state.pending = base; state.pendingPaths = paths; publish(state, base, paths, List.of()); return; }
        var jobs = new ArrayList<Job>();
        for (String model : models) {
            var draw = PlayerBoneRenderFrame.copySurfaceDraw(entity, model, new Matrix4d());
            // No world draw in this pass (shadow pass, not yet drawn): try again on a later call.
            if (draw == null) return;
            var api = NativeFunc.GetInst();
            var mesh = ClothFragmentApi.restMesh(api, draw);
            if (mesh == null) return;
            for (var cloth : CLOTHS.getOrDefault(model, List.of())) {
                var ranges = new ArrayList<int[]>();
                for (long i = 0, n = api.GetSubMeshCount(draw.handle()); i < n; i++) {
                    int material = api.GetSubMeshMaterialID(draw.handle(), i);
                    if (!cloth.materials.contains(api.GetMaterialName(draw.handle(), material))) continue;
                    int first = api.GetSubMeshBeginIndex(draw.handle(), i);
                    ranges.add(new int[]{first, first + api.GetSubMeshVertexCount(draw.handle(), i)});
                }
                if (!ranges.isEmpty()) jobs.add(new Job(cloth, mesh, ranges.toArray(int[][]::new)));
            }
        }
        state.pending = base;
        state.pendingPaths = paths;
        WORKER.execute(() -> {
            // A newer patch list arrived while this one waited: skip straight to it.
            synchronized (state) { if (state.pending != base || state.pendingPaths != paths) return; }
            List<SurfaceCutoutApi.Patch> derived;
            try {
                derived = new ArrayList<>();
                for (int i = 0; i < jobs.size() && derived.size() < MAX_PATCHES; i++) {
                    var job = jobs.get(i);
                    derived.addAll(islands(topology(job), job.cloth, base, paths, i, MAX_PATCHES - derived.size()));
                }
            } catch (RuntimeException failure) {
                derived = List.of();
            }
            publish(state, base, paths, List.copyOf(derived));
        });
    }

    private static void publish(State state, List<SurfaceCutoutApi.Patch> base, List<SurfaceCutoutApi.PathCutout> paths,
                                List<SurfaceCutoutApi.Patch> derived) {
        synchronized (state) {
            if (state.pending != base || state.pendingPaths != paths) return;
            state.pending = null;
            state.pendingPaths = null;
            if (state.sourcePaths != paths) state.previous = state.derived;
            state.derived = derived;
            state.source = base;
            state.sourcePaths = paths;
            state.combined = join(base, derived);
            state.staleFor = null;
            state.stalePathsFor = null;
            state.stale = List.of();
        }
    }

    private record Job(Cloth cloth, ClothFragmentApi.RestMesh mesh, int[][] ranges) {}
    private record TopologyKey(ClothFragmentApi.RestMesh mesh, Cloth cloth) {
        @Override public boolean equals(Object o) { return o instanceof TopologyKey k && k.mesh == mesh && k.cloth == cloth; }
        @Override public int hashCode() { return System.identityHashCode(mesh) * 31 + System.identityHashCode(cloth); }
    }
    /** Built once per model instance and cloth; a few models at a time, so old instances are not kept alive. */
    private static final Map<TopologyKey, Topology> TOPOLOGY = new java.util.LinkedHashMap<>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<TopologyKey, Topology> eldest) { return size() > 48; }
    };

    private static Topology topology(Job job) {
        var key = new TopologyKey(job.mesh, job.cloth);
        synchronized (TOPOLOGY) {
            var cached = TOPOLOGY.get(key);
            if (cached != null) return cached;
        }
        var built = Topology.of(job.mesh.positions(), job.mesh.indices(), job.ranges, job.cloth.anchors);
        synchronized (TOPOLOGY) { TOPOLOGY.put(key, built); }
        return built;
    }

    /**
     * Triangles of one cloth: centroids, unit face normals, corner positions, neighbours across welded edges (with
     * points at a quarter, half and three quarters along the shared edge), the triangles around each welded vertex,
     * whether each triangle hangs the cloth, and which piece of the intact mesh it belongs to.
     */
    record Topology(int count, float[] center, float[] normal, float[] corner, float[] extent,
                    int[][] neighbours, float[][] edgePoints, float[] vertex, int[][] around,
                    boolean[] anchored, int[] piece, boolean[] pieceAnchored) {
        static final float[] ALONG = {0.25f, 0.5f, 0.75f};

        static Topology of(float[] p, int[] indices, int[][] ranges, float[] anchors) {
            int count = 0;
            for (int[] r : ranges) count += Math.max(0, (Math.min(r[1], indices.length) - r[0]) / 3);
            float[] center = new float[count * 3], normal = new float[count * 3], corner = new float[count * 9], extent = new float[count];
            int[] tri = new int[count * 3];
            int t = 0;
            for (int[] r : ranges) for (int i = r[0]; i + 2 < Math.min(r[1], indices.length); i += 3, t++) {
                for (int k = 0; k < 3; k++) {
                    int v = indices[i + k] * 3;
                    tri[t * 3 + k] = indices[i + k];
                    for (int a = 0; a < 3; a++) { corner[t * 9 + k * 3 + a] = p[v + a]; center[t * 3 + a] += p[v + a] / 3; }
                }
                float ux = corner[t*9+3]-corner[t*9], uy = corner[t*9+4]-corner[t*9+1], uz = corner[t*9+5]-corner[t*9+2];
                float wx = corner[t*9+6]-corner[t*9], wy = corner[t*9+7]-corner[t*9+1], wz = corner[t*9+8]-corner[t*9+2];
                float nx = uy*wz-uz*wy, ny = uz*wx-ux*wz, nz = ux*wy-uy*wx, length = (float) Math.sqrt(nx*nx+ny*ny+nz*nz);
                if (length > 1e-12f) { normal[t*3] = nx/length; normal[t*3+1] = ny/length; normal[t*3+2] = nz/length; }
                for (int k = 0; k < 3; k++) {
                    float dx = corner[t*9+k*3]-center[t*3], dy = corner[t*9+k*3+1]-center[t*3+1], dz = corner[t*9+k*3+2]-center[t*3+2];
                    extent[t] = Math.max(extent[t], (float) Math.sqrt(dx*dx+dy*dy+dz*dz));
                }
            }
            // Weld vertices by position (UV seams split them in the index buffer), then pair triangles per edge.
            var weld = new HashMap<Long, Integer>();
            int[] welded = new int[tri.length];
            var vertexList = new ArrayList<float[]>();
            for (int i = 0; i < tri.length; i++) {
                int v = tri[i] * 3;
                long key = (Math.round(p[v] * 2000) & 0x1fffffL) << 42 | (Math.round(p[v+1] * 2000) & 0x1fffffL) << 21
                        | (Math.round(p[v+2] * 2000) & 0x1fffffL);
                Integer id = weld.get(key);
                if (id == null) {
                    id = weld.size();
                    weld.put(key, id);
                    vertexList.add(new float[]{p[v], p[v+1], p[v+2]});
                }
                welded[i] = id;
            }
            float[] vertex = new float[vertexList.size() * 3];
            int[] aroundCount = new int[vertexList.size()];
            for (int i = 0; i < vertexList.size(); i++) System.arraycopy(vertexList.get(i), 0, vertex, i * 3, 3);
            for (int w : welded) aroundCount[w]++;
            int[][] around = new int[vertexList.size()][];
            for (int i = 0; i < around.length; i++) around[i] = new int[aroundCount[i]];
            Arrays.fill(aroundCount, 0);
            for (int i = 0; i < welded.length; i++) {
                int w = welded[i], owner = i / 3;
                int[] list = around[w];
                // A degenerate triangle can name one vertex twice; list it once.
                if (aroundCount[w] == 0 || list[aroundCount[w] - 1] != owner) list[aroundCount[w]++] = owner;
            }
            for (int i = 0; i < around.length; i++) if (aroundCount[i] != around[i].length) around[i] = Arrays.copyOf(around[i], aroundCount[i]);
            var edges = new HashMap<Long, int[]>();
            var links = new ArrayList<List<int[]>>(count);
            for (int i = 0; i < count; i++) links.add(new ArrayList<>(3));
            for (int i = 0; i < count; i++) for (int k = 0; k < 3; k++) {
                int a = welded[i * 3 + k], b = welded[i * 3 + (k + 1) % 3];
                if (a == b) continue;
                long key = (long) Math.min(a, b) << 32 | Math.max(a, b);
                int[] other = edges.putIfAbsent(key, new int[]{i, k});
                if (other != null && other[0] != i) {
                    links.get(i).add(new int[]{other[0], k});
                    links.get(other[0]).add(new int[]{i, k});
                }
            }
            int[][] neighbours = new int[count][];
            float[][] edgePoints = new float[count][];
            for (int i = 0; i < count; i++) {
                var list = links.get(i);
                neighbours[i] = new int[list.size()];
                edgePoints[i] = new float[list.size() * 9];
                for (int j = 0; j < list.size(); j++) {
                    int k = list.get(j)[1];
                    neighbours[i][j] = list.get(j)[0];
                    for (int s = 0; s < 3; s++) for (int a = 0; a < 3; a++)
                        edgePoints[i][j * 9 + s * 3 + a] = corner[i*9 + k*3 + a]
                                + (corner[i*9 + ((k+1)%3)*3 + a] - corner[i*9 + k*3 + a]) * ALONG[s];
                }
            }
            boolean[] anchored = new boolean[count];
            if (anchors.length > 0) {
                var grid = new HashMap<Long, List<Integer>>();
                for (int a = 0; a < anchors.length; a += 3)
                    grid.computeIfAbsent(cell(anchors[a], anchors[a+1], anchors[a+2], ANCHOR_REACH), k -> new ArrayList<>()).add(a);
                for (int i = 0; i < count; i++) {
                    float x = center[i*3], y = center[i*3+1], z = center[i*3+2];
                    int cx = (int) Math.floor(x / ANCHOR_REACH), cy = (int) Math.floor(y / ANCHOR_REACH), cz = (int) Math.floor(z / ANCHOR_REACH);
                    search:
                    for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
                        var list = grid.get(key(cx + dx, cy + dy, cz + dz));
                        if (list == null) continue;
                        for (int a : list) {
                            float ex = anchors[a]-x, ey = anchors[a+1]-y, ez = anchors[a+2]-z;
                            if (ex*ex+ey*ey+ez*ez < ANCHOR_REACH * ANCHOR_REACH) { anchored[i] = true; break search; }
                        }
                    }
                }
            }
            int[] piece = new int[count];
            Arrays.fill(piece, -1);
            var pieceAnchored = new ArrayList<Boolean>();
            int[] stack = new int[count];
            for (int s = 0; s < count; s++) {
                if (piece[s] >= 0) continue;
                int id = pieceAnchored.size(), top = 0;
                boolean hangs = false;
                piece[s] = id;
                stack[top++] = s;
                while (top > 0) {
                    int i = stack[--top];
                    hangs |= anchored[i];
                    for (int j : neighbours[i]) if (piece[j] < 0) { piece[j] = id; stack[top++] = j; }
                    for (int k = 0; k < 3; k++) for (int j : around[welded[i * 3 + k]])
                        if (piece[j] < 0) { piece[j] = id; stack[top++] = j; }
                }
                pieceAnchored.add(hangs);
            }
            boolean[] hanging = new boolean[pieceAnchored.size()];
            for (int i = 0; i < hanging.length; i++) hanging[i] = pieceAnchored.get(i);
            return new Topology(count, center, normal, corner, extent, neighbours, edgePoints, vertex, around, anchored, piece, hanging);
        }
    }

    private static long cell(float x, float y, float z, float size) {
        return key((int) Math.floor(x / size), (int) Math.floor(y / size), (int) Math.floor(z / size));
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x1fffff) << 42) | ((long) (y & 0x1fffff) << 21) | (z & 0x1fffff);
    }

    /** The cutouts of {@code patches} that apply to this cloth, bucketed by the grid cells their bounds touch. */
    private static final class Cuts {
        static final float CELL = 0.5f;
        final Map<Long, List<SurfaceCutoutApi.Patch>> grid = new HashMap<>();
        final Map<Long, List<SurfaceCutoutApi.CutSegment>> pathGrid = new HashMap<>();
        final List<SurfaceCutoutApi.Patch> all = new ArrayList<>();

        Cuts(Cloth cloth, List<SurfaceCutoutApi.Patch> patches, List<SurfaceCutoutApi.PathCutout> paths) {
            for (var patch : patches) {
                if (!patch.model().equals(cloth.model) || patch.strength() <= 0) continue;
                boolean shared = false;
                for (String m : patch.materials()) if (cloth.materials.contains(m)) { shared = true; break; }
                if (!shared) continue;
                all.add(patch);
                float s = (float) Math.sqrt(patch.strength() + patch.jagged() * 0.475f);
                int x0 = (int) Math.floor((patch.x() - patch.rx() * s) / CELL), x1 = (int) Math.floor((patch.x() + patch.rx() * s) / CELL);
                int y0 = (int) Math.floor((patch.y() - patch.ry() * s) / CELL), y1 = (int) Math.floor((patch.y() + patch.ry() * s) / CELL);
                int z0 = (int) Math.floor((patch.z() - patch.rz() * s) / CELL), z1 = (int) Math.floor((patch.z() + patch.rz() * s) / CELL);
                if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 4096) continue;
                for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++)
                    grid.computeIfAbsent(key(x, y, z), k -> new ArrayList<>()).add(patch);
            }
            for (var path : paths) {
                if (!path.model().equals(cloth.model)) continue;
                boolean shared = false;
                for (String material : path.materials()) if (cloth.materials.contains(material)) { shared = true; break; }
                if (!shared) continue;
                for (int i = 0; i < path.segmentCount(); i++) {
                    var segment = path.segment(i);
                    float radius = segment.halfWidth() + segment.edgeWidth() + segment.halfThickness();
                    int x0 = (int) Math.floor((Math.min(segment.ax(), segment.bx()) - radius) / CELL);
                    int x1 = (int) Math.floor((Math.max(segment.ax(), segment.bx()) + radius) / CELL);
                    int y0 = (int) Math.floor((Math.min(segment.ay(), segment.by()) - radius) / CELL);
                    int y1 = (int) Math.floor((Math.max(segment.ay(), segment.by()) + radius) / CELL);
                    int z0 = (int) Math.floor((Math.min(segment.az(), segment.bz()) - radius) / CELL);
                    int z1 = (int) Math.floor((Math.max(segment.az(), segment.bz()) + radius) / CELL);
                    if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 4096) continue;
                    for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++)
                        pathGrid.computeIfAbsent(key(x, y, z), k -> new ArrayList<>()).add(segment);
                }
            }
        }

        boolean cut(float x, float y, float z) {
            var list = grid.get(cell(x, y, z, CELL));
            if (list != null) for (var patch : list) if (cuts(patch, x, y, z)) return true;
            var pathList = pathGrid.get(cell(x, y, z, CELL));
            if (pathList != null) for (var path : pathList) if (cuts(path, x, y, z)) return true;
            return false;
        }
    }

    static boolean cuts(SurfaceCutoutApi.CutSegment segment, float x, float y, float z) {
        return segment.distance(x, y, z) < segment.halfWidth();
    }

    /** As mmdCutoutEffective in surface_cutout.glsl at full size: slab, ellipsoid and jagged edge noise. */
    static boolean cuts(SurfaceCutoutApi.Patch p, float x, float y, float z) {
        float dx = x - p.x(), dy = y - p.y(), dz = z - p.z();
        if (p.thickness() > 0 && Math.abs(dx * p.nx() + dy * p.ny() + dz * p.nz()) >= p.thickness()) return false;
        dx /= p.rx(); dy /= p.ry(); dz /= p.rz();
        float d = dx * dx + dy * dy + dz * dz;
        if (d >= p.strength() + 0.475f) return false;
        int seed = (p.seed() ^ p.seed() >>> 12 ^ p.seed() >>> 24) & 4095;
        float jagged = Math.round(p.jagged() * 4095) / 4095f;
        if (jagged > 0) {
            float n = 0.65f * ClothFragmentGeometry.noise(dx * 3.2f + seed, dy * 3.2f + seed, dz * 3.2f + seed)
                    + 0.35f * ClothFragmentGeometry.noise(dx * 7.1f + seed * 1.37f, dy * 7.1f + seed * 1.37f, dz * 7.1f + seed * 1.37f);
            d += (n - 0.5f) * jagged * 0.95f;
        }
        return d < p.strength();
    }

    /** Derived patches covering the visible bits of this cloth that no longer reach where it hangs. */
    static List<SurfaceCutoutApi.Patch> islands(Topology t, Cloth cloth, List<SurfaceCutoutApi.Patch> patches,
                                                 int clothIndex, int budget) {
        return islands(t, cloth, patches, List.of(), clothIndex, budget);
    }

    /** Derived patches covering the visible bits of this cloth that no longer reach where it hangs. */
    static List<SurfaceCutoutApi.Patch> islands(Topology t, Cloth cloth, List<SurfaceCutoutApi.Patch> patches,
                                                 List<SurfaceCutoutApi.PathCutout> paths, int clothIndex, int budget) {
        var cuts = new Cuts(cloth, patches, paths);
        if (cuts.all.isEmpty() && cuts.pathGrid.isEmpty() || budget <= 0) return List.of();
        int n = t.count;
        boolean[] visible = new boolean[n];
        for (int i = 0; i < n; i++) visible[i] = !cuts.cut(t.center[i*3], t.center[i*3+1], t.center[i*3+2]);
        // Visible triangles hold together where cloth crosses between them: around an uncut vertex they share,
        // or across a shared edge with an uncut point along it.
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;
        for (int w = 0; w < t.around.length; w++) {
            int[] list = t.around[w];
            if (list.length < 2 || cuts.cut(t.vertex[w*3], t.vertex[w*3+1], t.vertex[w*3+2])) continue;
            int first = -1;
            for (int i : list) {
                if (!visible[i]) continue;
                if (first < 0) first = i; else union(parent, first, i);
            }
        }
        for (int i = 0; i < n; i++) {
            if (!visible[i]) continue;
            int[] next = t.neighbours[i];
            float[] along = t.edgePoints[i];
            for (int j = 0; j < next.length; j++) {
                int other = next[j];
                if (other < i || !visible[other] || root(parent, i) == root(parent, other)) continue;
                for (int s = 0; s < 3; s++) {
                    int at = j * 9 + s * 3;
                    if (!cuts.cut(along[at], along[at+1], along[at+2])) { union(parent, i, other); break; }
                }
            }
        }
        var byRoot = new HashMap<Integer, List<Integer>>();
        for (int i = 0; i < n; i++) if (visible[i]) byRoot.computeIfAbsent(root(parent, i), k -> new ArrayList<>()).add(i);
        var bits = new ArrayList<int[]>(byRoot.size());
        for (var members : byRoot.values()) bits.add(members.stream().mapToInt(Integer::intValue).toArray());
        // What stays: bits holding an anchor; in an intact piece without anchors, its largest bit.
        boolean[] keep = new boolean[bits.size()];
        var largest = new HashMap<Integer, Integer>();
        for (int b = 0; b < bits.size(); b++) {
            int[] members = bits.get(b);
            int piece = t.piece[members[0]];
            if (t.pieceAnchored[piece]) {
                for (int i : members) if (t.anchored[i]) { keep[b] = true; break; }
            } else {
                Integer best = largest.get(piece);
                if (best == null || area(t, members) > area(t, bits.get(best))) largest.put(piece, b);
            }
        }
        for (int b : largest.values()) keep[b] = true;
        var floating = new ArrayList<Integer>();
        var kept = new HashMap<Long, List<Integer>>();
        for (int b = 0; b < bits.size(); b++) for (int i : bits.get(b)) {
            if (keep[b]) kept.computeIfAbsent(cell(t.center[i*3], t.center[i*3+1], t.center[i*3+2], MAX_RADIUS), k -> new ArrayList<>()).add(i);
            else floating.add(i);
        }
        if (floating.isEmpty()) return List.of();
        // Room per floating triangle: up to the nearest kept cloth of its own layer, but at least its own size.
        int f = floating.size();
        float[] room = new float[f];
        Integer[] order = new Integer[f];
        for (int q = 0; q < f; q++) {
            int i = floating.get(q);
            room[q] = Math.max(t.extent[i] + MARGIN, Math.min(MAX_RADIUS, nearestKept(t, kept, i) - MARGIN));
            order[q] = q;
        }
        Arrays.sort(order, (a, b) -> Float.compare(room[b], room[a]));
        boolean[] covered = new boolean[f];
        var spatial = new HashMap<Long, List<Integer>>();
        for (int q = 0; q < f; q++) {
            int i = floating.get(q);
            spatial.computeIfAbsent(cell(t.center[i*3], t.center[i*3+1], t.center[i*3+2], MAX_RADIUS), k -> new ArrayList<>()).add(q);
        }
        var result = new ArrayList<SurfaceCutoutApi.Patch>();
        for (int o = 0; o < f && result.size() < budget; o++) {
            int q = order[o];
            if (covered[q]) continue;
            int i = floating.get(q);
            float r = room[q], cx = t.center[i*3], cy = t.center[i*3+1], cz = t.center[i*3+2];
            float nx = t.normal[i*3], ny = t.normal[i*3+1], nz = t.normal[i*3+2];
            covered[q] = true;
            int gx = (int) Math.floor(cx / MAX_RADIUS), gy = (int) Math.floor(cy / MAX_RADIUS), gz = (int) Math.floor(cz / MAX_RADIUS);
            for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
                var list = spatial.get(key(gx + dx, gy + dy, gz + dz));
                if (list != null) for (int other : list) if (!covered[other] && inside(t, floating.get(other), cx, cy, cz, nx, ny, nz, r)) covered[other] = true;
            }
            result.add(new SurfaceCutoutApi.Patch(cloth.model, KEY_PREFIX + clothIndex + ":" + result.size(), cloth.materials,
                    cx, cy, cz, r, r, r, 1f, 0f, 0f, 0, 0, nx, ny, nz, SLAB, animationNear(cuts.all, cx, cy, cz)));
        }
        return result;
    }

    private static float area(Topology t, int[] members) {
        float sum = 0;
        for (int i : members) sum += t.extent[i] * t.extent[i];
        return sum;
    }

    private static int root(int[] parent, int i) {
        while (parent[i] != i) { parent[i] = parent[parent[i]]; i = parent[i]; }
        return i;
    }

    private static void union(int[] parent, int a, int b) {
        int ra = root(parent, a), rb = root(parent, b);
        if (ra != rb) parent[Math.max(ra, rb)] = Math.min(ra, rb);
    }

    /** True when all three corners of triangle {@code i} lie in the patch at (c, r) and its slab. */
    private static boolean inside(Topology t, int i, float cx, float cy, float cz, float nx, float ny, float nz, float r) {
        for (int k = 0; k < 3; k++) {
            float dx = t.corner[i*9+k*3]-cx, dy = t.corner[i*9+k*3+1]-cy, dz = t.corner[i*9+k*3+2]-cz;
            if (dx*dx+dy*dy+dz*dz >= r*r * 0.98f || Math.abs(dx*nx+dy*ny+dz*nz) >= SLAB * 0.9f) return false;
        }
        return true;
    }

    private static float nearestKept(Topology t, Map<Long, List<Integer>> kept, int i) {
        float x = t.center[i*3], y = t.center[i*3+1], z = t.center[i*3+2], nx = t.normal[i*3], ny = t.normal[i*3+1], nz = t.normal[i*3+2];
        int gx = (int) Math.floor(x / MAX_RADIUS), gy = (int) Math.floor(y / MAX_RADIUS), gz = (int) Math.floor(z / MAX_RADIUS);
        float least = Float.MAX_VALUE;
        for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
            var list = kept.get(key(gx + dx, gy + dy, gz + dz));
            if (list == null) continue;
            for (int j : list) for (int k = 0; k < 3; k++) {
                float ex = t.corner[j*9+k*3]-x, ey = t.corner[j*9+k*3+1]-y, ez = t.corner[j*9+k*3+2]-z;
                // Kept cloth of another layer (the far wall of a skirt) lies outside the slab and does not limit it.
                if (Math.abs(ex*nx+ey*ny+ez*nz) >= SLAB + MARGIN) continue;
                least = Math.min(least, (float) Math.sqrt(ex*ex+ey*ey+ez*ez));
            }
        }
        return least;
    }

    private static SurfaceCutoutApi.Animation animationNear(List<SurfaceCutoutApi.Patch> patches, float x, float y, float z) {
        SurfaceCutoutApi.Animation best = null;
        float least = Float.MAX_VALUE;
        for (var p : patches) {
            if (p.animation() == null) continue;
            float dx = p.x() - x, dy = p.y() - y, dz = p.z() - z;
            float d = (float) Math.sqrt(dx * dx + dy * dy + dz * dz) - Math.max(p.rx(), Math.max(p.ry(), p.rz()));
            if (d < least) { least = d; best = p.animation(); }
        }
        return least < ANIMATION_REACH ? best : null;
    }
}
