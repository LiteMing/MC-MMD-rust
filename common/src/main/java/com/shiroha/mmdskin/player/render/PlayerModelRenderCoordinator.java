/* 文件职责：协调玩家模型在普通视角、第一人称与 VR 场景中的渲染切换。 */
package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.stage.client.StageActorPlacement;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.ui.selector.BodyInteractionScreen;
import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.render.policy.RenderPriorityService;
import com.shiroha.mmdskin.render.terrain.WorldClothTerrain;
import com.shiroha.mmdskin.config.RuntimeConfigPortHolder;
import com.shiroha.mmdskin.config.ModelConfigData;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ScriptedModelStateClient;
import com.shiroha.mmdskin.player.animation.AnimationStateManager;
import com.shiroha.mmdskin.player.animation.PendingAnimSignalCache;
import com.shiroha.mmdskin.player.port.VrRuntimePort;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper;
import com.shiroha.mmdskin.model.runtime.ModelInstance;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.render.scene.MutableRenderPose;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/** 文件职责：协调玩家模型在普通视角、第一人称与 VR 场景中的渲染切换。 */
public final class PlayerModelRenderCoordinator {

    private PlayerModelRenderCoordinator() {
    }

    static PlayerRenderAction render(PlayerRenderSelection selection,
                                                    AbstractClientPlayer player,
                                                   float entityYaw,
                                                   float tickDelta,
                                                   PoseStack matrixStack,
                                                   MultiBufferSource vertexConsumers,
                                                   int packedLight,
                                                   ManagedModel modelData) {
        ModelInstance model = modelData.modelInstance();
        if (InventoryRenderHelper.isRenderingPreview()) {
            return renderInventory(player, tickDelta, matrixStack, vertexConsumers, packedLight, modelData);
        }
        if (BodyInteractionScreen.localModelOpacity(player, RenderScene.WORLD) == 0.0f) {
            return PlayerRenderAction.CANCEL;
        }
        VrRuntimePort vrRuntime = FirstPersonManager.vrRuntime();

        float[] size = PlayerRenderHelper.getModelSize(modelData);
        boolean staged = modelData.entityState().playStageAnim;
        boolean isVr = !staged && selection.isLocalPlayer() && vrRuntime.isLocalPlayerInVr();
        syncVrState(modelData, player, tickDelta, isVr, vrRuntime);

        ModelConfigData modelConfig = ModelConfigManager.getConfig(selection.selectedModel());
        float combinedScale = size[0] * modelConfig.modelScale;
        long modelHandle = model.getModelHandle();
        if (selection.isLocalPlayer()) {
            FirstPersonManager.preRender(modelHandle, combinedScale, true);
        }
        boolean isFirstPerson = !staged && !isVr && selection.isLocalPlayer() && FirstPersonManager.isActive();
        var state = modelData.entityState();
        long currentFrame = RenderPriorityService.get().currentFrameIndex();
        boolean alreadyPrepared = state != null && state.lastWorldPreparedFrame == currentFrame;

        if (!alreadyPrepared) {
            boolean scripted = ScriptedModelStateClient.updateAnimation(player, modelData, !isVr && !player.isSleeping());
            if (!selection.isLocalPlayer() && !scripted) {
                com.shiroha.mmdskin.player.sync.PresentationClient.apply(player, modelData);
            }
            if (!isVr && !scripted) {
                AnimationStateManager.updateAnimationState(player, modelData);
            }
            consumePendingSignals(player, modelData, selection.isLocalPlayer());
        }

        MutableRenderPose params = FirstPersonManager.preparedEyeRenderPose(model, currentFrame);
        if (params == null) {
            params = PlayerRenderHelper.calculateMutableRenderPose(player, modelData, tickDelta, !isVr && !isFirstPerson);
        }
        if (!alreadyPrepared) {
            PlayerRagdollRender.apply(player, modelData, params, size[0], tickDelta, !isVr && !isFirstPerson);
            if (isVr || isFirstPerson) {
                PlayerRenderHelper.clearFootTerrain(modelData);
            } else {
                PlayerRenderHelper.updateFootTerrain(player, modelData, size[0], params.bodyYaw, tickDelta);
            }
            if (state != null) {
                if (!isVr && ConfigManager.isWorldClothCollisionEnabled()
                        && RenderPriorityService.get().shouldUseWorldClothCollision(player)) {
                    if (state.worldClothTerrain == null) state.worldClothTerrain = new WorldClothTerrain();
                    state.worldClothTerrain.update(player, model, params, size[0], tickDelta);
                } else if (state.worldClothTerrain != null) {
                    state.worldClothTerrain.clear(model);
                }
            }
        }
        if (selection.isLocalPlayer()) {
            FirstPersonManager.syncRenderTransform(size[0], modelConfig.modelScale, modelData.renderProperties(), params.rotation(), modelData.animationLibrary().sleepYawOffsetDegrees());
        }
        boolean needsPostRenderSync = selection.isLocalPlayer();

        matrixStack.pushPose();
        try {
            if (!isVr && StageActorPlacement.origin(player) == null)
                matrixStack.translate(0.0, PlayerRenderHelper.crouchOriginCorrection(player), 0.0);
            if (isFirstPerson && FirstPersonManager.shouldUseModelShiftAlignment(player)) {
                FirstPersonManager.refreshEyeBonePosition(modelHandle);
                Vec3 modelShift = FirstPersonManager.computeFirstPersonModelShift(
                        player, tickDelta, size[0], modelConfig.modelScale, params);
                if (modelShift != null && (modelShift.x != 0.0d || modelShift.y != 0.0d || modelShift.z != 0.0d)) {
                    matrixStack.translate(modelShift.x, modelShift.y, modelShift.z);
                }
            }
            matrixStack.scale(size[0], size[0], size[0]);
            RenderSystem.setShader(GameRenderer::getRendertypeEntityTranslucentShader);
            RenderScene context = isFirstPerson ? RenderScene.FIRST_PERSON : RenderScene.WORLD;
            model.render(player, params.bodyYaw, params.bodyPitch, params.translation, tickDelta, matrixStack, packedLight,
                    context, params.rotation());

            if (needsPostRenderSync) {
                FirstPersonManager.postRender(modelHandle, player, tickDelta);
                needsPostRenderSync = false;
            }

            ItemRenderHelper.renderItems(
                    player,
                    modelData,
                    matrixStack,
                    vertexConsumers,
                    packedLight,
                    modelConfig,
                    tickDelta,
                    size[0]);
            return PlayerRenderAction.CANCEL;
        } finally {
            try {
                if (needsPostRenderSync) {
                    FirstPersonManager.postRender(modelHandle, player, tickDelta);
                }
            } finally {
                matrixStack.popPose();
            }
        }
    }

    private static PlayerRenderAction renderInventory(AbstractClientPlayer player, float tickDelta, PoseStack stack,
                                                       MultiBufferSource buffers, int packedLight, ManagedModel managed) {
        ModelInstance model = managed.modelInstance();
        if (managed.entityState().worldClothTerrain != null) managed.entityState().worldClothTerrain.clear(model);
        PlayerRenderHelper.clearFootTerrain(managed);
        if (!InventoryRenderHelper.applyAction(managed)
                && !ScriptedModelStateClient.updateAnimation(player, managed, !player.isSleeping())
                && !managed.entityState().playCustomAnim) {
            AnimationStateManager.updateAnimationState(player, managed);
        }
        float scale = managed.renderProperties().inventoryScale();
        var modelConfig = ModelConfigManager.getConfig(model.getModelName());
        stack.pushPose();
        try {
            stack.scale(scale, scale, scale);
            RenderSystem.setShader(GameRenderer::getRendertypeEntityTranslucentShader);
            model.render(player, player.yBodyRot, 0.0f, new Vector3f(), tickDelta, stack, packedLight, RenderScene.INVENTORY);
            ItemRenderHelper.renderItems(player, managed, stack, buffers, packedLight, modelConfig, tickDelta, scale);
            return PlayerRenderAction.CANCEL;
        } finally {
            stack.popPose();
        }
    }

    private static void syncVrState(ManagedModel modelData,
                                    AbstractClientPlayer player,
                                    float tickDelta,
                                    boolean isVr,
                                    VrRuntimePort vrRuntime) {
        ModelInstance model = modelData.modelInstance();
        if (!(model instanceof BaseModelInstance abstractModel)) {
            return;
        }

        if (isVr) {
            vrRuntime.applyMmdRenderState(true);
            if (!abstractModel.isVrActive()) {
                MmdSkinRendererPlayerHelper.suppressDefaultAnimationState(modelData);
                vrRuntime.setModelVrEnabled(model.getModelHandle(), true);
                abstractModel.setVrActive(true);
            }
            vrRuntime.updateModelVr(model.getModelHandle(), player, tickDelta, RuntimeConfigPortHolder.get().getVrArmIkStrength());
            return;
        }

        vrRuntime.applyMmdRenderState(false);
        if (abstractModel.isVrActive()) {
            vrRuntime.setModelVrEnabled(model.getModelHandle(), false);
            abstractModel.setVrActive(false);
            if (!modelData.entityState().playStageAnim) MmdSkinRendererPlayerHelper.resetModelAnimationState(player, modelData);
        }
    }

    /** 同步动画、脚步地形和布料，为批量更新或第一人称相机准备当前帧。 */
    public static RenderScene prepareWorldState(AbstractClientPlayer player,
                                                        ManagedModel modelData,
                                                        String selectedModel,
                                                        boolean isLocalPlayer,
                                                        float tickDelta,
                                                        long currentFrame,
                                                        MutableRenderPose outPose) {
        ModelInstance model = modelData.modelInstance();
        VrRuntimePort vrRuntime = FirstPersonManager.vrRuntime();
        float[] size = PlayerRenderHelper.getModelSize(modelData);
        boolean staged = modelData.entityState().playStageAnim;
        boolean isVr = !staged && isLocalPlayer && vrRuntime.isLocalPlayerInVr();
        syncVrState(modelData, player, tickDelta, isVr, vrRuntime);

        ModelConfigData modelConfig = ModelConfigManager.getConfig(selectedModel);
        float combinedScale = size[0] * modelConfig.modelScale;
        if (isLocalPlayer) {
            FirstPersonManager.preRender(model.getModelHandle(), combinedScale, true);
        }
        boolean isFirstPerson = !staged && !isVr && isLocalPlayer && FirstPersonManager.isActive();

        boolean scripted = ScriptedModelStateClient.updateAnimation(player, modelData, !isVr && !player.isSleeping());
        if (!isLocalPlayer && !scripted) {
            com.shiroha.mmdskin.player.sync.PresentationClient.apply(player, modelData);
        }
        if (!isVr && !scripted) {
            AnimationStateManager.updateAnimationState(player, modelData);
        }
        consumePendingSignals(player, modelData, isLocalPlayer);

        MutableRenderPose params = PlayerRenderHelper.calculateMutableRenderPose(player, modelData, tickDelta,
                !isVr && !isFirstPerson);
        PlayerRagdollRender.apply(player, modelData, params, size[0], tickDelta, !isVr && !isFirstPerson);
        if (isLocalPlayer) {
            FirstPersonManager.syncRenderTransform(size[0], modelConfig.modelScale, modelData.renderProperties(), params.rotation(), modelData.animationLibrary().sleepYawOffsetDegrees());
        }
        if (isVr || isFirstPerson) {
            PlayerRenderHelper.clearFootTerrain(modelData);
        } else {
            PlayerRenderHelper.updateFootTerrain(player, modelData, size[0], params.bodyYaw, tickDelta);
        }
        var state = modelData.entityState();
        if (state != null) {
            if (!isVr && ConfigManager.isWorldClothCollisionEnabled()
                    && RenderPriorityService.get().shouldUseWorldClothCollision(player)) {
                if (state.worldClothTerrain == null) state.worldClothTerrain = new WorldClothTerrain();
                state.worldClothTerrain.update(player, model, params, size[0], tickDelta);
            } else if (state.worldClothTerrain != null) {
                state.worldClothTerrain.clear(model);
            }
            state.lastWorldPreparedFrame = currentFrame;
        }

        outPose.bodyYaw = params.bodyYaw;
        outPose.bodyPitch = params.bodyPitch;
        outPose.glideRotation = params.glideRotation;
        outPose.bodyRotation = params.bodyRotation;
        outPose.translation.set(params.translation);
        return isFirstPerson ? RenderScene.FIRST_PERSON : RenderScene.WORLD;
    }

    private static void consumePendingSignals(AbstractClientPlayer player,
                                              ManagedModel modelData,
                                              boolean isLocalPlayer) {
        if (isLocalPlayer) {
            return;
        }

        PendingAnimSignalCache.SignalType signal = PendingAnimSignalCache.consume(player.getUUID());
        if (signal == PendingAnimSignalCache.SignalType.RESET) {
            MmdSkinRendererPlayerHelper.stopCustomAnimation(player);
        }
    }
}
