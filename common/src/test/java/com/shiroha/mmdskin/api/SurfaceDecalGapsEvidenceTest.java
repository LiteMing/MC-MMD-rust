package com.shiroha.mmdskin.api;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.shiroha.mmdskin.surface.Decal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Gap filling on a real wrapped mesh dumped by a pack's harness (every rest position and index, the wrapped
 * material's index ranges, its strips and the region to measure): prints the uncovered area before and after the
 * fills for a range of thresholds, and every enclosed patch. Skipped unless {@code -Dmmdskin.gapCase=<file>} is set
 * (gradle {@code -PgapCase=<file>}).
 */
class SurfaceDecalGapsEvidenceTest {
    @Test
    void wrappedRegion() throws Exception {
        String file = System.getProperty("mmdskin.gapCase");
        assumeTrue(file != null && Files.exists(Path.of(file)));
        JsonObject o = JsonParser.parseString(Files.readString(Path.of(file))).getAsJsonObject();
        float[] p = floats(o.getAsJsonArray("positions"));
        var ia = o.getAsJsonArray("indices");
        int[] indices = new int[ia.size()];
        for (int i = 0; i < indices.length; i++) indices[i] = ia.get(i).getAsInt();
        var ra = o.getAsJsonArray("ranges");
        int[][] ranges = new int[ra.size()][];
        for (int i = 0; i < ranges.length; i++) ranges[i] = new int[]{ra.get(i).getAsJsonArray().get(0).getAsInt(), ra.get(i).getAsJsonArray().get(1).getAsInt()};
        double hw = o.get("halfWidth").getAsDouble();
        var region = o.getAsJsonObject("region");
        // The measured region: below maxY, on the side of x, within reach of it in x.
        float top = region.get("maxY").getAsFloat(), fx = region.get("x").getAsFloat(), reach = region.get("reach").getAsFloat();
        long t0 = System.nanoTime();
        var topology = SurfaceDecalGaps.Topology.of(p, indices, ranges);
        System.out.printf("EVIDENCE topology %d triangles in %.1f ms%n", topology.count(), (System.nanoTime() - t0) / 1e6);
        // Region surface points: each triangle split in 9, with areas.
        var pts = new ArrayList<float[]>();
        for (int[] r : ranges) for (int i = r[0]; i + 2 < r[1]; i += 3) {
            float[] a = at(p, indices[i]), b = at(p, indices[i + 1]), c = at(p, indices[i + 2]);
            float cy = (a[1] + b[1] + c[1]) / 3, cx = (a[0] + b[0] + c[0]) / 3;
            if (!(cy < top && Math.signum(cx) == Math.signum(fx) && Math.abs(cx - fx) < reach)) continue;
            float area = area(a, b, c) / 9;
            int level = 3;
            for (int u = 0; u < level; u++) for (int v = 0; v < level - u; v++) for (int flip = 0; flip < 2; flip++) {
                if (flip == 1 && u + v >= level - 1) continue;
                float s = flip == 1 ? (u + 2f / 3) / level : (u + 1f / 3) / level, w = flip == 1 ? (v + 2f / 3) / level : (v + 1f / 3) / level;
                pts.add(new float[]{a[0] + (b[0] - a[0]) * s + (c[0] - a[0]) * w, a[1] + (b[1] - a[1]) * s + (c[1] - a[1]) * w,
                        a[2] + (b[2] - a[2]) * s + (c[2] - a[2]) * w, area});
            }
        }
        double regionArea = pts.stream().mapToDouble(q -> q[3]).sum();
        // A window left open on purpose: every strip passing within 0.3 of the region point nearest its middle is
        // taken off (window < 0), against the full set (window 0).
        float[] middle = {0, 0, 0};
        for (float[] q : pts) for (int a = 0; a < 3; a++) middle[a] += q[a] / pts.size();
        float[] nearestMiddle = pts.get(0);
        for (float[] q : pts) if (dist(q, middle) < dist(nearestMiddle, middle)) nearestMiddle = q;
        for (double threshold : new double[]{0.02, 0.04, 0.08, 0.1, 0.12, 0.16, 0.25, 0.5, -0.1}) {
            boolean window = threshold < 0;
            var strips = new ArrayList<Decal>();
            for (var e : o.getAsJsonArray("strips")) {
                var s = e.getAsJsonObject();
                float[] points = floats(s.getAsJsonArray("points"));
                if (window && near(points, nearestMiddle, .3f)) continue;
                strips.add(new Decal("skin", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0xffffff, 1, 0, 1, null, points,
                        floats(s.getAsJsonArray("normals")), hw, null, null, 1.2, Math.abs(threshold)));
            }
            var index = new SurfaceDecalGaps.Strips(strips);
            long t1 = System.nanoTime();
            var gaps = SurfaceDecalGaps.gaps(topology, index);
            var fills = new ArrayList<Decal>();
            SurfaceDecalGaps.fill(topology, strips, SurfaceDecalGaps.MAX_FILLS, fills, new IdentityHashMap<>());
            double ms = (System.nanoTime() - t1) / 1e6;
            double before = 0, after = 0, outsideFills = 0;
            for (float[] q : pts) {
                boolean byStrip = covered(strips, q, SurfaceDecalGaps.COVER), byFill = covered(fills, q, 1f);
                if (!byStrip) { before += q[3]; if (!byFill) after += q[3]; }
            }
            var areas = new ArrayList<>(gaps.areas());
            System.out.printf("EVIDENCE %sthreshold %.2f: %d strips, region %.3f, uncovered before %.4f (%.2f%%) after %.4f (%.2f%%); gaps %d (sum %.4f, largest %s), open area (all skin near strips) %.3f; %d fills; %.1f ms%n",
                    window ? "window " : "", Math.abs(threshold), strips.size(), regionArea, before, 100 * before / regionArea, after, 100 * after / regionArea,
                    areas.size(), gaps.gapArea(), areas.isEmpty() ? "-" : String.format("%.4f", areas.get(0)), gaps.openArea(), fills.size(), ms);
        }
        // Component sizes without a threshold: every enclosed patch.
        var all = new ArrayList<Decal>();
        for (var e : o.getAsJsonArray("strips")) {
            var s = e.getAsJsonObject();
            all.add(new Decal("skin", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0xffffff, 1, 0, 1, null, floats(s.getAsJsonArray("points")),
                    floats(s.getAsJsonArray("normals")), hw, null, null, 1.2, Decal.MAX_FILL_GAPS));
        }
        var every = SurfaceDecalGaps.gaps(topology, new SurfaceDecalGaps.Strips(all));
        var sizes = new StringBuilder();
        for (float a : every.areas()) sizes.append(String.format("%.4f ", a));
        System.out.println("EVIDENCE enclosed patches (largest first): " + sizes);
    }

    private static boolean covered(List<Decal> decals, float[] q, float limit) {
        for (Decal d : decals) if (SurfaceDecalGaps.across(d, q[0], q[1], q[2]) < limit) return true;
        return false;
    }

    private static float dist(float[] a, float[] b) {
        return (float) Math.sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]));
    }

    private static boolean near(float[] points, float[] q, float r) {
        for (int i = 0; i + 2 < points.length; i += 3) if (dist(new float[]{points[i], points[i + 1], points[i + 2]}, q) < r) return true;
        return false;
    }

    private static float[] at(float[] p, int i) { return new float[]{p[i * 3], p[i * 3 + 1], p[i * 3 + 2]}; }

    private static float area(float[] a, float[] b, float[] c) {
        float ux = b[0] - a[0], uy = b[1] - a[1], uz = b[2] - a[2], wx = c[0] - a[0], wy = c[1] - a[1], wz = c[2] - a[2];
        float nx = uy * wz - uz * wy, ny = uz * wx - ux * wz, nz = ux * wy - uy * wx;
        return (float) Math.sqrt(nx * nx + ny * ny + nz * nz) / 2;
    }

    private static float[] floats(com.google.gson.JsonArray a) {
        float[] out = new float[a.size()];
        for (int i = 0; i < out.length; i++) out[i] = a.get(i).getAsFloat();
        return out;
    }
}
