package com.shiroha.mmdskin.mixin.fabric;

import com.shiroha.mmdskin.api.BodyMorphTransitionApi;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntity.class)
abstract class LivingEntitySleepMixin {
    @Inject(method = "startSleeping", at = @At("TAIL"))
    private void mmdskin$startSleeping(BlockPos bed, CallbackInfo ci) {
        BodyMorphTransitionApi.sleepChanged((LivingEntity)(Object)this);
    }

    @Inject(method = "stopSleeping", at = @At("TAIL"))
    private void mmdskin$stopSleeping(CallbackInfo ci) {
        BodyMorphTransitionApi.sleepChanged((LivingEntity)(Object)this);
    }
}
