package com.shiroha.mmdskin.api;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Runs the island pass on real garments dumped by a pack's damage harness (rest positions, indices, anchors and
 * the patches of a worst case) and writes the derived patches next to them, for the harness to re-check.
 * Skipped unless {@code -Dmmdskin.islandCases=<directory>} is set.
 */
class SurfaceCutoutIslandsCasesTest {
    @Test
    void realGarments() throws Exception {
        String dir = System.getProperty("mmdskin.islandCases");
        assumeTrue(dir != null && Files.isDirectory(Path.of(dir)));
        var gson = new Gson();
        try (var files = Files.list(Path.of(dir))) {
            for (var file : files.filter(f -> f.toString().endsWith(".json") && !f.toString().endsWith(".derived.json")).toList()) {
                var data = gson.fromJson(Files.readString(file), JsonObject.class);
                float[] positions = gson.fromJson(data.get("positions"), float[].class);
                int[] indices = gson.fromJson(data.get("indices"), int[].class);
                float[] anchors = gson.fromJson(data.get("anchors"), float[].class);
                var patches = new ArrayList<SurfaceCutoutApi.Patch>();
                int i = 0;
                for (var row : data.getAsJsonArray("patches")) {
                    var o = row.getAsJsonObject();
                    float[] c = gson.fromJson(o.get("c"), float[].class), r = gson.fromJson(o.get("r"), float[].class);
                    float[] n = gson.fromJson(o.get("n"), float[].class);
                    float half = o.get("half").getAsFloat();
                    patches.add(new SurfaceCutoutApi.Patch("m", "p" + i++, Set.of("cloth"), c[0], c[1], c[2], r[0], r[1], r[2],
                            o.get("s").getAsFloat(), o.get("j").getAsFloat(), 0, 0, o.get("seed").getAsInt(),
                            n[0], n[1], n[2], half, null));
                }
                var cloth = new SurfaceCutoutIslands.Cloth("m", Set.of("cloth"), anchors);
                long t0 = System.nanoTime();
                var topology = SurfaceCutoutIslands.Topology.of(positions, indices, new int[][]{{0, indices.length}}, anchors);
                long t1 = System.nanoTime();
                var derived = SurfaceCutoutIslands.islands(topology, cloth, patches, 0, SurfaceCutoutIslands.MAX_PATCHES);
                long t2 = System.nanoTime();
                System.out.printf("ISLANDS %s: %d triangles, %d patches -> %d derived; topology %.1f ms, islands %.1f ms%n",
                        file.getFileName(), indices.length / 3, patches.size(), derived.size(), (t1 - t0) / 1e6, (t2 - t1) / 1e6);
                List<Map<String, Object>> out = derived.stream().map(p -> Map.<String, Object>of(
                        "c", new float[]{p.x(), p.y(), p.z()}, "r", new float[]{p.rx(), p.ry(), p.rz()}, "s", p.strength(),
                        "n", new float[]{p.nx(), p.ny(), p.nz()}, "half", p.thickness())).toList();
                Files.writeString(Path.of(file.toString().replace(".json", ".derived.json")), gson.toJson(out));
            }
        }
    }
}
