/* 文件职责：把本地玩家当前选择的模型绑定到舞台播放会话。 */
package com.shiroha.mmdskin.stage.client;

import com.shiroha.mmdskin.stage.domain.model.StageOrigin;

import com.shiroha.mmdskin.bridge.runtime.NativeScenePort;
import com.shiroha.mmdskin.bridge.runtime.NativeAnimationPort;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.stage.client.playback.port.PlayerStageAnimationPort;
import com.shiroha.mmdskin.stage.client.playback.port.StageLocalModelBindingPort;
import com.shiroha.mmdskin.ui.config.ModelSelectorConfig;

import java.util.Objects;
import java.util.Optional;

/** 文件职责：把本地玩家当前选择的模型绑定到舞台播放会话。 */
public final class DefaultStageLocalModelBindingPort implements StageLocalModelBindingPort, PlayerStageAnimationPort {
    private final NativeScenePort scenePort;
    private final NativeAnimationPort animationPort;
    private ManagedModel boundModel;

    public DefaultStageLocalModelBindingPort(NativeScenePort scenePort, NativeAnimationPort animationPort) {
        this.scenePort = Objects.requireNonNull(scenePort, "scenePort");
        this.animationPort = Objects.requireNonNull(animationPort, "animationPort");
    }

    @Override
    public StageLocalModelBinding bindLocalModel(long mergedAnim, StageOrigin origin) {
        var minecraft = StageClientContext.minecraft();
        if (minecraft.player == null) {
            return StageLocalModelBinding.empty();
        }

        String modelName = ModelSelectorConfig.getInstance().getSelectedModel();
        if (modelName == null || modelName.isEmpty()) {
            return StageLocalModelBinding.empty();
        }

        ManagedModel modelData = ClientRenderRuntime.get().modelRepository()
                .acquire(ModelRequestKey.player(minecraft.player, modelName));
        if (modelData == null) {
            return StageLocalModelBinding.empty();
        }

        long modelHandle = modelData.modelInstance().getModelHandle();
        MmdSkinRendererPlayerHelper.startStageAnimation(modelData, mergedAnim);
        StageActorPlacement.bind(minecraft.player.getUUID(), modelData, origin);
        boundModel = modelData;
        return new StageLocalModelBinding(modelHandle, modelName);
    }

    @Override
    public Optional<StageLocalModelBinding> rebindLocalModel(long mergedAnim, float currentFrame, StageOrigin origin) {
        var minecraft = StageClientContext.minecraft();
        if (minecraft.player == null) return Optional.of(StageLocalModelBinding.empty());

        String modelName = ModelSelectorConfig.getInstance().getSelectedModel();
        if (modelName == null || modelName.isEmpty()
                || modelName.equals(com.shiroha.mmdskin.config.UIConstants.DEFAULT_MODEL_NAME)) {
            restoreLocalModelState();
            return Optional.of(new StageLocalModelBinding(0L, modelName));
        }

        ManagedModel nextModel = ClientRenderRuntime.get().modelRepository()
                .acquire(ModelRequestKey.player(minecraft.player, modelName));
        if (nextModel == null) return Optional.empty();
        if (nextModel == boundModel) {
            return Optional.of(new StageLocalModelBinding(
                    nextModel.modelInstance().getModelHandle(), modelName));
        }

        restoreLocalModelState();
        MmdSkinRendererPlayerHelper.startStageAnimation(nextModel, mergedAnim);
        StageActorPlacement.bind(minecraft.player.getUUID(), nextModel, origin);
        long modelHandle = nextModel.modelInstance().getModelHandle();
        if (modelHandle != 0L) animationPort.seekLayer(modelHandle, 0, currentFrame);
        boundModel = nextModel;
        return Optional.of(new StageLocalModelBinding(modelHandle, modelName));
    }

    @Override
    public void prepareLocalModelForStage(long modelHandle) {
        if (modelHandle == 0L) {
            return;
        }
        scenePort.setAutoBlinkEnabled(modelHandle, false);
        scenePort.setEyeTrackingEnabled(modelHandle, false);
    }

    @Override
    public void restoreLocalModelState() {
        var minecraft = StageClientContext.minecraft();
        ManagedModel modelData = boundModel;
        boundModel = null;
        if (modelData != null) {
            long handle = modelData.modelInstance().getModelHandle();
            if (handle != 0L) {
                scenePort.setAutoBlinkEnabled(handle, true);
                scenePort.setEyeTrackingEnabled(handle, true);
            }
            MmdSkinRendererPlayerHelper.resetModelAnimationState(minecraft.player, modelData);
        }
    }
}
