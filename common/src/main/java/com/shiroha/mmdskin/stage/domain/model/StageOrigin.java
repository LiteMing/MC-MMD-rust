package com.shiroha.mmdskin.stage.domain.model;

/** Feet of the host at the start of playback, in Minecraft world coordinates. */
public record StageOrigin(double x, double y, double z) {
    public static final float YAW = 0f;

    public StageOrigin {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("Invalid stage origin");
        }
    }
}
