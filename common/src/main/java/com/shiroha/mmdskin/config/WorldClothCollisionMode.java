package com.shiroha.mmdskin.config;

import java.util.Locale;

/**
 * 衣物与世界方块碰撞模式
 */
public enum WorldClothCollisionMode {
    OFF("gui.mmdskin.mod_settings.world_cloth_collision.off"),
    FAST("gui.mmdskin.mod_settings.world_cloth_collision.fast"),
    MESH_CLOTH("gui.mmdskin.mod_settings.world_cloth_collision.mesh_cloth");

    private final String translationKey;

    WorldClothCollisionMode(String translationKey) {
        this.translationKey = translationKey;
    }

    public String translationKey() {
        return translationKey;
    }

    public boolean isEnabled() {
        return this != OFF;
    }

    public boolean isMeshCloth() {
        return this == MESH_CLOTH;
    }

    public static WorldClothCollisionMode fromName(String raw) {
        return fromName(raw, false);
    }

    public static WorldClothCollisionMode fromName(String raw, boolean legacyEnabled) {
        if (raw == null || raw.isBlank()) {
            return legacyEnabled ? FAST : OFF;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (WorldClothCollisionMode value : values()) {
            if (value.name().equals(normalized)) {
                return value;
            }
        }
        return legacyEnabled ? FAST : OFF;
    }
}
