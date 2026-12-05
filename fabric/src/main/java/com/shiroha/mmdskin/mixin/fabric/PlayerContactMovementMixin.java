package com.shiroha.mmdskin.mixin.fabric;

import com.shiroha.mmdskin.entity.BodyContactMovement;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Player.class)
abstract class PlayerContactMovementMixin {
    @Inject(method = "checkMovementStatistics", at = @At("HEAD"))
    private void mmdskin$recordContactMovement(double dx, double dy, double dz, CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player) BodyContactMovement.recordPlayerStep(player, dx, dz);
    }
}
