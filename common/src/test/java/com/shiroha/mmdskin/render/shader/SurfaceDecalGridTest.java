package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.surface.Decal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SurfaceDecalGridTest {
    private static Decal mark(double x, double y, double r) {
        return Decal.mark("skin", 4, x, y, 0, r, r, r, 0x8a1020, 1, 0, 7);
    }

    private static Decal strip(float... points) {
        float[] normals = new float[points.length];
        for (int i = 2; i < normals.length; i += 3) normals[i] = 1;
        return new Decal("skin", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0xffffff, 1, 0, 3, null, points, normals, .3,
                "rest:textures/surface/bandage.png", new float[]{0, .7f, 1, .9f}, 1);
    }

    private static int cell(SurfaceDecalGrid.Build b, double x, double y, double z) {
        int cx = (int) Math.floor((x - b.ox()) / b.cell()), cy = (int) Math.floor((y - b.oy()) / b.cell()), cz = (int) Math.floor((z - b.oz()) / b.cell());
        return (cz * b.ny() + cy) * b.nx() + cx;
    }

    private static List<Integer> slots(SurfaceDecalGrid.Build b, int index) {
        var out = new ArrayList<Integer>();
        for (int k = 0; k < 8; k++) {
            int v = (int) b.texels()[index * 8 + k];
            if (v == 0) break;
            out.add(v - 1);
        }
        return out;
    }

    @Test
    void hundredsOfDecalsAreEachNamedWhereTheyAre() {
        var decals = new ArrayList<Decal>();
        for (int i = 0; i < 400; i++) decals.add(mark((i % 20) * .5, (i / 20) * .5, .12));
        var b = SurfaceDecalGrid.build(decals, null, null);
        var rows = SurfaceDecalGrid.rows(b);
        assertEquals(400, rows.size());
        for (int i = 0; i < 400; i++) {
            var d = decals.get(i);
            assertTrue(slots(b, cell(b, d.x(), d.y(), 0)).contains(rows.get(i)), "decal " + i + " is in its own cell");
            // The row holds its centre.
            assertEquals(d.x(), b.texels()[rows.get(i) * 4], 1e-6);
        }
        assertTrue(b.nx() * b.ny() * b.nz() <= SurfaceDecalGrid.MAX_CELLS);
    }

    @Test
    void aCrowdedCellKeepsTheNewestEightInOrder() {
        var decals = new ArrayList<Decal>();
        for (int i = 0; i < 12; i++) decals.add(mark(1 + i * 1e-3, 1, .4));
        var b = SurfaceDecalGrid.build(decals, null, null);
        var rows = SurfaceDecalGrid.rows(b);
        assertEquals(rows.subList(4, 12), slots(b, cell(b, 1, 1, 0)));
    }

    private static Decal layer(float y, double fillGaps) {
        return new Decal("skin", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0xffffff, 1, 0, 3, null, new float[]{0, y, 0, 2, y, 0},
                new float[]{0, 0, 1, 0, 0, 1}, .3, null, null, 0, fillGaps);
    }

    @Test
    void aCrowdOfCoveringLayersDropsTheOneReachingTheCellLeast() {
        // The oldest band runs through the cell; the second only grazes it; eight more run close by.
        var decals = new ArrayList<Decal>(List.of(layer(0, .1), layer(.3f, .1)));
        for (int i = 0; i < 8; i++) decals.add(layer(.01f * (i + 1), i % 2 == 0 ? .1 : Decal.GAP_FILL));
        var b = SurfaceDecalGrid.build(decals, null, null);
        var rows = SurfaceDecalGrid.rows(b);
        var kept = slots(b, cell(b, 1, 0, 0));
        assertEquals(8, kept.size());
        assertTrue(kept.contains(rows.get(0)), "the band through the cell stays");
        assertFalse(kept.contains(rows.get(1)), "the one grazing it gives way");
        assertEquals(kept.stream().sorted().toList(), kept, "still in compositing order");
        // Plain strips keep the old rule: the oldest gives way.
        var plain = new ArrayList<Decal>();
        for (Decal d : decals) plain.add(layer(d.points()[1], 0));
        var p = SurfaceDecalGrid.build(plain, null, null);
        assertEquals(SurfaceDecalGrid.rows(p).subList(2, 10), slots(p, cell(p, 1, 0, 0)));
    }

    @Test
    void stripsAreNamedAlongTheirWholeLineAndCarryPointsAndTile() {
        var line = strip(0, 0, 0, 2, 0, 0, 2, 2, 0);
        var b = SurfaceDecalGrid.build(List.of(line), "rest:textures/surface/bandage.png", new SurfaceDecalGrid.StripTexture(9, 1024, 1024));
        int row = SurfaceDecalGrid.rows(b).get(0);
        for (double t = 0; t <= 2; t += .1) {
            assertEquals(List.of(row), slots(b, cell(b, t, 0, 0)), "along x at " + t);
            assertEquals(List.of(row), slots(b, cell(b, 2, t, 0)), "along y at " + t);
        }
        assertTrue(slots(b, cell(b, .5, 1.5, 0)).isEmpty(), "inside the corner is not on the band");
        float[] tx = b.texels();
        assertEquals(.3, tx[(row + 1) * 4], 1e-6);
        assertEquals(3, tx[(row + 1) * 4 + 1], 1e-6);
        assertEquals(1, tx[(row + 1) * 4 + 3], 1e-6, "textured");
        // Width 0.6 across 0.2 of the texture height, the full width along: one repeat is 0.6 * 1 / 0.2 = 3 long.
        assertEquals(3, tx[(row + 4) * 4], 1e-4);
        assertEquals(4, tx[(row + 4) * 4 + 1], 1e-5, "length");
        assertEquals(2, tx[(row + 7) * 4 + 3], 1e-6, "arc length at the second point");
        assertTrue(b.textured());
        // Another texture than the bound one: untextured.
        var other = SurfaceDecalGrid.build(List.of(line), "rest:other.png", new SurfaceDecalGrid.StripTexture(9, 64, 64));
        assertEquals(0, other.texels()[(SurfaceDecalGrid.rows(other).get(0) + 1) * 4 + 3], 1e-6);
        assertFalse(other.textured());
    }

    @Test
    void theNewestStripTextureIsTheOneBound() {
        var a = strip(0, 0, 0, 1, 0, 0);
        var plain = new Decal("skin", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0xffffff, 1, 0, 3, null,
                new float[]{0, 1, 0, 1, 1, 0}, new float[]{0, 0, 1, 0, 0, 1}, .3, null, null, 0);
        assertEquals("rest:textures/surface/bandage.png", SurfaceDecalGrid.stripTexture(List.of(a, plain)));
        assertNull(SurfaceDecalGrid.stripTexture(List.of(plain)));
    }

    @Test
    void decalsRoundTripThroughTheirTagAndRejectBadInput() {
        var s = strip(0, 0, 0, 1, 0, 0);
        assertEquals(s, Decal.fromTag(s.toTag()));
        var withNormal = new Decal("skin", 2, 1, 2, 3, .2, .3, .4, 0x123456, .5, .1, 9, new float[]{0, 2, 0}, null, null, 0, null, null, .5);
        var back = Decal.fromTag(withNormal.toTag());
        assertEquals(withNormal, back);
        assertArrayEquals(new float[]{0, 1, 0}, back.normal(), 1e-6f);
        assertThrows(IllegalArgumentException.class, () -> new Decal("skin", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0, 1, 0, 0, null,
                new float[]{0, 0, 0}, new float[]{0, 0, 1}, .3, null, null, 0), "one point");
        assertThrows(IllegalArgumentException.class, () -> new Decal("skin", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0, 1, 0, 0, null,
                new float[]{0, 0, 0, 1, 0, 0}, new float[]{0, 0, 1}, .3, null, null, 0), "normals per point");
        assertThrows(IllegalArgumentException.class, () -> new Decal("skin", 4, 0, 0, 0, 1, 1, 1, 0, 1, 0, 0, null,
                new float[]{0, 0, 0, 1, 0, 0}, null, 0, null, null, 0), "only strips have points");
        assertNull(Decal.fromTag(new net.minecraft.nbt.CompoundTag()));
        var seen = new HashSet<Decal>();
        seen.add(s);
        assertTrue(seen.contains(Decal.fromTag(s.toTag())));
    }
}
