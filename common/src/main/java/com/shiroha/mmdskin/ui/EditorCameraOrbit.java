package com.shiroha.mmdskin.ui;

import net.minecraft.util.Mth;

/** Shared orbit and wheel response for model editors. */
public final class EditorCameraOrbit {
    private float yaw;
    private float pitch;

    public float yaw() { return yaw; }
    public float pitch() { return pitch; }

    public void setAngles(float yaw, float pitch) {
        this.yaw = Mth.wrapDegrees(yaw);
        this.pitch = Mth.clamp(pitch, -89f, 89f);
    }

    public void drag(double dx, double dy) {
        setAngles(yaw + (float) dx * 0.55f, pitch - (float) dy * 0.55f);
    }

    public static double zoomDistance(double distance, double wheel, double min, double max) {
        return Mth.clamp(distance * Math.exp(-0.18 * wheel), min, max);
    }
}
