package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import com.shiroha.mmdskin.api.SurfaceCutoutApi.Patch;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SurfaceCutoutGridTest {
    static Patch patch(String key, float x, float y, float z, float r, float strength) {
        return new Patch("m", key, Set.of("cloth"), x, y, z, r, r, r, strength, 0, .1f, 0x332211, key.hashCode());
    }

    private static int cell(SurfaceCutoutGrid.Build b, float v, int axis) {
        return (int) Math.floor((v - b.origin()[axis]) / b.cell());
    }

    @Test
    void indexesEveryPatchAtItsCenterAndLeavesFarCellsEmpty() {
        var build = SurfaceCutoutGrid.build(List.of(patch("a", 0, 0, 0, .3f, .5f), patch("b", 4, 1, 0, .2f, .5f)));
        assertNotNull(build);
        assertEquals(2, build.count());
        assertEquals(0, build.at(cell(build, 0, 0), cell(build, 0, 1), cell(build, 0, 2), 0));
        assertEquals(1, build.at(cell(build, 4, 0), cell(build, 1, 1), cell(build, 0, 2), 0));
        assertEquals(SurfaceCutoutGrid.NONE, build.at(cell(build, 2, 0), cell(build, .5f, 1), cell(build, 0, 2), 0));
        assertEquals(4f, build.table()[24], 0);
        assertEquals(.5f, build.table()[27], 0);
        assertEquals(1 / .2f, build.table()[28], 1e-5);
        assertEquals(0x332211, build.table()[32], 0);
    }

    @Test
    void overlappingHolesKeepTheEightDeepestAndSkipZeroStrength() {
        var patches = new ArrayList<Patch>();
        for (int i = 0; i < 10; i++) patches.add(patch("p" + i, i * .005f, 0, 0, .5f, .1f + i * .05f));
        patches.add(patch("off", 0, 0, 0, .5f, 0));
        var build = SurfaceCutoutGrid.build(patches);
        assertEquals(10, build.count());
        int x = cell(build, .025f, 0), y = cell(build, 0, 1), z = cell(build, 0, 2);
        assertEquals(8, SurfaceCutoutGrid.SLOTS);
        for (int slot = 0; slot < SurfaceCutoutGrid.SLOTS; slot++) assertEquals(9 - slot, build.at(x, y, z, slot), "slot " + slot);
        assertNull(SurfaceCutoutGrid.build(List.of(patch("off", 0, 0, 0, .5f, 0))));
    }

    /** Six tiny holes beside a seventh: it lands in slot 6, which a four-slot cell dropped (0.9.57). */
    static List<Patch> crowdedCell(float x, float y) {
        var patches = new ArrayList<Patch>();
        for (int i = 0; i < 6; i++) {
            double a = i * Math.PI / 3;
            patches.add(new Patch("m", "decoy" + i, Set.of("cloth"), x + .02f * (float) Math.cos(a), y + .02f * (float) Math.sin(a), 0,
                    .004f, .004f, .004f, 1f, 0, 0, 0, i));
        }
        patches.add(new Patch("m", "real", Set.of("cloth"), x, y, 0, .3f, .3f, .3f, .5f, 0, 0, 0, 7));
        // A far hole widens the grid so its cells are about one test pixel.
        patches.add(new Patch("m", "far", Set.of("cloth"), -6, -6, 0, .3f, .3f, .3f, .5f, 0, 0, 0, 8));
        return patches;
    }

    static int slotOf(SurfaceCutoutGrid.Build build, float x, float y, int row) {
        for (int s = 0; s < SurfaceCutoutGrid.SLOTS; s++) if (build.at(cell(build, x, 0), cell(build, y, 1), cell(build, 0, 2), s) == row) return s;
        return -1;
    }

    @Test
    void aCrowdedCellKeepsItsSeventhPatch() {
        var build = SurfaceCutoutGrid.build(crowdedCell(2.0625f, 2.0625f));
        assertEquals(6, slotOf(build, 2.0625f, 2.0625f, 6), "the real hole sits behind six deeper decoys");
    }

    @Test
    void texelsPutSlotsFourToSevenOnTheRowAboveEachSlice() {
        var patches = new ArrayList<Patch>();
        for (int i = 0; i < 10; i++) patches.add(patch("p" + i, i * .005f, 0, 0, .5f, .1f + i * .05f));
        patches.add(patch("far", 3, 2, 1, .2f, .5f));
        var build = SurfaceCutoutGrid.build(patches);
        short[] texels = SurfaceCutoutGrid.texels(build);
        assertEquals(build.ids().length, texels.length);
        int width = build.nx() * build.ny();
        for (int z = 0; z < build.nz(); z++) for (int y = 0; y < build.ny(); y++) for (int x = 0; x < build.nx(); x++)
            for (int s = 0; s < SurfaceCutoutGrid.SLOTS; s++) {
                int row = z * SurfaceCutoutGrid.ROWS_PER_CELL + s / 4, column = x + y * build.nx();
                assertEquals(build.at(x, y, z, s), Short.toUnsignedInt(texels[(row * width + column) * 4 + s % 4]));
            }
    }

    @Test
    void hundredsOfHolesUseSixteenBitRowsWithinTheCellBudget() {
        var patches = new ArrayList<Patch>();
        for (int i = 0; i < 600; i++) patches.add(patch("p" + i, (i % 30) * .4f - 6, (i / 30) * .5f, (i % 7) * .3f, .2f, .5f));
        var build = SurfaceCutoutGrid.build(patches);
        assertEquals(600, build.count());
        assertEquals(600, build.rows().size());
        assertTrue((long) build.nx() * build.ny() * build.nz() <= SurfaceCutoutGrid.MAX_CELLS);
        var last = patches.get(599);
        int row = -1;
        for (int s = 0; s < SurfaceCutoutGrid.SLOTS; s++) {
            int id = build.at(cell(build, last.x(), 0), cell(build, last.y(), 1), cell(build, last.z(), 2), s);
            if (id == 599) row = id;
        }
        assertEquals(599, row, "row indices above 255 survive");
    }

    @Test
    void largeSpreadsStayWithinTheDimensionCap() {
        var build = SurfaceCutoutGrid.build(List.of(patch("a", -20, 0, 0, .2f, .5f), patch("b", 20, 30, 10, .2f, .5f)));
        assertTrue(build.nx() <= SurfaceCutoutGrid.MAX_DIM && build.ny() <= SurfaceCutoutGrid.MAX_DIM && build.nz() <= SurfaceCutoutGrid.MAX_DIM);
        assertEquals(1, build.at(cell(build, 20, 0), cell(build, 30, 1), Math.min(build.nz() - 1, cell(build, 10, 2)), 0));
    }

    @Test
    void aPathIsOneBoundedStrokeWhoseNearbySegmentsAreIndexedAsCutouts() {
        var path = new SurfaceCutoutApi.PathCutout("m", "scissor", Set.of("cloth"),
                new float[]{0, 0, 0, 1, 0, 0, 2, 0, 0}, new float[]{0, 0, 1, 0, 0, 1, 0, 0, 1},
                .08f, .2f, .03f, 0x332211);
        var build = SurfaceCutoutGrid.build(List.of(), List.of(path));
        assertNotNull(build);
        assertEquals(2, build.count());
        assertNull(build.rows().get(0).patch());
        assertEquals(0, build.rows().get(0).segment().ax());
        assertEquals(1, build.rows().get(1).segment().ax());
        var fallback = path.segments(1);
        assertEquals(1, fallback.size());
        assertEquals(0, fallback.get(0).ax());
        assertEquals(2, fallback.get(0).bx());
        assertEquals(-1f, build.table()[3]);
        assertEquals(.08f, build.table()[7]);
        assertNotEquals(SurfaceCutoutGrid.NONE, build.at(cell(build, .5f, 0), cell(build, 0, 1),
                cell(build, 0, 2), 0));
    }

    @Test
    void slopedStrokesKeepBothEndsAndTheirFullDepthInsideTheGrid() {
        for (float direction : new float[]{-1, 1}) {
            var path = new SurfaceCutoutApi.PathCutout("m", "s", Set.of("cloth"),
                    new float[]{0, 0, 0, 1, .3f * direction, .4f * direction},
                    new float[]{0, .6f, .8f, 0, .6f, .8f}, .005f, .18f, .003f, 0);
            var grid = SurfaceCutoutGrid.build(List.of(), List.of(path));
            var segment = path.segment(0);
            for (int i = 0; i <= 100; i++) {
                float t = i / 100f;
                for (float offset : new float[]{-.179f, 0, .179f}) {
                    float depth = t * .5f * direction + offset;
                    float y = .6f * depth + .8f * .007f;
                    float z = .8f * depth - .6f * .007f;
                    assertTrue(segment.distance(t, y, z) < segment.halfWidth() + segment.edgeWidth());
                    assertEquals(0, grid.at(cell(grid, t, 0), cell(grid, y, 1), cell(grid, z, 2), 0));
                }
            }
        }
    }

    @Test
    void thinStrokesExpandOnlyAlongTheirNormal() {
        var path = new SurfaceCutoutApi.PathCutout("m", "s", Set.of("cloth"),
                new float[]{0, 0, 0, 1, 0, 0}, new float[]{0, 0, 1, 0, 0, 1}, .005f, .18f, .003f, 0);
        var grid = SurfaceCutoutGrid.build(List.of(), List.of(path));
        assertEquals(1, grid.ny());
        assertTrue(grid.nz() >= 7);
        assertEquals(0, grid.at(cell(grid, .5f, 0), 0, cell(grid, .179f, 2), 0));
    }

    @Test
    void pathSegmentsWinCrowdedCellsOverOlderRoundPatches() {
        var paths = new ArrayList<SurfaceCutoutApi.PathCutout>();
        for (int i = 0; i < 12; i++) {
            float x = (i - 6) * .004f;
            paths.add(new SurfaceCutoutApi.PathCutout("m", "c" + i, Set.of("cloth"),
                    new float[]{x, 0, 0, x, 1, 0}, new float[]{0, 0, 1, 0, 0, 1}, .08f, .2f, .02f, 0x332211));
        }
        var patches = List.of(patch("old", 0, .5f, 0, .2f, 1));
        var build = SurfaceCutoutGrid.build(patches, paths);
        int x = cell(build, 0, 0), y = cell(build, .5f, 1), z = cell(build, 0, 2), pathRows = 0;
        for (int slot = 0; slot < SurfaceCutoutGrid.SLOTS; slot++) {
            int row = build.at(x, y, z, slot);
            if (row != SurfaceCutoutGrid.NONE && build.rows().get(row).segment() != null) pathRows++;
        }
        assertEquals(SurfaceCutoutGrid.SLOTS, pathRows);
    }

    @Test
    void pathRowsAreKeptWhenPatchesFillTheAvailableTable() {
        var paths = List.of(new SurfaceCutoutApi.PathCutout("m", "scissor", Set.of("cloth"),
                new float[]{0, 0, 0, 0, 1, 0, 0, 2, 0},
                new float[]{0, 0, 1, 0, 0, 1, 0, 0, 1}, .02f, .2f, .01f, 0x443322));

        var build = SurfaceCutoutGrid.build(List.of(patch("old-a", 0, 0, 0, .2f, 1),
                patch("old-b", 0, 0, 0, .2f, 1), patch("old-c", 0, 0, 0, .2f, 1)), paths, 2);

        assertEquals(2, build.count());
        assertTrue(build.rows().stream().allMatch(row -> row.segment() != null));
        assertTrue(SurfaceCutoutGrid.MAX_ROWS >= SurfaceCutoutApi.LIMIT
                + SurfaceCutoutApi.PATH_LIMIT * (SurfaceCutoutApi.PATH_POINT_LIMIT - 1));
    }
}
