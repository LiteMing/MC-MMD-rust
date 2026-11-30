package com.shiroha.mmdskin.mixin.fabric;

import com.shiroha.mmdskin.fabric.YsmCompat;
import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.player.render.ThirdPersonCamera;
import net.minecraft.client.Camera;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 相机 Mixin，用于接管舞台模式、VR 第一人称与模型视角第一人称相机位置（游泳/滑翔或原版视角模式下不移动相机）。 */
@Mixin(Camera.class)
public abstract class CameraMixin {

    @Shadow
    protected abstract void setPosition(double x, double y, double z);

    @Shadow
    protected abstract void setRotation(float yaw, float pitch);

    @ModifyArg(method = "setup", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;getMaxZoom(D)D"))
    private double mmdskin$thirdPersonDistance(double distance) {
        Camera camera = (Camera) (Object) this;
        var settings = ThirdPersonCamera.resolve(camera.getEntity());
        if (settings == null) return distance;
        setRotation(camera.getYRot() + settings.yaw(), Mth.clamp(camera.getXRot() + settings.pitch(), -89, 89));
        return settings.distance();
    }

    @Inject(method = "setup", at = @At("TAIL"))
    private void onSetup(BlockGetter level, Entity entity, boolean detached, boolean mirrored, float partialTick, CallbackInfo ci) {
        var editor = com.shiroha.mmdskin.ui.selector.SkinEditorCamera.active((Camera) (Object) this, partialTick);
        if (editor != null) {
            Vec3 position = editor.position(partialTick);
            setPosition(position.x, position.y, position.z);
            setRotation(editor.yaw(), editor.pitch());
            return;
        }
        MMDCameraController controller = MMDCameraController.getInstance();
        if (controller.isActive()) {
            controller.checkEscapeKey();
            if (controller.isActive()) {
                controller.updateCamera();
                if (controller.isActive()) {
                    this.setPosition(controller.getCameraX(), controller.getCameraY(), controller.getCameraZ());
                    this.setRotation(controller.getCameraYaw(), controller.getCameraPitch());
                }
            }
        } else if (!detached) {
            boolean vrEyeCameraActive = FirstPersonManager.isVrEyeCameraActive();
            boolean modelEyeCameraActive = !vrEyeCameraActive && FirstPersonManager.shouldMoveCameraToEyeBone(entity);
            if (vrEyeCameraActive || modelEyeCameraActive) {
                if (entity instanceof LivingEntity living) {
                    boolean ysmActive = YsmCompat.isYsmModelActive(living);
                    boolean ysmDisableSelf = YsmCompat.isDisableSelfModel();
                    if (ysmActive && !ysmDisableSelf) {
                        return;
                    }
                }

                if (vrEyeCameraActive) {
                    Vec3 vrCameraPos = FirstPersonManager.getVrCameraPosition(entity, partialTick);
                    FirstPersonManager.setLastCameraPos(vrCameraPos);
                    this.setPosition(vrCameraPos.x, vrCameraPos.y, vrCameraPos.z);
                    return;
                }

                Vec3 finalPos = FirstPersonManager.computeModelEyeCameraPosition(entity, partialTick);
                FirstPersonManager.setLastCameraPos(finalPos);
                this.setPosition(finalPos.x, finalPos.y, finalPos.z);
                this.setRotation(entity.getViewYRot(partialTick), entity.getViewXRot(partialTick));
            }
        }
    }
}
