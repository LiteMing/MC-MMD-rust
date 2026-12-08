package com.shiroha.mmdskin.api;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SurfaceOverlayTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private SurfaceOverlayApi.Patch patch(int fadeTicks) {
        return new SurfaceOverlayApi.Patch("model", "key", "skin", 0,
                1, 2, 3, 1, 1, 1, 0xff8070, .8f, 0, 0, 50, fadeTicks);
    }

    @Test
    void holdsThenFadesAgainstWorldTicks() {
        var patch = patch(20);
        assertEquals(.8f, patch.strength(30));
        assertEquals(.8f, patch.strength(50));
        assertEquals(.4f, patch.strength(60));
        assertEquals(0f, patch.strength(70));
        assertEquals(0f, patch.strength(9000));
    }

    @Test
    void permanentColorSurvivesLongWorldTimes() {
        assertEquals(.8f, patch(0).strength(9_000_000_000L));
    }

    @Test
    void legacyColorPatchDefaultsToNoNormalDetail() {
        var patch = patch(0);
        assertEquals(0f, patch.normalStrength());
        assertEquals(false, patch.solidColor());
    }

    @Test
    void detailedOverlayCanCarryRaisedSolidColorMaterial() {
        var patch = new SurfaceOverlayApi.Patch("model", "bandage", "skin", 80,
                1, 2, 3, .6f, .3f, .15f, 0xf4ead9, .9f, .2f, 12, 50, 0, .8f, true);
        assertEquals(.8f, patch.normalStrength());
        assertEquals(true, patch.solidColor());
        assertEquals(.9f, patch.strength(100));
    }

    @Test
    void detailedBandageReplacesLowPrioritySurfacePatchesAtCapacity() {
        Entity entity = mock(Entity.class);
        Level level = mock(Level.class);
        when(entity.level()).thenReturn(level);
        when(entity.isRemoved()).thenReturn(false);
        when(level.isClientSide()).thenReturn(true);

        for (int i = 0; i < SurfaceOverlayApi.LIMIT; i++) {
            assertTrue(SurfaceOverlayApi.put(entity, "model", "dirt/" + i, "skin", 20,
                    i, 0, 0, 1, 1, 1, 0x6c4933, .4f, .2f, i, 0, 0));
        }
        assertFalse(SurfaceOverlayApi.put(entity, "model", "extra-dirt", "skin", 20,
                0, 0, 0, 1, 1, 1, 0x6c4933, .4f, .2f, 100, 0, 0));
        assertTrue(SurfaceOverlayApi.putDetailed(entity, "model", "bandage/1", "skin", 80,
                0, 1, 0, .6f, .3f, .15f, 0xf4ead9, .9f, .2f, 7, 0, 0, .8f, true));
        assertEquals(SurfaceOverlayApi.LIMIT, SurfaceOverlayApi.forDraw(entity).size());
        assertTrue(SurfaceOverlayApi.forDraw(entity).stream().anyMatch(patch ->
                patch.key().equals("bandage/1") && patch.solidColor() && patch.normalStrength() == .8f));
        assertFalse(SurfaceOverlayApi.forDraw(entity).stream().anyMatch(patch -> patch.key().equals("dirt/0")));
    }
}
