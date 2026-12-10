package com.shiroha.mmdskin.surface;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SurfaceCanvasGridTest {
    @Test void stampsThinShellCellsAndSurfaceEraseReachesEveryCell() {
        SurfaceCanvasGrid grid = new SurfaceCanvasGrid();
        grid.stamp("skin", 1, 0, 0, 1, 0, 2, 1, 0, .4, 1, 0, 7);
        assertTrue(grid.coverage(1) > 0);
        var result = grid.erase("skin", 1, 0, 0, 1, 0, 2, 1, 0, 0, 1, 8);
        assertTrue(result.hitAny());
        assertEquals(0, grid.coverage(1), .0001);
        assertEquals(1, grid.strokes().size(), "coarse cell depletion must not delete a drawable stroke");
    }

    @Test void ambientBandsCanBeWipedAndSnapBelowThreePercent() {
        SurfaceCanvasGrid grid = new SurfaceCanvasGrid();
        grid.deposit(0, 19, 1, true);
        assertEquals(6, grid.ambientBands().length);
        assertTrue(grid.coverage(1) > 0);
        assertTrue(grid.erase("body", 1, 4, 0, 9.0, 0, 0, 9.0, 0, .42, .55, 100).hitAny());
        for (int i = 0; i < 55; i++) grid.erase("*", 1, 4, 0, 0, 0, 0, 19, 0, 0, .55, i);
        for (float band : grid.ambientBands()) assertEquals(0, band, .0001);
    }

    @Test void mergesCollinearSegmentsAndEnforcesIndependentCaps() {
        SurfaceCanvasGrid grid = new SurfaceCanvasGrid();
        grid.stamp("skin", 1, 3, 0, 1, 0, .5, 1, 0, .2, 1, 0, 1);
        grid.stamp("skin", 1, 3, .5, 1, 0, 1, 1, 0, .2, 1, 0, 2);
        assertEquals(1, grid.strokes().size());
        for (int i = 0; i < 140; i++) grid.stamp("skin", 2, 3, i * 3, 1, 0, i * 3 + .1, 1, 0, .1, 1, 0, i);
        assertEquals(1, grid.strokes().stream().filter(s -> s.channel() == 1).count());
        assertEquals(SurfaceCanvasGrid.BLOOD_CAP, grid.strokes().stream().filter(s -> s.channel() == 2).count());
        for (int i = 0; i < 520; i++) grid.stamp("skin", 16, 3, i * 3, 2, 0, i * 3 + .1, 2, 0, .1, 1, i, i);
        assertEquals(SurfaceCanvasGrid.PAINT_CAP, grid.strokes().stream().filter(s -> s.channel() == 16).count());
    }

    @Test void eraseReportsHitOnlyWhenAChannelHadContent() {
        SurfaceCanvasGrid grid = new SurfaceCanvasGrid();
        assertFalse(grid.erase("skin", 7, 0, 0, 0, 0, 0, 0, 0, .2, 1, 1).hitAny());
        grid.stamp("skin", 2, 0, 0, 0, 0, 0, 0, 0, .4, 1, 0, 1);
        assertTrue(grid.erase("skin", 2, 0, 0, 0, 0, 0, 0, 0, .2, 1, 2).hitAny());
    }

    @Test void anOldSaveWithVisiblePaintAndNoCellsCanStillBeCleaned() {
        SurfaceCanvasGrid grid = new SurfaceCanvasGrid();
        grid.stamp("hair", 16, 3, 0, 17, 0, .3, 17, 0, .14, .92, 0xff0000, 1);
        var snapshot = grid.save();
        snapshot.remove("cells");
        grid = SurfaceCanvasGrid.load(snapshot);

        assertFalse(grid.erase("skin", 19, 4, 0, 17, 0, .3, 17, 0, .42, .55, 2).hitAny());
        assertFalse(grid.erase("hair", 19, 4, 2, 17, 0, 2, 17, 0, .42, .55, 2).hitAny());
        var eraser = new SurfaceCanvasGrid.Stroke("hair", 16, 4, 0, 17, 0, .3, 17, 0, .42, .55, 0, 2, 3);
        var result = grid.erase("hair", 19, 4, 0, 17, 0, .3, 17, 0, .42, .55, 2);
        assertEquals(16, result.affectedChannels());
        assertTrue(result.removedPaint() > 0);
        assertEquals(0xff0000, result.removedPaintRgb());
        for (int i = 0; i < 20; i++) grid.recordOperation(eraser);
        assertFalse(grid.erase("hair", 19, 4, 0, 17, 0, .3, 17, 0, .42, .55, 2).hitAny());
    }

    @Test void bloodDripsAndDirtBandsRemainErasableOutsideTheirCoarseCells() {
        SurfaceCanvasGrid grid = new SurfaceCanvasGrid();
        grid.recordOperation(new SurfaceCanvasGrid.Stroke("*", 1, 0, 0, 0, 0, 0, 1, 0, 1, .7, 0, 1, 1));
        grid.stamp("skin", 2, 2, 0, 10, 0, 0, 10, 0, .4, .9, 0, 1);
        assertEquals(1, grid.erase("clothes", 19, 4, 0, .5, 0, 0, .5, 0, .42, .55, 2).affectedChannels());
        assertEquals(2, grid.erase("skin", 19, 4, 0, 9.2, 0, 0, 9.2, 0, .42, .55, 2).affectedChannels());
    }

    @Test void serializesGridContentButNeverHeat() {
        SurfaceCanvasGrid grid = new SurfaceCanvasGrid();
        grid.deposit(0, 3, .5, true);
        grid.stamp("skin", 16, 3, 0, 1, 0, .5, 1, 0, .2, .7, 0xFF0000, 42);
        grid.setDecals(java.util.List.of(Decal.mark("skin", 1, 0, 1, 0, .1, .1, .1, 0x990000, .8, .2, 4)));
        var restored = SurfaceCanvasGrid.load(grid.save());
        assertArrayEquals(grid.ambientBands(), restored.ambientBands());
        assertEquals(grid.strokes(), restored.strokes());
        assertEquals(grid.decals(), restored.decals());
    }
}

