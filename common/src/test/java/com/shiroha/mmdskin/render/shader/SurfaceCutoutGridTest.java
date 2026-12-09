package com.shiroha.mmdskin.render.shader;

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
        assertEquals(4f, build.table()[12], 0);
        assertEquals(.5f, build.table()[15], 0);
        assertEquals(1 / .2f, build.table()[16], 1e-5);
        assertEquals(0x332211, build.table()[20], 0);
    }

    @Test
    void overlappingHolesKeepTheFourDeepestAndSkipZeroStrength() {
        var patches = new ArrayList<Patch>();
        for (int i = 0; i < 6; i++) patches.add(patch("p" + i, i * .01f, 0, 0, .5f, .2f + i * .1f));
        patches.add(patch("off", 0, 0, 0, .5f, 0));
        var build = SurfaceCutoutGrid.build(patches);
        assertEquals(6, build.count());
        int x = cell(build, .025f, 0), y = cell(build, 0, 1), z = cell(build, 0, 2);
        for (int slot = 0; slot < SurfaceCutoutGrid.SLOTS; slot++) assertEquals(5 - slot, build.at(x, y, z, slot), "slot " + slot);
        assertNull(SurfaceCutoutGrid.build(List.of(patch("off", 0, 0, 0, .5f, 0))));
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
}
