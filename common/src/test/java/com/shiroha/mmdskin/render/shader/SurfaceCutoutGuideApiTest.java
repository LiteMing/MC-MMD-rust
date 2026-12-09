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
    void hasOnlyTheFourRhinoSafePublicMethods() throws NoSuchMethodException {
        var methods = Arrays.stream(SurfaceCutoutGuideApi.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers())).toList();
        assertEquals(4, methods.size());
        assertTrue(methods.stream().allMatch(method -> Modifier.isStatic(method.getModifiers())));
        assertEquals(boolean.class, SurfaceCutoutGuideApi.class.getMethod("setGuide", Entity.class, String.class,
                String[].class, String[].class, String.class, String[].class).getReturnType());
        assertEquals(boolean.class, SurfaceCutoutGuideApi.class.getMethod("setCanvasGuide", Entity.class, String.class,
                int.class).getReturnType());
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
