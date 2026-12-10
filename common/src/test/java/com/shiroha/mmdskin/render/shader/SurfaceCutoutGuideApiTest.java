package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import com.shiroha.mmdskin.api.SurfaceCutoutGuideApi;
import com.shiroha.mmdskin.render.scene.RenderScene;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SurfaceCutoutGuideApiTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @AfterEach
    void clear() {
        SurfaceCutoutGuideApi.clear();
    }

    @Test
    void validatesTheClientEntityAndExactModelWithoutReplacingTheGuideOnFailure() {
        Entity target = entity(true), removed = entity(true);
        when(removed.isRemoved()).thenReturn(true);
        String[] materials = {"左袖"};
        assertTrue(SurfaceCutoutGuideApi.setGuide(target, "model", null, materials, null, null));
        var selection = SurfaceCutoutGuideOverlay.selectionFor(target, "model");
        assertNotNull(selection);
        assertFalse(SurfaceCutoutGuideApi.setGuide(null, "model", null, materials, null, null));
        assertFalse(SurfaceCutoutGuideApi.setGuide(entity(false), "model", null, materials, null, null));
        assertFalse(SurfaceCutoutGuideApi.setGuide(removed, "model", null, materials, null, null));
        assertFalse(SurfaceCutoutGuideApi.setGuide(target, null, null, materials, null, null));
        assertFalse(SurfaceCutoutGuideApi.setGuide(target, "\t ", null, materials, null, null));
        assertSame(selection, SurfaceCutoutGuideOverlay.selectionFor(target, "model"));
        assertFalse(SurfaceCutoutGuideOverlay.requested(target, "model", null));
        assertFalse(SurfaceCutoutGuideOverlay.requested(target, "model", RenderScene.INVENTORY));
        assertFalse(SurfaceCutoutGuideOverlay.requested(entity(true), "model", RenderScene.WORLD));
        assertFalse(SurfaceCutoutGuideOverlay.requested(target, "Model", RenderScene.WORLD));
        assertTrue(SurfaceCutoutGuideOverlay.requested(target, "model", RenderScene.WORLD));
        when(target.isRemoved()).thenReturn(true);
        assertFalse(SurfaceCutoutGuideOverlay.requested(target, "model", RenderScene.WORLD));
    }

    @Test
    void filtersExactNamesAndUsesImmutableSelections() {
        Entity target = entity(true);
        String[] keys = {"tear", "snag", "tear", null, " "};
        String[] materials = {"左袖", "左袖·内侧", "外褂"};
        String[] active = {"左袖", "左袖·内侧", "other"};
        assertTrue(SurfaceCutoutGuideApi.setGuide(target, "model", keys, materials, "snag", active));
        var selection = SurfaceCutoutGuideOverlay.selectionFor(target, "model");
        keys[0] = materials[0] = active[0] = "changed";
        assertEquals(1, selection.materialGroup("外褂"));
        assertEquals(-2, selection.materialGroup("左袖"));
        assertEquals(-2, selection.materialGroup("左袖·内侧"));
        assertEquals(0, selection.materialGroup("左袖·内"));
        assertEquals(0, selection.materialGroup("other"));
        assertEquals(0, selection.materialGroup(null));
        assertEquals(100, selection.cutoutGroup(patch("model", "tear"), 0));
        assertEquals(-102, selection.cutoutGroup(patch("model", "snag"), 2));
        assertEquals(0, selection.cutoutGroup(patch("different", "snag"), 2));
        assertEquals(0, selection.cutoutGroup(patch("model", "TEAR"), 2));

        assertTrue(SurfaceCutoutGuideApi.setGuide(target, "model", new String[]{"snag", "tear"},
                new String[]{"外褂", "左袖·内侧", "左袖"}, "snag", new String[]{"左袖·内侧", "左袖"}));
        assertSame(selection, SurfaceCutoutGuideOverlay.selectionFor(target, "model"));
        assertTrue(SurfaceCutoutGuideApi.setGuide(target, "model", new String[]{"tear"}, null, " ", null));
        var next = SurfaceCutoutGuideOverlay.selectionFor(target, "model");
        assertNotSame(selection, next);
        assertEquals(100, next.cutoutGroup(patch("model", "tear"), 0));
    }

    @Test
    void replacesTheTargetAndClearsEmptySelections() {
        Entity first = entity(true), second = entity(true);
        assertTrue(SurfaceCutoutGuideApi.setGuide(first, "model", new String[]{"tear"}, null, null, null));
        assertTrue(SurfaceCutoutGuideApi.setGuide(second, "model", null, new String[]{"左袖"}, null, null));
        assertNull(SurfaceCutoutGuideOverlay.selectionFor(first, "model"));
        assertNotNull(SurfaceCutoutGuideOverlay.selectionFor(second, "model"));
        assertTrue(SurfaceCutoutGuideApi.setGuide(first, "model", new String[0], null, "tear", new String[]{"左袖"}));
        assertNull(SurfaceCutoutGuideOverlay.selectionFor(second, "model"));
        assertTrue(SurfaceCutoutGuideApi.setGuide(first, "model", null, new String[]{"左袖"}, null, null));
        SurfaceCutoutGuideApi.clear();
        assertNull(SurfaceCutoutGuideOverlay.selectionFor(first, "model"));
        assertDoesNotThrow(SurfaceCutoutGuideApi::drawOverlay);
    }

    @Test
    void selectsDecalsByStyleAndSeedAndKeepsOnlySelectedActiveSeeds() {
        Entity target = entity(true);
        int punctures = 1 << 4, cuts = 1 << 1;
        assertTrue(decalGuide(target, "model", cuts | punctures | 1 | 1 << 9,
                new int[]{13, 26, 13}, new int[]{26, 39, -5}));
        var selection = SurfaceCutoutGuideOverlay.selectionFor(target, "model");
        assertEquals(cuts | punctures, selection.decalStyles());
        assertTrue(selection.decalSelected(decal(4, 13)));
        assertTrue(selection.decalSelected(decal(1, 26)));
        assertFalse(selection.decalSelected(decal(2, 13)));
        assertFalse(selection.decalSelected(decal(4, 39)));
        assertArrayEquals(new int[]{26}, selection.activeDecalSlots());
        assertTrue(decalGuide(target, "model", cuts | punctures, new int[]{26, 13}, new int[]{26}));
        assertSame(selection, SurfaceCutoutGuideOverlay.selectionFor(target, "model"));

        assertTrue(decalGuide(target, "model", punctures, null, new int[]{-5, 39}));
        var any = SurfaceCutoutGuideOverlay.selectionFor(target, "model");
        assertTrue(any.decalSelected(decal(4, 12345)));
        assertFalse(any.decalSelected(decal(6, 13)));
        assertArrayEquals(new int[]{39, (1 << 19) - 5}, any.activeDecalSlots());
        assertEquals(0, any.canvasChannels());
        assertTrue(any.cutoutKeys().isEmpty() && any.materialNames().isEmpty());

        assertTrue(decalGuide(target, "model", punctures, new int[0], null));
        assertNull(SurfaceCutoutGuideOverlay.selectionFor(target, "model"));
        assertTrue(decalGuide(target, "model", punctures, null, null));
        assertTrue(decalGuide(target, "model", 1 | 1 << 7, null, null));
        assertNull(SurfaceCutoutGuideOverlay.selectionFor(target, "model"));
        assertFalse(decalGuide(entity(false), "model", punctures, null, null));
        assertFalse(decalGuide(target, " ", punctures, null, null));
    }

    private static com.shiroha.mmdskin.surface.Decal decal(int style, int seed) {
        if (style == com.shiroha.mmdskin.surface.Decal.STRIP)
            return new com.shiroha.mmdskin.surface.Decal("skin", style, 0, 0, 0, 0, 0, 0, 0, 1, 0, seed, null,
                    new float[]{0, 0, 0, 1, 0, 0}, new float[]{0, 0, 1, 0, 0, 1}, .1, null, null, 0);
        return com.shiroha.mmdskin.surface.Decal.mark("skin", style, 0, 0, 0, .2, .2, .2, 0, 1, 0, seed);
    }

    private static boolean decalGuide(Entity entity, String model, int styles, int[] seeds, int[] active) {
        return SurfaceCutoutGuideApi.setSurfaceGuide(entity, model, null, null, 0, styles, seeds, null, null, active);
    }

    @Test
    void oneSelectionNamesEveryKindAndTheSingleKindSettersAreItsCases() {
        Entity target = entity(true);
        assertTrue(SurfaceCutoutGuideApi.setSurfaceGuide(target, "model", new String[]{"tear"}, new String[]{"左袖"},
                2 | 64, 1 << 4, new int[]{13}, "tear", new String[]{"左袖"}, new int[]{13}));
        var all = SurfaceCutoutGuideOverlay.selectionFor(target, "model");
        assertEquals(Set.of("tear"), all.cutoutKeys());
        assertEquals(-2, all.materialGroup("左袖"));
        assertEquals(2, all.canvasChannels());
        assertTrue(all.decalSelected(decal(4, 13)));
        assertArrayEquals(new int[]{13}, all.activeDecalSlots());

        assertTrue(SurfaceCutoutGuideApi.setCanvasGuide(target, "model", 16));
        var canvas = SurfaceCutoutGuideOverlay.selectionFor(target, "model");
        assertEquals(16, canvas.canvasChannels());
        assertEquals(0, canvas.decalStyles());
        assertFalse(canvas.decalSelected(decal(4, 13)));
        assertTrue(SurfaceCutoutGuideApi.setGuide(target, "model", null, new String[]{"外褂"}, null, null));
        var materials = SurfaceCutoutGuideOverlay.selectionFor(target, "model");
        assertEquals(0, materials.canvasChannels());
        assertEquals(1, materials.materialGroup("外褂"));
        // Decal seeds without a style select nothing; with nothing else named the guide clears.
        assertTrue(SurfaceCutoutGuideApi.setSurfaceGuide(target, "model", null, null, 0, 0, new int[]{13}, null, null, new int[]{13}));
        assertNull(SurfaceCutoutGuideOverlay.selectionFor(target, "model"));
        assertTrue(SurfaceCutoutGuideApi.setSurfaceGuide(target, "model", null, null, 1, 1 << 4, new int[0], null, null, new int[]{13}));
        var none = SurfaceCutoutGuideOverlay.selectionFor(target, "model");
        assertEquals(0, none.decalStyles());
        assertEquals(0, none.activeDecalSlots().length);
    }

    @Test
    void hasOnlyTheFiveRhinoSafePublicMethods() throws NoSuchMethodException {
        var methods = Arrays.stream(SurfaceCutoutGuideApi.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers())).toList();
        assertEquals(5, methods.size());
        assertTrue(methods.stream().allMatch(method -> Modifier.isStatic(method.getModifiers())));
        assertEquals(boolean.class, SurfaceCutoutGuideApi.class.getMethod("setGuide", Entity.class, String.class,
                String[].class, String[].class, String.class, String[].class).getReturnType());
        assertEquals(boolean.class, SurfaceCutoutGuideApi.class.getMethod("setCanvasGuide", Entity.class, String.class,
                int.class).getReturnType());
        assertEquals(boolean.class, SurfaceCutoutGuideApi.class.getMethod("setSurfaceGuide", Entity.class, String.class,
                String[].class, String[].class, int.class, int.class, int[].class, String.class, String[].class, int[].class).getReturnType());
        assertEquals(void.class, SurfaceCutoutGuideApi.class.getMethod("clear").getReturnType());
        assertEquals(void.class, SurfaceCutoutGuideApi.class.getMethod("drawOverlay").getReturnType());
    }

    static Entity entity(boolean client) {
        Entity entity = mock(Entity.class);
        Level level = mock(Level.class);
        when(entity.level()).thenReturn(level);
        when(level.isClientSide()).thenReturn(client);
        return entity;
    }

    private static SurfaceCutoutApi.Patch patch(String model, String key) {
        return new SurfaceCutoutApi.Patch(model, key, Set.of("左袖"), 0, 0, 0, 1, 1, 1, 1, 0, 0, 0, 0);
    }
}
