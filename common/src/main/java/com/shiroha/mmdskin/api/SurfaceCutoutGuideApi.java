package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.render.shader.SurfaceCutoutGuideOverlay;
import net.minecraft.world.entity.Entity;

/**
 * Client-side blue outline guides on one entity's skinned model. A guide names surface objects of any kind: cutout
 * patches, whole materials, canvas mark channels and surface decals; {@link #setSurfaceGuide} takes them all and the
 * other setters are its single-kind cases. Setting a guide replaces the one before.
 */
public final class SurfaceCutoutGuideApi {
    private SurfaceCutoutGuideApi() {}

    /**
     * Outlines, together:
     * <ul>
     * <li>cutout patches ({@link SurfaceCutoutApi}) by exact key;</li>
     * <li>full material surfaces by exact name;</li>
     * <li>the canvas marks still on the model in {@code canvasChannels}: 1 dirt, 2 blood, 8 soot, 16 paint;</li>
     * <li>surface decals ({@link SurfaceCanvasApi#setDecalsJson}) by their own drawn coverage, those whose style is in
     * {@code decalStyles} (a mask of 1 << style, e.g. 2 | 16 for styles 1 and 4) and whose seed is in
     * {@code decalSeeds}; null seeds take every decal of those styles.</li>
     * </ul>
     * Null arrays and blank names count as empty. The active key, names and seeds (at most eight decals) highlight
     * selected targets. A selection naming nothing clears the guide.
     */
    public static boolean setSurfaceGuide(Entity entity, String model, String[] cutoutKeys, String[] materialNames,
                                          int canvasChannels, int decalStyles, int[] decalSeeds, String activeCutoutKey,
                                          String[] activeMaterialNames, int[] activeDecalSeeds) {
        if (entity == null || !entity.level().isClientSide() || entity.isRemoved()
                || model == null || model.isBlank()) return false;
        SurfaceCutoutGuideOverlay.select(entity, model, cutoutKeys, materialNames, canvasChannels, decalStyles, decalSeeds,
                activeCutoutKey, activeMaterialNames, activeDecalSeeds);
        return true;
    }

    /** {@link #setSurfaceGuide} with cutout patches and materials only. */
    public static boolean setGuide(Entity entity, String model, String[] cutoutKeys, String[] materialNames,
                                   String activeCutoutKey, String[] activeMaterialNames) {
        return setSurfaceGuide(entity, model, cutoutKeys, materialNames, 0, 0, null, activeCutoutKey, activeMaterialNames, null);
    }

    /** {@link #setSurfaceGuide} with canvas mark channels only; 0 clears. */
    public static boolean setCanvasGuide(Entity entity, String model, int channels) {
        return setSurfaceGuide(entity, model, null, null, channels, 0, null, null, null, null);
    }

    public static void clear() {
        SurfaceCutoutGuideOverlay.clear();
    }

    /** Draws and consumes this frame's capture. Call during the GUI render pass. */
    public static void drawOverlay() {
        SurfaceCutoutGuideOverlay.drawOverlay();
    }
}
