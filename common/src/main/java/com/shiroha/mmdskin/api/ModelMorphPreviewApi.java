package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.render.pipeline.ModelMorphPreview;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;

/** Local, temporary model morphs applied after animation and persistent model settings. */
public final class ModelMorphPreviewApi {
    private ModelMorphPreviewApi() {}

    /**
     * Requests a raw morph on the entity's local model. Zero actively overrides the weight.
     * The latest request for the same morph takes precedence across owners.
     * Call on the game client thread. Missing morphs are ignored during rendering.
     */
    public static boolean setOwned(LivingEntity entity, String morphName, float weight, String owner) {
        if (!isCurrentClientEntity(entity) || entity.isRemoved() || morphName == null
                || morphName.isBlank() || !Float.isFinite(weight) || owner == null || owner.isBlank()) {
            return false;
        }
        ModelMorphPreview.set(entity, morphName, Math.max(0f, Math.min(1f, weight)), owner);
        return true;
    }

    /** Releases just this owner's local morphs. The next evaluation uses the remaining sources. */
    public static boolean releaseOwned(LivingEntity entity, String owner) {
        return isCurrentClientEntity(entity) && owner != null && !owner.isBlank()
                && ModelMorphPreview.release(entity, owner);
    }

    private static boolean isCurrentClientEntity(LivingEntity entity) {
        if (entity == null || !entity.level().isClientSide) return false;
        Minecraft client = Minecraft.getInstance();
        return client != null && client.level == entity.level() && client.isSameThread();
    }
}
