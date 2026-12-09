package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.render.shader.SurfaceCutoutGuideOverlay;
import net.minecraft.world.entity.Entity;

/** Client-side mending guides for one entity's skinned model. */
public final class SurfaceCutoutGuideApi {
    private SurfaceCutoutGuideApi() {}

    /**
     * Selects cutout patch keys and full material surfaces by exact name. Null arrays and blank entries
     * count as empty. Empty selections clear the guide. Active names highlight selected targets.
     */
    public static boolean setGuide(Entity entity, String model, String[] cutoutKeys, String[] materialNames,
                                   String activeCutoutKey, String[] activeMaterialNames) {
        if (entity == null || !entity.level().isClientSide() || entity.isRemoved()
                || model == null || model.isBlank()) return false;
        SurfaceCutoutGuideOverlay.select(entity, model, cutoutKeys, materialNames, activeCutoutKey, activeMaterialNames);
        return true;
    }

    /**
     * Outlines the canvas marks still on the model: 1 dirt, 2 blood, 8 soot, 16 paint, combined as a mask.
     * Uses the same overlay as the mending guide, so it replaces any guide set before; 0 clears.
     */
    public static boolean setCanvasGuide(Entity entity, String model, int channels) {
        if (entity == null || !entity.level().isClientSide() || entity.isRemoved()
                || model == null || model.isBlank()) return false;
        SurfaceCutoutGuideOverlay.selectCanvas(entity, model, channels);
        return true;
    }

    public static void clear() {
        SurfaceCutoutGuideOverlay.clear();
    }

    /** Draws and consumes this frame's capture. Call during the GUI render pass. */
    public static void drawOverlay() {
        SurfaceCutoutGuideOverlay.drawOverlay();
    }
}
