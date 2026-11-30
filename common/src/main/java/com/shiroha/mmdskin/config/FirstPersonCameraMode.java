package com.shiroha.mmdskin.config;

import java.util.Locale;

/**
 * 桌面第一人称视角对齐偏好。
 * - MODEL_CAMERA（默认）：平时镜头跟随模型动画眼睛骨骼（更有代入感，脚部自然贴地）；
 *   在游泳与鞘翅滑翔等大幅度身体旋转姿态下自动切换为以原版镜头为准并平移模型头部对齐镜头。
 * - VANILLA_CAMERA：始终以原版默认镜头为准，所有姿态均平移模型头部对齐镜头，避免动画导致镜头穿模方块。
 */
public enum FirstPersonCameraMode {
    MODEL_CAMERA("gui.mmdskin.mod_settings.first_person_camera_mode.model"),
    VANILLA_CAMERA("gui.mmdskin.mod_settings.first_person_camera_mode.vanilla");

    private final String translationKey;

    FirstPersonCameraMode(String translationKey) {
        this.translationKey = translationKey;
    }

    public String translationKey() {
        return translationKey;
    }

    public static FirstPersonCameraMode fromName(String value) {
        if (value == null || value.isBlank()) {
            return MODEL_CAMERA;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        for (FirstPersonCameraMode mode : values()) {
            if (mode.name().equals(normalized)) {
                return mode;
            }
        }
        return MODEL_CAMERA;
    }
}
