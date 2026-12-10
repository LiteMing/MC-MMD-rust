package com.shiroha.mmdskin.api;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Scratch harness: island cleanup and the shader's cutout grid on garments and patch lists dumped by a pack harness
 * (mesh_<part>.json and snapshot files). Skipped unless -Dmmdskin.drawCases=<directory>.
 */
class SurfaceCutoutDrawCasesTest {
    interface Pred { boolean cut(int tri, float x, float y, float z); }

    record Mesh(String part, int order, float[] positions, int[] indices, int[] material, List<String> names, float[] anchors,
                SurfaceCutoutIslands.Topology topology, float[] area, boolean[] eval) {}

    record Result(double visible, double floating, int floatingBits, double keptExtra, int keptExtraBits, double total, double detached, double detachedSleeve, int detachedBits) {}

    @Test
    void drawCases() throws Exception {
        String dir = System.getProperty("mmdskin.drawCases");
        assumeTrue(dir != null && Files.isDirectory(Path.of(dir)));
        var gson = new Gson();
        var meshes = new ArrayList<Mesh>();
        try (var files = Files.list(Path.of(dir))) {
            for (var file : files.filter(f -> f.getFileName().toString().startsWith("mesh_")).sorted().toList()) {
                var o = gson.fromJson(Files.readString(file), JsonObject.class);
                var pos = new ArrayList<Float>();
                var idx = new ArrayList<Integer>();
                var mat = new ArrayList<Integer>();
                var names = new ArrayList<String>();
                for (var e : o.getAsJsonObject("materials").entrySet()) {
                    names.add(e.getKey());
                    float[] p = gson.fromJson(e.getValue().getAsJsonObject().get("positions"), float[].class);
                    int[] ix = gson.fromJson(e.getValue().getAsJsonObject().get("indices"), int[].class);
                    int base = pos.size() / 3;
                    for (float v : p) pos.add(v);
                    for (int i = 0; i < ix.length; i++) { idx.add(ix[i] + base); if (i % 3 == 0) mat.add(names.size() - 1); }
                }
                float[] positions = new float[pos.size()];
                for (int i = 0; i < positions.length; i++) positions[i] = pos.get(i);
                int[] indices = idx.stream().mapToInt(Integer::intValue).toArray();
                float[] anchors = gson.fromJson(o.get("anchors"), float[].class);
                var t = SurfaceCutoutIslands.Topology.of(positions, indices, new int[][]{{0, indices.length}}, anchors);
                float[] area = new float[t.count()];
                for (int i = 0; i < t.count(); i++) {
                    float[] c = t.corner();
                    float ux = c[i*9+3]-c[i*9], uy = c[i*9+4]-c[i*9+1], uz = c[i*9+5]-c[i*9+2];
                    float wx = c[i*9+6]-c[i*9], wy = c[i*9+7]-c[i*9+1], wz = c[i*9+8]-c[i*9+2];
                    float nx = uy*wz-uz*wy, ny = uz*wx-ux*wz, nz = ux*wy-uy*wx;
                    area[i] = (float) Math.sqrt(nx*nx+ny*ny+nz*nz) / 2;
                }
                float[] evalAnchors = o.has("evalAnchors") ? gson.fromJson(o.get("evalAnchors"), float[].class) : anchors;
                var evalT = SurfaceCutoutIslands.Topology.of(positions, indices, new int[][]{{0, indices.length}}, evalAnchors);
                meshes.add(new Mesh(o.get("part").getAsString(), o.get("order").getAsInt(), positions, indices,
                        mat.stream().mapToInt(Integer::intValue).toArray(), names, anchors, t, area, evalT.anchored()));
            }
        }
        meshes.sort((a, b) -> Integer.compare(a.order, b.order));
        Class<?> gridClass = Class.forName("com.shiroha.mmdskin.render.shader.SurfaceCutoutGrid");
        Method build = gridClass.getDeclaredMethod("build", List.class, int.class);
        build.setAccessible(true);
        String only = System.getProperty("mmdskin.drawOnly", "");
        try (var files = Files.list(Path.of(dir))) {
            for (var file : files.filter(f -> !f.getFileName().toString().startsWith("mesh_") && f.toString().endsWith(".json")
                    && f.getFileName().toString().contains(only)).sorted().toList()) {
                var o = gson.fromJson(Files.readString(file), JsonObject.class);
                var patches = new ArrayList<SurfaceCutoutApi.Patch>();
                for (var row : o.getAsJsonArray("patches")) {
                    var p = row.getAsJsonObject();
                    float[] c = gson.fromJson(p.get("c"), float[].class), r = gson.fromJson(p.get("r"), float[].class);
                    float[] n = gson.fromJson(p.get("n"), float[].class);
                    String[] mats = gson.fromJson(p.get("materials"), String[].class);
                    patches.add(new SurfaceCutoutApi.Patch("m", "rest:battle_damage/" + p.get("id").getAsString(), Set.of(mats),
                            c[0], c[1], c[2], r[0], r[1], r[2], p.get("s").getAsFloat(), p.get("j").getAsFloat(),
                            p.get("ew").getAsFloat(), p.get("rgb").getAsInt(), p.get("seed").getAsInt(), n[0], n[1], n[2],
                            p.get("half").getAsFloat(), null));
                }
                var derived = new ArrayList<SurfaceCutoutApi.Patch>();
                var cloths = new ArrayList<SurfaceCutoutIslands.Cloth>();
                for (int i = 0; i < meshes.size(); i++) {
                    var m = meshes.get(i);
                    var cloth = new SurfaceCutoutIslands.Cloth("m", Set.copyOf(m.names), m.anchors);
                    cloths.add(cloth);
                    if (derived.size() < SurfaceCutoutIslands.MAX_PATCHES)
                        derived.addAll(SurfaceCutoutIslands.islands(m.topology, cloth, patches, i, SurfaceCutoutIslands.MAX_PATCHES - derived.size()));
                }
                var all = new ArrayList<>(patches);
                all.addAll(derived);
                var line = new StringBuilder(String.format("%-22s patches %4d derived %3d", file.getFileName(), patches.size(), derived.size()));
                for (int i = 0; i < meshes.size(); i++) {
                    var m = meshes.get(i);
                    var cloth = cloths.get(i);
                    long own = patches.stream().filter(p -> p.materials().stream().anyMatch(cloth.materials()::contains)).count();
                    if (own == 0) continue;
                    var before = cpu(m, cloth, patches);
                    var after = cpu(m, cloth, all);
                    var shader = shader(m, all, build);
                    Result rb = analyze(m, before), ra = analyze(m, after), rs = analyze(m, shader);
                    // Area the shader draws where the CPU (all patches) says the cloth is cut.
                    double resurrected = 0;
                    var t = m.topology;
                    for (int k = 0; k < t.count(); k++) {
                        float[] c = t.center();
                        if (after.cut(k, c[k*3], c[k*3+1], c[k*3+2]) && !shader.cut(k, c[k*3], c[k*3+1], c[k*3+2])) resurrected += m.area[k];
                    }
                    double total = rb.total;
                    line.append(String.format(" | %s open %4.1f%% fb %5.2f%%/%d ca %5.2f%%/%d sh %5.2f%%/%d res %5.2f%% DETACHED cpu %5.2f%% (sleeve %5.2f%%, %d bits) shader %5.2f%% (sleeve %5.2f%%, %d bits) noCleanup %5.2f%%",
                            m.part, 100 * (1 - rb.visible / total), 100 * rb.floating / total, rb.floatingBits,
                            100 * ra.floating / total, ra.floatingBits, 100 * rs.floating / total, rs.floatingBits,
                            100 * resurrected / total, 100 * ra.detached / total, 100 * ra.detachedSleeve / total, ra.detachedBits,
                            100 * rs.detached / total, 100 * rs.detachedSleeve / total, rs.detachedBits, 100 * rb.detached / total));
                }
                System.out.println("DRAW " + line);
            }
        }
    }

    /** As the island pass: every patch that shares a material, no per-cell limit. */
    static Pred cpu(Mesh m, SurfaceCutoutIslands.Cloth cloth, List<SurfaceCutoutApi.Patch> patches) {
        var mine = new ArrayList<SurfaceCutoutApi.Patch>();
        for (var p : patches) if (p.strength() > 0 && p.materials().stream().anyMatch(cloth.materials()::contains)) mine.add(p);
        var grid = new HashMap<Long, List<SurfaceCutoutApi.Patch>>();
        for (var p : mine) {
            float s = (float) Math.sqrt(p.strength() + .475f);
            for (int x = fl(p.x() - p.rx() * s); x <= fl(p.x() + p.rx() * s); x++)
                for (int y = fl(p.y() - p.ry() * s); y <= fl(p.y() + p.ry() * s); y++)
                    for (int z = fl(p.z() - p.rz() * s); z <= fl(p.z() + p.rz() * s); z++)
                        grid.computeIfAbsent(key(x, y, z), k -> new ArrayList<>()).add(p);
        }
        return (tri, x, y, z) -> {
            var list = grid.get(key(fl(x), fl(y), fl(z)));
            if (list != null) for (var p : list) if (SurfaceCutoutIslands.cuts(p, x, y, z)) return true;
            return false;
        };
    }

    /** As the shader: per material, the grid's (at most four) patches of the fragment's cell. */
    static Pred shader(Mesh m, List<SurfaceCutoutApi.Patch> patches, Method build) throws Exception {
        int n = m.names.size();
        Object[] builds = new Object[n];
        for (int i = 0; i < n; i++) {
            var matching = new ArrayList<SurfaceCutoutApi.Patch>();
            for (var p : patches) if (p.matches("m", m.names.get(i))) matching.add(p);
            builds[i] = matching.isEmpty() ? null : build.invoke(null, matching, SurfaceCutoutApi.LIMIT);
        }
        Class<?> b = Class.forName("com.shiroha.mmdskin.render.shader.SurfaceCutoutGrid$Build");
        Method origin = acc(b, "origin"), cell = acc(b, "cell"), nx = acc(b, "nx"), ny = acc(b, "ny"), nz = acc(b, "nz"), rows = acc(b, "rows");
        Method at = b.getDeclaredMethod("at", int.class, int.class, int.class, int.class);
        var slotField = Class.forName("com.shiroha.mmdskin.render.shader.SurfaceCutoutGrid").getDeclaredField("SLOTS");
        slotField.setAccessible(true);
        final int slots = Integer.getInteger("mmdskin.drawSlots", slotField.getInt(null));
        at.setAccessible(true);
        float[][] o = new float[n][];
        float[] c = new float[n];
        int[][] dims = new int[n][];
        @SuppressWarnings("unchecked") List<SurfaceCutoutApi.Patch>[] r = new List[n];
        for (int i = 0; i < n; i++) if (builds[i] != null) {
            o[i] = (float[]) origin.invoke(builds[i]);
            c[i] = (float) cell.invoke(builds[i]);
            dims[i] = new int[]{(int) nx.invoke(builds[i]), (int) ny.invoke(builds[i]), (int) nz.invoke(builds[i])};
            r[i] = (List<SurfaceCutoutApi.Patch>) rows.invoke(builds[i]);
        }
        return (tri, x, y, z) -> {
            int i = m.material[tri];
            if (builds[i] == null) return false;
            int cx = (int) Math.floor((x - o[i][0]) / c[i]), cy = (int) Math.floor((y - o[i][1]) / c[i]), cz = (int) Math.floor((z - o[i][2]) / c[i]);
            if (cx < 0 || cy < 0 || cz < 0 || cx >= dims[i][0] || cy >= dims[i][1] || cz >= dims[i][2]) return false;
            try {
                for (int s = 0; s < slots; s++) {
                    int id = (int) at.invoke(builds[i], cx, cy, cz, s);
                    if (id == 0xffff) return false;
                    if (SurfaceCutoutIslands.cuts(r[i].get(id), x, y, z)) return true;
                }
            } catch (Exception e) { throw new RuntimeException(e); }
            return false;
        };
    }

    private static Method acc(Class<?> c, String name) throws Exception {
        Method m = c.getDeclaredMethod(name);
        m.setAccessible(true);
        return m;
    }

    /** The island pass's joining and keep rule for an arbitrary cut test; areas are true triangle areas. */
    static Result analyze(Mesh m, Pred cut) {
        var t = m.topology;
        int n = t.count();
        boolean[] visible = new boolean[n];
        double total = 0, vis = 0;
        for (int i = 0; i < n; i++) {
            total += m.area[i];
            visible[i] = !cut.cut(i, t.center()[i*3], t.center()[i*3+1], t.center()[i*3+2]);
            if (visible[i]) vis += m.area[i];
        }
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;
        for (int w = 0; w < t.around().length; w++) {
            int[] list = t.around()[w];
            if (list.length < 2) continue;
            int first = -1;
            for (int i : list) {
                if (!visible[i]) continue;
                if (cut.cut(i, t.vertex()[w*3], t.vertex()[w*3+1], t.vertex()[w*3+2])) continue;
                if (first < 0) first = i; else union(parent, first, i);
            }
        }
        for (int i = 0; i < n; i++) {
            if (!visible[i]) continue;
            int[] next = t.neighbours()[i];
            float[] along = t.edgePoints()[i];
            for (int j = 0; j < next.length; j++) {
                int other = next[j];
                if (other < i || !visible[other] || root(parent, i) == root(parent, other)) continue;
                for (int s = 0; s < 3; s++) {
                    int a = j * 9 + s * 3;
                    if (!cut.cut(i, along[a], along[a+1], along[a+2])) { union(parent, i, other); break; }
                }
            }
        }
        var bits = new LinkedHashMap<Integer, double[]>(); // root -> area, anchored, piece, eval-anchored, sleeve area
        for (int i = 0; i < n; i++) if (visible[i]) {
            final int piece = t.piece()[i];
            var b = bits.computeIfAbsent(root(parent, i), k -> new double[]{0, 0, piece, 0, 0});
            b[0] += m.area[i];
            if (t.anchored()[i]) b[1] = 1;
            if (m.eval[i]) b[3] = 1;
            if (Math.abs(t.center()[i*3]) > 1.6f) b[4] += m.area[i];
        }
        double detached = 0, detachedSleeve = 0;
        int detachedBits = 0;
        for (var b : bits.values()) if (b[3] == 0) { detached += b[0]; detachedSleeve += b[4]; detachedBits++; }
        var largest = new HashMap<Integer, Integer>();
        var largestKept = new HashMap<Integer, Integer>();
        for (var e : bits.entrySet()) {
            int piece = (int) e.getValue()[2];
            if (t.pieceAnchored()[piece]) {
                if (e.getValue()[1] > 0) {
                    Integer best = largestKept.get(piece);
                    if (best == null || e.getValue()[0] > bits.get(best)[0]) largestKept.put(piece, e.getKey());
                }
            } else {
                Integer best = largest.get(piece);
                if (best == null || e.getValue()[0] > bits.get(best)[0]) largest.put(piece, e.getKey());
            }
        }
        double floating = 0, keptExtra = 0;
        int floatingBits = 0, keptExtraBits = 0;
        for (var e : bits.entrySet()) {
            int piece = (int) e.getValue()[2];
            boolean keep = t.pieceAnchored()[piece] ? e.getValue()[1] > 0 : largest.get(piece).equals(e.getKey());
            if (!keep) { floating += e.getValue()[0]; floatingBits++; }
            else if (t.pieceAnchored()[piece] && !largestKept.get(piece).equals(e.getKey())) { keptExtra += e.getValue()[0]; keptExtraBits++; }
        }
        return new Result(vis, floating, floatingBits, keptExtra, keptExtraBits, total, detached, detachedSleeve, detachedBits);
    }

    private static int fl(float v) { return (int) Math.floor(v / .5f); }
    private static long key(int x, int y, int z) { return ((long) (x & 0x1fffff) << 42) | ((long) (y & 0x1fffff) << 21) | (z & 0x1fffff); }
    private static int root(int[] p, int i) { while (p[i] != i) { p[i] = p[p[i]]; i = p[i]; } return i; }
    private static void union(int[] p, int a, int b) { int ra = root(p, a), rb = root(p, b); if (ra != rb) p[Math.max(ra, rb)] = Math.min(ra, rb); }
}
