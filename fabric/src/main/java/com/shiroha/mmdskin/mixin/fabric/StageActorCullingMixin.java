package com.shiroha.mmdskin.mixin.fabric;

import com.shiroha.mmdskin.stage.client.StageActorPlacement;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EntityRenderDispatcher.class)
public abstract class StageActorCullingMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private void mmdskin$testStageOrigin(Entity actor, Frustum frustum, double x, double y, double z,
                                         CallbackInfoReturnable<Boolean> result) {
        var origin = StageActorPlacement.origin(actor);
        if (origin != null) {
            double dx = origin.x() - x, dy = origin.y() - y, dz = origin.z() - z;
            result.setReturnValue(actor.shouldRenderAtSqrDistance(dx * dx + dy * dy + dz * dz));
        }
    }
}
