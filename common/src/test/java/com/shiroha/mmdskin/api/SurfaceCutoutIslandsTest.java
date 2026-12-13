package com.shiroha.mmdskin.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SurfaceCutoutIslandsTest {
    /** Sheets in planes z = const, each {@code size} wide and tall in cells of 0.1, two triangles per cell. */
    private record Sheet(float[] positions, int[] indices) {}

    private static Sheet sheets(float size, float... depths) {
        int n = Math.round(size / 0.1f) + 1;
        var p = new float[depths.length * n * n * 3];
        var idx = new ArrayList<Integer>();
        for (int s = 0; s < depths.length; s++) {
            int base = s * n * n;
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
                int v = (base + y * n + x) * 3;
                p[v] = x * 0.1f; p[v + 1] = y * 0.1f; p[v + 2] = depths[s];
            }
            for (int y = 0; y + 1 < n; y++) for (int x = 0; x + 1 < n; x++) {
                int a = base + y * n + x, b = a + 1, c = a + n, d = c + 1;
                idx.addAll(List.of(a, b, d, a, d, c));
            }
        }
        return new Sheet(p, idx.stream().mapToInt(Integer::intValue).toArray());
    }

    /** Anchors along the top edge of each sheet. */
    private static float[] topAnchors(float size, float... depths) {
        var list = new ArrayList<Float>();
        for (float z : depths) for (float x = 0; x <= size; x += 0.2f) list.addAll(List.of(x, size, z));
        var out = new float[list.size()];
        for (int i = 0; i < out.length; i++) out[i] = list.get(i);
        return out;
    }

    private static SurfaceCutoutApi.Patch hole(String key, float x, float y, float z, float rx, float ry, float jagged) {
        return new SurfaceCutoutApi.Patch("m", key, Set.of("cloth"), x, y, z, rx, ry, 0.4f, 1f, jagged, 0f, 0, 12345,
                0, 0, 1, 0.2f, null);
    }

    private static boolean cut(List<SurfaceCutoutApi.Patch> patches, float x, float y, float z) {
        for (var p : patches) if (SurfaceCutoutIslands.cuts(p, x, y, z)) return true;
        return false;
    }

    private static List<SurfaceCutoutApi.Patch> run(Sheet sheet, float[] anchors, List<SurfaceCutoutApi.Patch> holes) {
        var cloth = new SurfaceCutoutIslands.Cloth("m", Set.of("cloth"), anchors);
        var topology = SurfaceCutoutIslands.Topology.of(sheet.positions, sheet.indices,
                new int[][]{{0, sheet.indices.length}}, anchors);
        return SurfaceCutoutIslands.islands(topology, cloth, holes, 0, SurfaceCutoutIslands.MAX_PATCHES);
    }

    /** Share of triangle centroids in the region that the patches cut. */
    private static double cutShare(Sheet sheet, List<SurfaceCutoutApi.Patch> patches, java.util.function.Predicate<float[]> region) {
        int inside = 0, removed = 0;
        for (int i = 0; i < sheet.indices.length; i += 3) {
            float[] c = new float[3];
            for (int k = 0; k < 3; k++) for (int a = 0; a < 3; a++) c[a] += sheet.positions[sheet.indices[i + k] * 3 + a] / 3;
            if (!region.test(c)) continue;
            inside++;
            if (cut(patches, c[0], c[1], c[2])) removed++;
        }
        return inside == 0 ? 0 : (double) removed / inside;
    }

    @Test
    void clothBelowABandCutAcrossTheWholeSheetIsCutAway() {
        var sheet = sheets(4, 0);
        // A band of overlapping jagged holes right across at y = 2.
        var holes = new ArrayList<SurfaceCutoutApi.Patch>();
        for (float x = -0.4f; x <= 4.4f; x += 0.5f) holes.add(hole("h" + x, x, 2f, 0, 0.45f, 0.3f, 0.6f));
        var derived = run(sheet, topAnchors(4, 0), holes);
        assertFalse(derived.isEmpty());
        var all = new ArrayList<>(holes);
        all.addAll(derived);
        assertEquals(1.0, cutShare(sheet, all, c -> c[1] < 1.6f), 1e-9, "everything below the band falls");
        assertEquals(0.0, cutShare(sheet, derived, c -> c[1] > 2.5f), 1e-9, "derived patches leave the hanging cloth");
        assertTrue(derived.stream().allMatch(p -> p.key().startsWith(SurfaceCutoutIslands.KEY_PREFIX)));
        assertTrue(derived.size() < 200, "few patches: " + derived.size());
    }

    @Test
    void onePathCutDisconnectsTheClothAndPreservesTheOtherSurfaceLayer() {
        var sheet = sheets(4, 0, .35f);
        var path = new SurfaceCutoutApi.PathCutout("m", "scissor", Set.of("cloth"),
                new float[]{-.2f, 2f, 0, 4.2f, 2f, 0}, new float[]{0, 0, 1, 0, 0, 1},
                .16f, .12f, .02f, 0x332211);
        var cloth = new SurfaceCutoutIslands.Cloth("m", Set.of("cloth"), topAnchors(4, 0, .35f));
        var topology = SurfaceCutoutIslands.Topology.of(sheet.positions, sheet.indices,
                new int[][]{{0, sheet.indices.length}}, cloth.anchors());
        var derived = SurfaceCutoutIslands.islands(topology, cloth, List.of(), List.of(path), 0,
                SurfaceCutoutIslands.MAX_PATCHES);
        assertFalse(derived.isEmpty());
        assertEquals(1.0, cutShare(sheet, derived, c -> c[2] < .1f && c[1] < 1.6f), 1e-9);
        assertEquals(0.0, cutShare(sheet, derived, c -> c[2] > .3f), 1e-9);
    }

    @Test
    void aBridgeOfClothKeepsTheLowerPart() {
        var sheet = sheets(4, 0);
        // Holes from both sides (to -0.7..1.7 and 2.3..4.7), leaving a 0.6 wide bridge in the middle.
        var holes = List.of(hole("l", 0.5f, 2f, 0, 1.2f, 0.3f, 0f), hole("r", 3.5f, 2f, 0, 1.2f, 0.3f, 0f));
        assertTrue(run(sheet, topAnchors(4, 0), holes).isEmpty());
    }

    @Test
    void aSliverBetweenTwoCloseHolesIsRemoved() {
        var sheet = sheets(4, 0);
        // Four holes whose rims overlap pairwise enclose a small island of cloth around (2, 2).
        var holes = List.of(hole("a", 1.45f, 2f, 0, 0.5f, 0.5f, 0f), hole("b", 2.55f, 2f, 0, 0.5f, 0.5f, 0f),
                hole("c", 2f, 2.55f, 0, 0.5f, 0.5f, 0f), hole("d", 2f, 1.45f, 0, 0.5f, 0.5f, 0f));
        assertTrue(cutShare(sheet, holes, c -> Math.abs(c[0] - 2f) < 0.06f && Math.abs(c[1] - 2f) < 0.06f) < 1, "an island is left");
        var derived = run(sheet, topAnchors(4, 0), holes);
        var all = new ArrayList<>(holes);
        all.addAll(derived);
        assertEquals(1.0, cutShare(sheet, all, c -> Math.abs(c[0] - 2f) < 0.1f && Math.abs(c[1] - 2f) < 0.1f), 1e-9);
        assertEquals(0.0, cutShare(sheet, derived, c -> c[1] < 1f || c[1] > 3f), 1e-9);
    }

    @Test
    void theFarWallOfADoubleLayerStays() {
        var sheet = sheets(4, 0, 0.35f);
        var holes = new ArrayList<SurfaceCutoutApi.Patch>();
        for (float x = -0.4f; x <= 4.4f; x += 0.5f) holes.add(hole("h" + x, x, 2f, 0, 0.45f, 0.3f, 0.3f));
        var derived = run(sheet, topAnchors(4, 0, 0.35f), holes);
        var all = new ArrayList<>(holes);
        all.addAll(derived);
        assertEquals(1.0, cutShare(sheet, all, c -> c[2] < 0.1f && c[1] < 1.6f), 1e-9);
        assertEquals(0.0, cutShare(sheet, all, c -> c[2] > 0.3f), 1e-9, "the other layer keeps hanging");
    }

    @Test
    void withoutAnchorsTheLargestBitStays() {
        var sheet = sheets(4, 0);
        var holes = new ArrayList<SurfaceCutoutApi.Patch>();
        for (float x = -0.4f; x <= 4.4f; x += 0.5f) holes.add(hole("h" + x, x, 1f, 0, 0.45f, 0.3f, 0f));
        var derived = run(sheet, new float[0], holes);
        assertEquals(0.0, cutShare(sheet, derived, c -> c[1] > 1.5f), 1e-9, "the larger upper part stays");
        var all = new ArrayList<>(holes);
        all.addAll(derived);
        assertEquals(1.0, cutShare(sheet, all, c -> c[1] < 0.6f), 1e-9);
    }

    @Test
    void derivedPatchesFollowTheGrowthOfAnimatedHoles() {
        var sheet = sheets(4, 0);
        var anim = new SurfaceCutoutApi.Animation(100, 18, 0.1f, 12, 0x200000, 0xffcc00, 1f);
        var holes = new ArrayList<SurfaceCutoutApi.Patch>();
        for (float x = -0.4f; x <= 4.4f; x += 0.5f) holes.add(hole("h" + x, x, 2f, 0, 0.45f, 0.3f, 0f).animatedForTest(anim));
        var derived = run(sheet, topAnchors(4, 0), holes);
        assertFalse(derived.isEmpty());
        assertTrue(derived.stream().filter(p -> p.y() > 1.2f).allMatch(p -> p.animation() == anim));
    }

    @Test
    void invalidClothsAreRejected() {
        assertFalse(SurfaceCutoutApi.setCloth("", new String[]{"a"}, new float[0]));
        assertFalse(SurfaceCutoutApi.setCloth("m", new String[0], new float[0]));
        assertFalse(SurfaceCutoutApi.setCloth("m", new String[]{"a"}, new float[]{1, 2}));
        assertFalse(SurfaceCutoutApi.setCloth("m", new String[]{"a"}, new float[]{1, 2, Float.NaN}));
        assertTrue(SurfaceCutoutApi.setCloth("test-model", new String[]{"a", "a"}, new float[]{1, 2, 3}));
        SurfaceCutoutApi.clearCloths("test-model");
    }
}
