package com.shiroha.mmdskin.config;

public enum BreastPhysicsMode {
    LIGHTWEIGHT(0, "gui.mmdskin.mod_settings.breast_physics_mode.lightweight"),
    MMD_EXTENDED(1, "gui.mmdskin.mod_settings.breast_physics_mode.mmd_extended");

    private final int nativeValue;
    private final String translationKey;

    BreastPhysicsMode(int nativeValue, String translationKey) {
        this.nativeValue = nativeValue;
        this.translationKey = translationKey;
    }

    public int nativeValue() {
        return nativeValue;
    }

    public String translationKey() {
        return translationKey;
    }
}
