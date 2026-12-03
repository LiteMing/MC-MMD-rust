package com.shiroha.mmdskin.mixin.fabric;

import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import net.minecraft.client.MouseHandler;
import com.shiroha.mmdskin.player.render.ModelGrabController;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * MouseHandler Mixin — 舞台模式下拦截鼠标点击和视角旋转
 */
@Mixin(MouseHandler.class)
public abstract class MouseHandlerMixin {

    @Shadow private double accumulatedDX;
    @Shadow private double accumulatedDY;

    @Inject(method = "onPress", at = @At("HEAD"), cancellable = true)
    private void onStageMousePress(long window, int button, int action, int mods, CallbackInfo ci) {
        MMDCameraController controller = MMDCameraController.getInstance();
        if (!controller.shouldBlockWorldInput()) return;

        if (action == 1 && button == 1 && controller.hasPlaybackControls()) {
            controller.openPlaybackControls();
        } else if (ModelGrabController.MOUSE.matchesMouse(button)) {
            ModelGrabController.MOUSE.setDown(action == 1);
        }
        ci.cancel();
    }

    @Inject(method = "turnPlayer", at = @At("HEAD"), cancellable = true)
    private void onStageTurnPlayer(CallbackInfo ci) {
        MMDCameraController controller = MMDCameraController.getInstance();
        if (controller.shouldBlockInput()) {
            controller.turnFreeCamera(this.accumulatedDX, this.accumulatedDY);
            this.accumulatedDX = 0.0;
            this.accumulatedDY = 0.0;
            ci.cancel();
        }
    }
}

