package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.player.render.PlayerBoneRenderFrame;
import java.util.Optional;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;

/** Evaluated PMX attachments after the entity draw in the current client world pass. */
public final class EntityBoneAttachmentApi {
    private EntityBoneAttachmentApi() {}

    /** Tries the exact model bone name first, then a supported alias for the same humanoid joint. */
    public static Optional<Matrix4d> findWorldTransform(LivingEntity entity, String modelId, String boneName) {
        return PlayerBoneRenderFrame.findWorldTransform(entity, modelId, boneName);
    }

    public static Optional<Vec3> findWorldPosition(LivingEntity entity, String modelId, String boneName) {
        return findWorldTransform(entity, modelId, boneName)
                .map(m -> new Vec3(m.m30(), m.m31(), m.m32()));
    }
}
