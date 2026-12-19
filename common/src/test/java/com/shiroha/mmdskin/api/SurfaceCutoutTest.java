package com.shiroha.mmdskin.api;

import java.util.List;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SurfaceCutoutTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static Entity entity(boolean client) {
        var entity = mock(Entity.class);
        var level = mock(Level.class);
        when(entity.level()).thenReturn(level);
        when(level.isClientSide()).thenReturn(client);
        return entity;
    }

    private static boolean put(Entity entity, String model, String key, float strength) {
        return SurfaceCutoutApi.put(entity, model, key, "右袖", 1, 2, -3,
                1, 2, 3, strength, 0.6f, 0.1f, 0x332211, -9);
    }

    @Test
    void livePathIsOwnerScopedReversibleAndExpiresWithoutChangingPersistentPaths() {
        var owner = entity(true);
        var other = entity(true);
        String[] materials = {"cloth"};
        float[] points = {0, 0, 0, 1, 0, 0};
        float[] normals = {0, 0, 1, 0, 0, 1};
        assertTrue(SurfaceCutoutApi.previewPath(owner, "m", materials, points, normals, .01f, .1f, 0, 0));
        assertTrue(SurfaceCutoutApi.paths(owner).isEmpty());
        SurfaceCutoutApi.clearPreviewPath(other);
        assertTrue(SurfaceCutoutApi.hasCutouts(owner, "m"));
        assertTrue(SurfaceCutoutApi.pathsForDraw(other).isEmpty());
        when(owner.level().getGameTime()).thenReturn(100L);
        assertTrue(SurfaceCutoutApi.pathsForDraw(owner).isEmpty());
        assertTrue(SurfaceCutoutApi.previewPath(owner, "m", materials, points, normals, .01f, .1f, 0, 0));
        SurfaceCutoutApi.clearPreviewPath(owner);
        assertFalse(SurfaceCutoutApi.hasCutouts(owner, "m"));
    }

    @Test
    void matchesExactMaterialsAndReplacesTheSameModelAndKey() {
        var entity = entity(true);
        assertTrue(put(entity, "a", "tear", 0.5f));
        var original = SurfaceCutoutApi.forDraw(entity);
        assertTrue(original.get(0).matches("a", "右袖"));
        assertTrue(put(entity, "b", "tear", 0.6f));
        String[] materials = {"右袖", "右袖·内侧", "右袖"};
        assertTrue(SurfaceCutoutApi.putMaterials(entity, "a", "tear", materials, 1, 2, -3,
                1, 2, 3, 0.8f, 0.6f, 0.1f, 0x332211, -9));
        materials[0] = "changed";
        var patches = SurfaceCutoutApi.forDraw(entity);
        assertEquals(2, patches.size());
        var patch = patches.stream().filter(p -> p.model().equals("a")).findFirst().orElseThrow();
        assertEquals(Set.of("右袖", "右袖·内侧"), patch.materials());
        assertTrue(patch.matches("a", "右袖·内侧"));
        assertFalse(patch.matches("b", "右袖·内侧"));
        assertFalse(patch.matches("a", "右袖·内"));
        assertEquals(0.8f, patch.strength());
        assertEquals(-3f, patch.z());
        assertEquals(-9, patch.seed());
        assertThrows(UnsupportedOperationException.class, () -> patches.remove(0));
        assertThrows(UnsupportedOperationException.class, () -> patch.materials().clear());
        assertEquals(0.5f, original.get(0).strength());

        SurfaceCutoutApi.clear(entity, "a", "tear");
        assertEquals(List.of("b"), SurfaceCutoutApi.forDraw(entity).stream().map(SurfaceCutoutApi.Patch::model).toList());
        assertTrue(put(entity, "b", "another", 1));
        assertTrue(put(entity, "a", "another", 1));
        SurfaceCutoutApi.clearModel(entity, "b");
        assertEquals(List.of("a"), SurfaceCutoutApi.forDraw(entity).stream().map(SurfaceCutoutApi.Patch::model).toList());
        assertTrue(put(entity, "a", "another", 0));
        assertTrue(SurfaceCutoutApi.forDraw(entity).isEmpty());
    }

    @Test
    void enforcesCapacityPerEntityAcrossModelsButAllowsReplacementAndClear() {
        var entity = entity(true);
        for (int i = 0; i < SurfaceCutoutApi.LIMIT; i++) {
            assertTrue(put(entity, "a", "p" + i, 1));
        }
        assertFalse(put(entity, "b", "more", 1));
        assertTrue(put(entity, "a", "p0", 0.3f));
        assertTrue(put(entity, "b", "off", 0));
        assertEquals(SurfaceCutoutApi.LIMIT, SurfaceCutoutApi.forDraw(entity).size());
        assertTrue(put(entity(true), "b", "more", 1));
        SurfaceCutoutApi.clear(entity, "a", "p0");
        assertTrue(put(entity, "b", "more", 1));
    }

    @Test
    void rejectsInvalidInputsWithoutChangingExistingPatches() {
        var entity = entity(true);
        assertTrue(put(entity, "a", "tear", 1));
        var before = SurfaceCutoutApi.forDraw(entity);
        assertFalse(put(null, "a", "tear", 1));
        assertFalse(put(entity(false), "a", "tear", 1));
        assertFalse(put(entity, "", "tear", 1));
        assertFalse(put(entity, "a", " ", 1));
        assertFalse(put(entity, "a", "tear", Float.NaN));
        assertFalse(put(entity, "a", "tear", -1));
        assertFalse(put(entity, "a", "tear", 1.1f));
        for (String[] names : new String[][]{null, {}, {"outer", null}, {" "}}) {
            assertFalse(SurfaceCutoutApi.putMaterials(entity, "a", "tear", names,
                    0, 0, 0, 1, 1, 1, 1, 0, 0, 0, 0));
        }
        assertFalse(SurfaceCutoutApi.put(entity, "a", "tear", "sleeve", Float.POSITIVE_INFINITY, 0, 0,
                1, 1, 1, 1, 0, 0, 0, 0));
        for (float radius : new float[]{0, -1, Float.MIN_VALUE, Float.POSITIVE_INFINITY, Float.NaN}) {
            assertFalse(SurfaceCutoutApi.put(entity, "a", "tear", "sleeve", 0, 0, 0,
                    radius, 1, 1, 1, 0, 0, 0, 0));
        }
        assertFalse(SurfaceCutoutApi.put(entity, "a", "tear", "sleeve", 0, 0, 0,
                1, 1, 1, 1, 1.1f, 0, 0, 0));
        assertFalse(SurfaceCutoutApi.put(entity, "a", "tear", "sleeve", 0, 0, 0,
                1, 1, 1, 1, 0, 0.51f, 0, 0));
        assertFalse(SurfaceCutoutApi.put(entity, "a", "tear", "sleeve", 0, 0, 0,
                1, 1, 1, 1, 0, 0, 0xff000000, 0));
        when(entity.isRemoved()).thenReturn(true);
        assertFalse(put(entity, "a", "tear", 1));
        assertEquals(before, SurfaceCutoutApi.forDraw(entity));
    }

    @Test
    void pathCutoutsAreBoundedImmutableAndShareThePatchClearLifecycle() {
        var entity = entity(true);
        float[] points = {0, 0, 0, 1, 0, 0};
        float[] normals = {0, 0, 1, 0, 0, 1};
        assertTrue(SurfaceCutoutApi.putPathMaterials(entity, "a", "cut", new String[]{"cloth"}, points, normals,
                .08f, .2f, .03f, 0x332211));
        points[3] = 10;
        normals[5] = 0;
        var path = SurfaceCutoutApi.paths(entity).get(0);
        assertEquals(1, path.segmentCount());
        assertEquals(1, path.points()[3]);
        assertEquals(1, path.normals()[5]);
        assertEquals(.05f, path.segment(0).distance(.5f, .05f, .1f), 1e-5f);
        assertEquals(Float.POSITIVE_INFINITY, path.segment(0).distance(.5f, .05f, .21f));
        assertEquals(.05f, path.segment(0).distanceToCenterline(.5f, .05f, .21f), 1e-5f);
        assertThrows(UnsupportedOperationException.class, () -> SurfaceCutoutApi.paths(entity).clear());
        assertFalse(SurfaceCutoutApi.putPathMaterials(entity, "a", "bad", new String[]{"cloth"},
                new float[]{0, 0, 0, Float.NaN, 0, 0}, normals, .08f, .2f, .03f, 0));

        SurfaceCutoutApi.clear(entity, "a", "cut");
        assertTrue(SurfaceCutoutApi.paths(entity).isEmpty());
        assertTrue(SurfaceCutoutApi.putPathMaterials(entity, "a", "cut", new String[]{"cloth"},
                new float[]{0, 0, 0, 1, 0, 0}, new float[]{0, 0, 1, 0, 0, 1}, .08f, .2f, .03f, 0));
        SurfaceCutoutApi.clearModel(entity, "a");
        assertTrue(SurfaceCutoutApi.paths(entity).isEmpty());
    }
}
