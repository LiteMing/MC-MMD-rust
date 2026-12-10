package com.shiroha.mmdskin.config;

import com.shiroha.mmdskin.player.render.ThirdPersonCamera;

/**
 * 渲染相关配置子接口
 */

public interface IRenderConfig {
    boolean isOpenGLLightingEnabled();
    int getModelPoolMaxCount();
    boolean isMMDShaderEnabled();

    default boolean isGpuSkinningEnabled() { return false; }

    default boolean isGpuMorphEnabled() { return false; }

    default int getMaxBones() { return 2048; }

    default boolean isPerformanceProfilingEnabled() { return false; }

    default int getPerformanceLogIntervalSeconds() { return 5; }

    default int getMaxVisibleModelsPerFrame() { return 10; }

    default float getAnimationLodMediumDistance() { return 24.0f; }

    default float getAnimationLodFarDistance() { return 48.0f; }

    default int getAnimationLodMediumUpdateInterval() { return 2; }

    default int getAnimationLodFarUpdateInterval() { return 4; }

    default boolean isFirstPersonModelEnabled() { return false; }

    default FirstPersonCameraMode getFirstPersonCameraMode() { return FirstPersonCameraMode.MODEL_CAMERA; }

    default ThirdPersonCamera.Settings getThirdPersonCameraSettings() {
        return new ThirdPersonCamera.Settings(4f, 0f, 0f);
    }

    default float getFirstPersonCameraForwardOffset() { return 0.0f; }

    default float getFirstPersonCameraVerticalOffset() { return 0.0f; }

    default boolean isDebugHudEnabled() { return false; }

    default int getTextureCacheBudgetMB() { return 256; }

    /** Longest edge a model texture keeps on the GPU; larger ones are box-downscaled on load. 0 = no limit. */
    default int getMaxTextureSize() { return 2048; }

    /** Let the driver store large model textures as S3TC (DXT1/DXT5), about a quarter of RGBA8. */
    default boolean isTextureCompressionEnabled() { return false; }
}
