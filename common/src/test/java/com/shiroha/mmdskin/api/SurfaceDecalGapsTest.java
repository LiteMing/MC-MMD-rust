package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.surface.Decal;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SurfaceDecalGapsTest {
    /** A sheet in the plane z = 0 from (x0, y0), {@code size} wide and tall in cells of 0.1, two triangles per cell. */
    private record Sheet(float[] positions, int[] indices) {}

    private static Sheet sheet(float x0, float y0, float size) {
        int n = Math.round(size / 0.1f) + 1;
        var p = new float[n * n * 3];
        var idx = new ArrayList<Integer>();
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
            int v = (y * n + x) * 3;
            p[v] = x0 + x * 0.1f; p[v + 1] = y0 + y * 0.1f; p[v + 2] = 0;
        }
        for (int y = 0; y + 1 < n; y++) for (int x = 0; x + 1 < n; x++) {
            int a = y * n + x, b = a + 1, c = a + n, d = c + 1;
            idx.addAll(List.of(a, b, d, a, d, c));
        }
        return new Sheet(p, idx.stream().mapToInt(Integer::intValue).toArray());
    }

    private static Decal strip(float ax, float ay, float bx, float by, double fillGaps) {
        return new Decal("skin", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0xf0e8d8, 1, 0, 11, null,
                new float[]{ax, ay, 0, bx, by, 0}, new float[]{0, 0, 1, 0, 0, 1}, .3,
                "rest:textures/surface/bandage.png", new float[]{0, .25f, 1, .75f}, 1.2, fillGaps);
    }

    /** Two rows and two columns of strips 0.3 wide around (cx, cy), leaving a hole of side {@code hole} between them. */
    private static List<Decal> frame(float cx, float cy, float hole, double fillGaps) {
        float o = hole / 2 + .3f;
        return List.of(strip(cx - 1.2f, cy - o, cx + 1.2f, cy - o, fillGaps), strip(cx - 1.2f, cy + o, cx + 1.2f, cy + o, fillGaps),
                strip(cx - o, cy - 1.2f, cx - o, cy + 1.2f, fillGaps), strip(cx + o, cy - 1.2f, cx + o, cy + 1.2f, fillGaps));
    }

    private static SurfaceDecalGaps.Topology topology(Sheet s) {
        return SurfaceDecalGaps.Topology.of(s.positions, s.indices, new int[][]{{0, s.indices.length}});
    }

    private static List<Decal> run(SurfaceDecalGaps.Topology t, List<Decal> strips) {
        var out = new ArrayList<Decal>();
        var sources = new IdentityHashMap<Decal, Decal>();
        SurfaceDecalGaps.fill(t, strips, SurfaceDecalGaps.MAX_FILLS, out, sources);
        for (Decal fill : out) assertTrue(strips.contains(sources.get(fill)), "each fill names its strip");
        return out;
    }

    private static boolean covered(List<Decal> decals, float x, float y) {
        for (Decal d : decals) if (SurfaceDecalGaps.across(d, x, y, 0) < 1) return true;
        return false;
    }

    /** Share of the grid points (0.02 apart) in the region that the decals draw over. */
    private static double share(List<Decal> decals, float x0, float y0, float x1, float y1, Predicate<float[]> region) {
        int inside = 0, hit = 0;
        for (float x = x0; x <= x1; x += .02f) for (float y = y0; y <= y1; y += .02f) {
            if (!region.test(new float[]{x, y})) continue;
            inside++;
            if (covered(decals, x, y)) hit++;
        }
        return inside == 0 ? 0 : (double) hit / inside;
    }

    @Test
    void stripCoverageFollowsTheShaderBand() {
        var d = strip(0, 0, 2, 0, 0);
        assertEquals(0, SurfaceDecalGaps.across(d, 1, 0, 0), 1e-6);
        assertEquals(.5, SurfaceDecalGaps.across(d, 1, .15f, 0), 1e-5);
        assertEquals(.5, SurfaceDecalGaps.across(d, 1, .15f, .1f), 1e-5, "measured in the surface plane");
        assertTrue(SurfaceDecalGaps.across(d, 1, 0, .31f) > 1, "beyond the slab of the band");
        assertTrue(SurfaceDecalGaps.across(d, 2.2f, 0, 0) < 1, "round end");
        assertTrue(SurfaceDecalGaps.across(d, 1, .31f, 0) > 1);
    }

    @Test
    void aSmallHoleTheStripsEncloseIsFilledInTheirLook() {
        var t = topology(sheet(0, 0, 4));
        var strips = frame(2, 2, .4f, .25);
        Predicate<float[]> hole = c -> Math.abs(c[0] - 2) < .2f && Math.abs(c[1] - 2) < .2f;
        assertTrue(share(strips, 1.7f, 1.7f, 2.3f, 2.3f, hole) < .5, "the frame leaves the hole open");
        var fills = run(t, strips);
        assertFalse(fills.isEmpty());
        var all = new ArrayList<>(strips);
        all.addAll(fills);
        assertEquals(1.0, share(all, 1.7f, 1.7f, 2.3f, 2.3f, hole), 1e-9, "the hole is covered");
        // Outside the frame the skin stays open: no fill reaches it.
        assertEquals(0.0, share(fills, 0, 0, 4, 4, c -> Math.abs(c[0] - 2) > 1.05f || Math.abs(c[1] - 2) > 1.05f), 1e-9);
        for (Decal f : fills) {
            assertTrue(f.isGapFill() && !f.fillsGaps() && f.isStrip(), "a derived strip");
            assertEquals("rest:textures/surface/bandage.png", f.texture());
            assertArrayEquals(new float[]{0, .25f, 1, .75f}, f.uv());
            assertEquals(0xf0e8d8, f.rgb());
            assertEquals(1.2, f.relief(), 1e-9);
            assertTrue(f.halfWidth() <= .45, "width " + f.halfWidth());
        }
        assertTrue(fills.size() <= 4, "a few short strips: " + fills.size());
    }

    @Test
    void aHoleLargerThanTheThresholdStaysOpen() {
        var t = topology(sheet(0, 0, 4));
        assertTrue(run(t, frame(2, 2, .4f, .1)).isEmpty(), "0.16 of skin is more than 0.1");
        assertTrue(run(t, frame(2, 2, 1f, .5)).isEmpty(), "a hole of 1 is more than 0.5");
        // Strips that do not ask for it fill nothing.
        assertTrue(run(t, frame(2, 2, .4f, 0).stream().filter(Decal::fillsGaps).toList()).isEmpty());
    }

    @Test
    void fillGapsIsReadFromJsonAndTagsOnStripsOnly() {
        var json = com.google.gson.JsonParser.parseString("""
                {"material": "skin", "style": 6, "points": [0, 0, 0, 1, 0, 0], "pointNormals": [0, 0, 1, 0, 0, 1],
                 "halfWidth": 0.2, "rgb": 16777215, "opacity": 1, "fillGaps": 0.12}""");
        var d = SurfaceCanvasApi.decalFromJson(json);
        assertEquals(.12, d.fillGaps(), 1e-9);
        assertTrue(d.fillsGaps());
        assertEquals(d, Decal.fromTag(d.toTag()));
        assertEquals(0, Decal.fromTag(strip(0, 0, 1, 0, 0).toTag()).fillGaps());
        var huge = SurfaceCanvasApi.decalFromJson(com.google.gson.JsonParser.parseString(json.toString().replace("0.12", "99")));
        assertEquals(Decal.MAX_FILL_GAPS, huge.fillGaps(), 1e-9);
        var negative = SurfaceCanvasApi.decalFromJson(com.google.gson.JsonParser.parseString(json.toString().replace("0.12", "-1")));
        assertEquals(0, negative.fillGaps(), 1e-9, "JSON cannot make a derived fill");
        var preset = SurfaceCanvasApi.decalFromJson(com.google.gson.JsonParser.parseString("""
                {"material": "skin", "style": 3, "x": 0, "y": 0, "z": 0, "rx": .2, "ry": .2, "rz": .2, "rgb": 1, "opacity": 1,
                 "fillGaps": 0.3}"""));
        assertEquals(0, preset.fillGaps(), "only strips fill gaps");
        assertThrows(IllegalArgumentException.class, () -> strip(0, 0, 1, 0, 5));
        assertThrows(IllegalArgumentException.class, () -> strip(0, 0, 1, 0, -.5));
    }

    @Test
    void aHoleReachingAnOpenEdgeOfTheMeshStaysOpen() {
        // The left column of the frame lies off the sheet: the hole runs out over the sheet's open left edge.
        var t = topology(sheet(1.85f, 0, 2));
        var strips = frame(2, 1, .4f, .25);
        assertTrue(run(t, strips).isEmpty());
        // The same hole with the sheet going on to the left (so the left strip encloses it) is filled.
        assertFalse(run(topology(sheet(0, 0, 4)), frame(2, 1, .4f, .25)).isEmpty());
    }

    @Test
    void anEdgeWhereAnotherMaterialGoesOnClosesTheHole() {
        // One sheet, two materials: x < 1.9 (rows split by triangle) is "skin", the rest another material.
        var s = sheet(0, 0, 4);
        var skin = new ArrayList<Integer>();
        var other = new ArrayList<Integer>();
        for (int i = 0; i < s.indices.length; i += 3) {
            float cx = 0;
            for (int k = 0; k < 3; k++) cx += s.positions[s.indices[i + k] * 3] / 3;
            var into = cx < 1.9f ? skin : other;
            for (int k = 0; k < 3; k++) into.add(s.indices[i + k]);
        }
        int[] ordered = new int[s.indices.length];
        for (int i = 0; i < skin.size(); i++) ordered[i] = skin.get(i);
        for (int i = 0; i < other.size(); i++) ordered[skin.size() + i] = other.get(i);
        var t = SurfaceDecalGaps.Topology.of(s.positions, ordered, new int[][]{{0, skin.size()}});
        // Strips only on the skin side: their hole reaches the border, which the other material continues.
        var fills = run(t, frame(2, 2, .4f, .25));
        assertFalse(fills.isEmpty());
        var all = new ArrayList<>(frame(2, 2, .4f, .25));
        all.addAll(fills);
        assertEquals(1.0, share(all, 1.7f, 1.7f, 1.88f, 2.3f, c -> c[0] < 1.88f && Math.abs(c[1] - 2) < .2f && c[0] > 1.8f), 1e-9);
        // Cut away from the mesh instead (no other material), the border is an open edge.
        int[] alone = java.util.Arrays.copyOf(ordered, skin.size());
        assertTrue(run(SurfaceDecalGaps.Topology.of(s.positions, alone, new int[][]{{0, alone.length}}), frame(2, 2, .4f, .25)).isEmpty());
    }

    @Test
    void aFillStaysNarrowWhereOpenSkinIsNear() {
        var t = topology(sheet(0, 0, 4));
        // A long thin gap between two strips 0.14 apart, closed at both ends by cross strips.
        var strips = List.of(strip(.8f, 1.63f, 3.2f, 1.63f, .5), strip(.8f, 2.37f, 3.2f, 2.37f, .5),
                strip(1.1f, 1.2f, 1.1f, 2.8f, .5), strip(2.9f, 1.2f, 2.9f, 2.8f, .5));
        var fills = run(t, strips);
        assertFalse(fills.isEmpty());
        var all = new ArrayList<>(strips);
        all.addAll(fills);
        assertEquals(1.0, share(all, 1.4f, 1.9f, 2.6f, 2.1f, c -> true), 1e-9);
        assertEquals(0.0, share(fills, 0, 0, 4, 4, c -> c[1] < 1.3f || c[1] > 2.7f || c[0] < .78f || c[0] > 3.22f), 1e-9,
                "no fill reaches the open skin around");
    }

    @Test
    void theBudgetCapsTheFills() {
        var t = topology(sheet(0, 0, 4));
        var out = new ArrayList<Decal>();
        assertEquals(1, SurfaceDecalGaps.fill(t, frame(2, 2, .4f, .25), 1, out, new IdentityHashMap<>()));
        assertEquals(1, out.size());
        assertEquals(0, SurfaceDecalGaps.fill(t, frame(2, 2, .4f, .25), 0, new ArrayList<>(), new IdentityHashMap<>()));
    }

    @Test
    void transparentAndWildcardStripsAreNotSources() {
        var faint = new Decal("skin", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0xffffff, .3, 0, 1, null,
                new float[]{0, 0, 0, 1, 0, 0}, new float[]{0, 0, 1, 0, 0, 1}, .2, null, null, 0, .2);
        var wild = new Decal("*", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0xffffff, 1, 0, 1, null,
                new float[]{0, 0, 0, 1, 0, 0}, new float[]{0, 0, 1, 0, 0, 1}, .2, null, null, 0, .2);
        var solid = strip(0, 0, 1, 0, .2);
        assertEquals(List.of(solid), SurfaceDecalGaps.opted(List.of(faint, wild, solid), List.of()));
    }
}
