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
        assertEquals(SurfaceOverlayApi.STYLE_SOFT, patch.style());
        assertEquals(0f, patch.jagged());
    }

    @Test
    void detailedOverlayCanCarryRaisedSolidColorMaterial() {
        var patch = new SurfaceOverlayApi.Patch("model", "bandage", "skin", 80,
                1, 2, 3, .6f, .3f, .15f, 0xf4ead9, .9f, .2f, 12, 50, 0, .8f, true);
        assertEquals(.8f, patch.normalStrength());
        assertEquals(true, patch.solidColor());
        assertEquals(SurfaceOverlayApi.STYLE_SOFT, patch.style());
        assertEquals(0f, patch.jagged());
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

    @Test
    void styledOverlayValidatesStyleAndJaggednessAndPreservesValues() {
        Entity entity = clientEntity();
        assertFalse(styled(entity, -1, .5f));
        assertFalse(styled(entity, 7, .5f));
        assertFalse(styled(entity, SurfaceOverlayApi.STYLE_CUT, -0.01f));
        assertFalse(styled(entity, SurfaceOverlayApi.STYLE_CUT, 1.01f));
        assertFalse(styled(entity, SurfaceOverlayApi.STYLE_CUT, Float.NaN));
        assertFalse(styled(entity, SurfaceOverlayApi.STYLE_CUT, Float.POSITIVE_INFINITY));
        assertTrue(styled(entity, SurfaceOverlayApi.STYLE_BANDAGE, .72f));
        var patch = SurfaceOverlayApi.forDraw(entity).get(0);
        assertEquals(SurfaceOverlayApi.STYLE_BANDAGE, patch.style());
        assertEquals(.72f, patch.jagged());
    }

    @Test
    void legacyPutAndDetailedPutUseSoftStyleAndPriorityEvictionStillWorks() {
        Entity entity = clientEntity();
        for (int i = 0; i < SurfaceOverlayApi.LIMIT; i++) {
            assertTrue(SurfaceOverlayApi.put(entity, "model", "soft/" + i, "skin", 20,
                    i, 0, 0, 1, 1, 1, 0x6c4933, .4f, .2f, i, 0, 0));
        }
        assertFalse(SurfaceOverlayApi.put(entity, "model", "too-low", "skin", 20,
                0, 0, 0, 1, 1, 1, 0x6c4933, .4f, .2f, 100, 0, 0));
        assertTrue(SurfaceOverlayApi.putDetailed(entity, "model", "detailed", "skin", 80,
                0, 1, 0, .6f, .3f, .15f, 0xf4ead9, .9f, .2f, 7, 0, 0, .8f, true));
        var patches = SurfaceOverlayApi.forDraw(entity);
        assertEquals(SurfaceOverlayApi.LIMIT, patches.size());
        assertTrue(patches.stream().filter(p -> p.key().startsWith("soft/")).allMatch(p ->
                p.style() == SurfaceOverlayApi.STYLE_SOFT && p.jagged() == 0f));
        assertTrue(patches.stream().anyMatch(p -> p.key().equals("detailed")
                && p.style() == SurfaceOverlayApi.STYLE_SOFT && p.jagged() == 0f));
        assertFalse(patches.stream().anyMatch(p -> p.key().equals("soft/0")));
    }

    private boolean styled(Entity entity, int style, float jagged) {
        return SurfaceOverlayApi.putStyled(entity, "model", "styled", "skin", 1,
                0, 0, 0, 1, 1, 1, 0x800000, .8f, .1f, 17, 0, 0,
                .2f, false, style, jagged);
    }

    private Entity clientEntity() {
        Entity entity = mock(Entity.class);
        Level level = mock(Level.class);
        when(entity.level()).thenReturn(level);
        when(entity.isRemoved()).thenReturn(false);
        when(level.isClientSide()).thenReturn(true);
        return entity;
    }
}
