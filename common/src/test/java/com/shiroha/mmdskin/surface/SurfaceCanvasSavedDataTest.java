package com.shiroha.mmdskin.surface;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SurfaceCanvasSavedDataTest {
    @Test void canvasDataRoundTripsBandsStrokesAndDecals() {
        SurfaceCanvasGrid grid = new SurfaceCanvasGrid();
        grid.deposit(0, 3, .45, true);
        grid.stamp("coat", 16, 3, 0, 1, 0, .6, 1, 0, .3, .8, 0x34AACC, 99);
        grid.setDecals(java.util.List.of(Decal.mark("coat", 1, 1,2,3,.2,.3,.4,0xAA2211,.9,.2,17)));
        SurfaceCanvasGrid restored = SurfaceCanvasGrid.load(grid.save());
        assertArrayEquals(grid.ambientBands(), restored.ambientBands());
        assertEquals(grid.strokes(), restored.strokes());
        assertEquals(grid.decals(), restored.decals());
        assertFalse(grid.save().toString().contains("heat"));
    }

    @Test void savedDataAppliesLruLimitAcrossEntityModelKeys() {
        SurfaceCanvasSavedData data = new SurfaceCanvasSavedData();
        UUID id = UUID.randomUUID();
        for (int i = 0; i < 513; i++) data.grid(id, "m" + i, true);
        assertEquals(512, data.models(id).size());
        assertNull(data.grid(id, "m0", false));
    }

}

