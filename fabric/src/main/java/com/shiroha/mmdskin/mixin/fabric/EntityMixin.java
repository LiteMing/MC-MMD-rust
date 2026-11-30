package com.shiroha.mmdskin.mixin.fabric;

import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** 实体 Mixin，用于同步 VR 或模型视角第一人称下的眼睛位置与视线向量（游泳/滑翔或原版视角模式下不覆写）。 */
@Mixin(Entity.class)
public abstract class EntityMixin {
    @Inject(method = "getEyePosition(F)Lnet/minecraft/world/phys/Vec3;", at = @At("HEAD"), cancellable = true)
    private void onGetEyePosition(float partialTick, CallbackInfoReturnable<Vec3> cir) {
        Entity entity = (Entity) (Object) this;
        boolean vrEyeCameraActive = FirstPersonManager.isVrEyeCameraActive();
        boolean modelEyeCameraActive = !vrEyeCameraActive && FirstPersonManager.shouldMoveCameraToEyeBone(entity);
        if (!vrEyeCameraActive && !modelEyeCameraActive) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.player.getUUID().equals(entity.getUUID())) {
            if (vrEyeCameraActive) {
                net.minecraft.client.Camera camera = mc.gameRenderer.getMainCamera();
                if (camera.isInitialized() && camera.getEntity() == entity) {
                    cir.setReturnValue(camera.getPosition());
                    return;
                }
                cir.setReturnValue(FirstPersonManager.getVrCameraPosition(entity, partialTick));
                return;
            }

            if (mc.options.getCameraType().isFirstPerson()) {
                net.minecraft.client.Camera camera = mc.gameRenderer.getMainCamera();
                if (camera.isInitialized() && camera.getEntity() == entity) {
                    cir.setReturnValue(camera.getPosition());
                    return;
                }
                cir.setReturnValue(FirstPersonManager.computeModelEyeCameraPosition(entity, partialTick));
                return;
            }

            cir.setReturnValue(FirstPersonManager.getRotatedEyePosition(entity, partialTick));
        }
    }

    @Inject(method = "getViewVector(F)Lnet/minecraft/world/phys/Vec3;", at = @At("HEAD"), cancellable = true)
    private void onGetViewVector(float partialTick, CallbackInfoReturnable<Vec3> cir) {
        Entity entity = (Entity) (Object) this;
        boolean vrEyeCameraActive = FirstPersonManager.isVrEyeCameraActive();
        boolean modelEyeCameraActive = !vrEyeCameraActive && FirstPersonManager.shouldMoveCameraToEyeBone(entity);
        if (!vrEyeCameraActive && !modelEyeCameraActive) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.player.getUUID().equals(entity.getUUID())
                && mc.options.getCameraType().isFirstPerson()) {
            net.minecraft.client.Camera camera = mc.gameRenderer.getMainCamera();
            if (camera.isInitialized() && camera.getEntity() == entity) {
                float originalYaw = camera.getYRot();
                float originalPitch = camera.getXRot();
                float pitchRad = originalPitch * ((float) Math.PI / 180F);
                float yawRad = -originalYaw * ((float) Math.PI / 180F);
                float cosYaw = Mth.cos(yawRad);
                float sinYaw = Mth.sin(yawRad);
                float cosPitch = Mth.cos(pitchRad);
                float sinPitch = Mth.sin(pitchRad);
                cir.setReturnValue(new Vec3((double) (sinYaw * cosPitch), (double) (-sinPitch), (double) (cosYaw * cosPitch)));
            }
        }
    }
}
