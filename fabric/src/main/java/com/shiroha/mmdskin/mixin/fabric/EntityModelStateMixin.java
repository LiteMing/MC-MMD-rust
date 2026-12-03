package com.shiroha.mmdskin.mixin.fabric;

import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.stage.server.application.StageMobAi;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Persists explicit per-entity MMD model state across chunk unloads and world restarts. */
@Mixin(Entity.class)
public abstract class EntityModelStateMixin {
    @Inject(method = "saveWithoutId", at = @At("RETURN"))
    private void mmdskin$saveModelState(CompoundTag tag, CallbackInfoReturnable<CompoundTag> cir) {
        ModelStateApi.writeToTag((Entity) (Object) this, cir.getReturnValue());
        StageMobAi.saveOriginalState((Entity) (Object) this, cir.getReturnValue());
    }

    @Inject(method = "load", at = @At("TAIL"))
    private void mmdskin$loadModelState(CompoundTag tag, CallbackInfo ci) {
        ModelStateApi.readFromTag((Entity) (Object) this, tag);
    }
}
