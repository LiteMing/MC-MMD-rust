package com.shiroha.mmdskin.mixin.fabric;

import com.shiroha.mmdskin.stage.client.StageActorPlacement;
import com.shiroha.mmdskin.render.shader.EntityOutlineMask;
import com.shiroha.mmdskin.render.shader.EntityOutlineComposite;

import com.shiroha.mmdskin.compat.vr.VRArmHider;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.fabric.YsmCompat;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.player.render.PlayerBoneRenderFrame;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import com.shiroha.mmdskin.scene.client.SceneModelManager;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.joml.Matrix4f;

/** LevelRenderer Mixin，用于在 MMD 第一人称与 VR 场景下决定本地玩家是否强制渲染。 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Shadow private ClientLevel level;

    @Redirect(method = "renderEntity", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;render(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V"))
    private void mmdskin$placeStageActor(net.minecraft.client.renderer.entity.EntityRenderDispatcher dispatcher,
                                         Entity entity, double x, double y, double z, float yaw, float tick,
                                         PoseStack stack, MultiBufferSource buffers, int light) {
        Entity previous = EntityOutlineMask.enterEntity(entity, buffers);
        try {
            StageActorPlacement.renderWorldActor(dispatcher, entity, x, y, z, yaw, tick, stack, buffers, light);
        } finally {
            EntityOutlineMask.leaveEntity(previous);
        }
    }

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void mmdskin$beginBoneRenderPass(PoseStack stack, float tick, long finish, boolean outline,
                                             Camera camera, GameRenderer renderer, LightTexture light,
                                             Matrix4f projection, CallbackInfo ci) {
        PlayerBoneRenderFrame.beginWorldPass(level, camera, stack.last().pose(), projection);
        if (!IrisCompat.isRenderingShadows()) EntityOutlineComposite.beginFrame();
    }

    @Inject(method = "doEntityOutline", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;blitToScreen(IIZ)V", shift = At.Shift.AFTER))
    private void mmdskin$compositeEntityOutline(CallbackInfo ci) {
        EntityOutlineComposite.draw();
    }

    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void mmdskin$endBoneRenderPass(CallbackInfo ci) {
        PlayerBoneRenderFrame.endWorldPass();
    }

    @Inject(method = "renderEntity", at = @At("HEAD"))
    private void mmdskin$beginPlayerBoneDraw(Entity entity, double cameraX, double cameraY, double cameraZ,
                                            float partialTick, PoseStack stack, MultiBufferSource buffers, CallbackInfo ci) {
        if (entity instanceof LivingEntity living) {
            PlayerBoneRenderFrame.beginEntity(living, stack.last().pose(), cameraX, cameraY, cameraZ);
        }
    }

    @Inject(method = "renderEntity", at = @At("RETURN"))
    private void mmdskin$endPlayerBoneDraw(Entity entity, double cameraX, double cameraY, double cameraZ,
                                          float partialTick, PoseStack stack, MultiBufferSource buffers, CallbackInfo ci) {
        if (entity instanceof LivingEntity) PlayerBoneRenderFrame.endEntity();
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/platform/Lighting;setupLevel(Lorg/joml/Matrix4f;)V", shift = At.Shift.AFTER))
    private void mmdskin$renderPlacedScene(PoseStack stack, float tick, long finish, boolean outline,
                                           Camera camera, GameRenderer renderer, LightTexture light,
                                           Matrix4f projection, CallbackInfo ci) {
        SceneModelManager.getInstance().renderScene(stack, camera, tick);
    }

    @Redirect(
        method = "renderLevel",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;isDetached()Z", ordinal = 0)
    )
    private boolean onCameraIsDetached(Camera camera) {
        if (IrisCompat.isRenderingShadows()) {
            return camera.isDetached();
        }

        Entity entity = camera.getEntity();
        if (!(entity instanceof AbstractClientPlayer player)) {
            return camera.isDetached();
        }
        if (!ConfigManager.isOwnPlayerMmdRenderingEnabled()) {
            return camera.isDetached();
        }

        String playerName = player.getName().getString();
        String selectedModel = PlayerModelSyncService.getPlayerModel(player.getUUID(), playerName, true);

        boolean isMmdDefault = selectedModel == null || selectedModel.isEmpty()
                || selectedModel.equals("默认 (原版渲染)");
        boolean isMmdActive = !isMmdDefault;
        boolean isVanilaMmdModel = isMmdActive && (selectedModel.equals("VanillaModel")
                || selectedModel.equalsIgnoreCase("vanilla")
                || selectedModel.equals("VanilaModel")
                || selectedModel.equalsIgnoreCase("vanila"));

        if (isMmdActive && !isVanilaMmdModel && VRArmHider.isLocalPlayerInVR()) {
            return true;
        }

        if (FirstPersonManager.shouldRenderFirstPerson() && isMmdActive && !isVanilaMmdModel) {

            if (YsmCompat.isYsmModelActive(player)) {
                if (YsmCompat.isDisableSelfModel()) {
                    return camera.getXRot() >= 0;
                }
                return false;
            }

            return true;
        }

        return camera.isDetached();
    }
}
