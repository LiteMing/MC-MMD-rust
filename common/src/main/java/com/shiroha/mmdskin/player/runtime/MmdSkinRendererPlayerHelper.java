package com.shiroha.mmdskin.player.runtime;

import com.shiroha.mmdskin.stage.client.StageActorPlacement;

import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.player.animation.AnimationStateManager;
import com.shiroha.mmdskin.player.animation.GesturePlayback;
import com.shiroha.mmdskin.player.animation.PendingAnimSignalCache;
import com.shiroha.mmdskin.player.model.PlayerModelResolver;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelInstance;
import com.shiroha.mmdskin.stage.client.sync.StageAnimSyncHelper;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.player.Player;

/**
 * 玩家动画控制辅助类。
 */
public final class MmdSkinRendererPlayerHelper {
    private static final float STAGE_TRANSITION_TIME = 0.3f;
    private static final float ACTION_TRANSITION_TIME = 0.18f;

    public static boolean isUsingMmdModel(Player player) {
        if (player == null) return false;
        String playerName = player.getName().getString();
        Minecraft mc = Minecraft.getInstance();
        boolean isLocalPlayer = mc.player != null && mc.player.getUUID().equals(player.getUUID());
        boolean renderEnabled = isLocalPlayer
                ? com.shiroha.mmdskin.config.ConfigManager.isOwnPlayerMmdRenderingEnabled()
                : com.shiroha.mmdskin.config.ConfigManager.isOtherPlayersMmdRenderingEnabled();
        String selectedModel = PlayerModelSyncService.getPlayerModel(player.getUUID(), playerName, isLocalPlayer);
        return isUsingMmdModel(selectedModel, renderEnabled);
    }

    public static boolean isUsingMmdModel(String selectedModel, boolean renderEnabled) {
        return renderEnabled
                && selectedModel != null
                && !selectedModel.isEmpty()
                && !selectedModel.equals(UIConstants.DEFAULT_MODEL_NAME);
    }

    private MmdSkinRendererPlayerHelper() {
    }

    public static void stopCustomAnimation(Player player) {
        PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(player);
        if (resolved == null) return;

        var state = resolved.model().entityState();
        if (!state.playStageAnim && !state.scriptedAnimationPlaying && (state.playCustomAnim || state.gesture != null)) {
            resetModelAnimationState(player, resolved.model());
        }
    }

    public static void CustomAnim(Player player, String id) {
        tryCustomAnim(player, id);
    }

    public static boolean tryCustomAnim(Player player, String id) {
        PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(player);
        if (resolved == null) return false;

        ManagedModel managedModel = resolved.model();
        if (managedModel.entityState().playStageAnim || managedModel.entityState().scriptedAnimationPlaying) return false;
        if (GesturePlayback.isEncoded(id)) {
            GesturePlayback gesture = GesturePlayback.decode(id);
            return gesture != null && gesture.start(managedModel);
        }
        long animation = managedModel.animationLibrary().animation(id);
        if (animation == 0) return false;
        if (managedModel.entityState().gesture != null) managedModel.entityState().gesture.stop(managedModel);
        ModelInstance model = managedModel.modelInstance();
        managedModel.entityState().playCustomAnim = true;

        managedModel.entityState().invalidateStateLayers();
        model.setLayerLoop(0, true);
        model.transitionAnim(animation, 0, ACTION_TRANSITION_TIME);
        clearOverlayLayers(model);
        return true;
    }

    public static boolean startPresentationAction(ManagedModel managed, String token, java.nio.file.Path motion,
                                                    boolean loop, float elapsedFrames) {
        var state = managed.entityState();
        if (state.playStageAnim || state.scriptedAnimationPlaying) return false;
        GesturePlayback gesture = GesturePlayback.decode(token);
        if (gesture != null) {
            long custom = motion == null ? 0 : managed.animationLibrary().externalAnimation(motion);
            return gesture.start(managed, custom, elapsedFrames);
        }
        long animation = motion == null ? managed.animationLibrary().animationIfPresent(token)
                : managed.animationLibrary().externalAnimation(motion);
        if (animation == 0) return false;
        float end = com.shiroha.mmdskin.NativeFunc.GetInst().GetAnimMaxFrame(animation);
        if (!loop && elapsedFrames >= end) return true;
        ModelInstance model = managed.modelInstance();
        if (state.gesture != null) state.gesture.stop(managed);
        state.playCustomAnim = true;
        state.invalidateStateLayers();
        model.setLayerLoop(0, loop);
        model.transitionAnim(animation, 0, ACTION_TRANSITION_TIME);
        clearOverlayLayers(model);
        if (end > 0) com.shiroha.mmdskin.NativeFunc.GetInst().SeekLayer(model.modelHandle(), 0, elapsedFrames % end);
        return true;
    }

    public static void startStageAnimation(ManagedModel modelData, long animHandle) {
        if (modelData == null || modelData.modelInstance() == null || modelData.entityState() == null || animHandle == 0) return;

        ModelInstance model = modelData.modelInstance();
        setStageTimelineDriven(modelData, false);
        modelData.entityState().gesture = null;
        clearOverlayLayers(model);
        modelData.entityState().invalidateStateLayers();
        model.suspendPhysicsForStage();
        model.setLayerLoop(0, true);
        model.transitionAnim(animHandle, 0, STAGE_TRANSITION_TIME);
        modelData.entityState().playCustomAnim = true;
        modelData.entityState().playStageAnim = true;
    }

    /** A stage that seeks each frame owns layer zero's clock. Physics still uses real time. */
    public static void setStageTimelineDriven(ManagedModel model, boolean driven) {
        var state = model.entityState();
        if (state.stageTimelineDriven == driven) return;
        long handle = model.modelInstance().getModelHandle();
        if (handle != 0L) com.shiroha.mmdskin.NativeFunc.GetInst().SetLayerSpeed(handle, 0, driven ? 0f : 1f);
        state.stageTimelineDriven = driven;
    }

    public static void resetModelAnimationState(ManagedModel modelData) {
        resetModelAnimationState(null, modelData);
    }

    public static void resetModelAnimationState(Player player, ManagedModel modelData) {
        if (modelData == null || modelData.modelInstance() == null || modelData.entityState() == null) return;

        ModelInstance model = modelData.modelInstance();
        boolean wasOnStage = modelData.entityState().playStageAnim;
        if (wasOnStage) StageActorPlacement.release(modelData);
        setStageTimelineDriven(modelData, false);
        if (wasOnStage) model.suspendPhysicsForStageExit();
        modelData.entityState().gesture = null;
        modelData.entityState().playCustomAnim = false;
        modelData.entityState().playStageAnim = false;
        modelData.entityState().scriptedModelState = null;
        modelData.entityState().scriptedAnimationPlaying = false;
        clearOverlayLayers(model);
        modelData.entityState().invalidateStateLayers();

        if (player instanceof AbstractClientPlayer clientPlayer) {
            AnimationStateManager.updateAnimationState(clientPlayer, modelData);
        } else if (wasOnStage) {
            model.transitionAnim(0, 0, STAGE_TRANSITION_TIME);
        }
    }

    public static void suppressDefaultAnimationState(ManagedModel modelData) {
        if (modelData == null || modelData.modelInstance() == null || modelData.entityState() == null) return;

        ModelInstance model = modelData.modelInstance();
        if (modelData.entityState().playStageAnim) StageActorPlacement.release(modelData);
        setStageTimelineDriven(modelData, false);
        modelData.entityState().gesture = null;
        modelData.entityState().playCustomAnim = false;
        modelData.entityState().playStageAnim = false;
        modelData.entityState().scriptedModelState = null;
        modelData.entityState().scriptedAnimationPlaying = false;
        model.changeAnim(0, 0);
        clearOverlayLayers(model);
        model.resetPhysics();
        modelData.entityState().invalidateStateLayers();
    }

    private static void clearOverlayLayers(ModelInstance model) {
        model.setLocomotion(-1.0f, 1.0f);
        model.transitionAnim(0, 1, ACTION_TRANSITION_TIME);
        model.transitionAnim(0, 2, ACTION_TRANSITION_TIME);
        model.transitionAnim(0, 3, ACTION_TRANSITION_TIME);
        model.setFootTerrain(null);
    }

    public static void onDisconnect() {
        StageAnimSyncHelper.onDisconnect();
        PendingAnimSignalCache.onDisconnect();
    }
}
