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

    public static void clear() {
        SurfaceCutoutGuideOverlay.clear();
    }

    /** Draws and consumes this frame's capture. Call during the GUI render pass. */
    public static void drawOverlay() {
        SurfaceCutoutGuideOverlay.drawOverlay();
    }
}
