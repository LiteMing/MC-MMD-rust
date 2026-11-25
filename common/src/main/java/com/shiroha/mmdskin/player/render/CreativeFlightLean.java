package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.render.scene.MutableRenderPose;
import net.minecraft.util.Mth;
import org.joml.Quaternionf;

/** Smooth bank and pitch for ordinary flight, sampled in game ticks. */
public final class CreativeFlightLean {
    private static final double MIN_SPEED = 0.015;
    private static final double FULL_LEAN_SPEED = 0.32;
    private static final float MAX_PITCH = 23f;
    private static final float MAX_BANK = 18f;

    private int lastTick = Integer.MIN_VALUE;
    private float previousPitch;
    private float previousBank;
    private float pitch;
    private float bank;

    void apply(MutableRenderPose pose, boolean flying, int tick, float tickDelta, double dx, double dz) {
        if (!flying && lastTick == Integer.MIN_VALUE) return;
        if (tick != lastTick) {
            previousPitch = pitch;
            previousBank = bank;
            update(flying, dx, dz, pose.bodyYaw);
            lastTick = tick;
        }
        float renderPitch = Mth.lerp(tickDelta, previousPitch, pitch);
        float renderBank = Mth.lerp(tickDelta, previousBank, bank);
        if (!flying && Math.abs(renderPitch) < 0.05f && Math.abs(renderBank) < 0.05f) {
            reset();
            return;
        }
        if (renderPitch == 0.0f && renderBank == 0.0f) return;
        pose.bodyPitch = renderPitch;
        pose.bodyRotation = new Quaternionf().rotationX(renderPitch * Mth.DEG_TO_RAD)
                .rotateZ(renderBank * Mth.DEG_TO_RAD);
    }

    private void update(boolean flying, double dx, double dz, float bodyYaw) {
        float targetPitch = 0f;
        float targetBank = 0f;
        double speedSquared = dx * dx + dz * dz;
        if (flying && speedSquared > MIN_SPEED * MIN_SPEED && speedSquared < 16.0) {
            double speed = Math.sqrt(speedSquared);
            double strength = Math.min(1.0, (speed - MIN_SPEED) / (FULL_LEAN_SPEED - MIN_SPEED)) / speed;
            float yaw = bodyYaw * Mth.DEG_TO_RAD;
            float sin = Mth.sin(yaw);
            float cos = Mth.cos(yaw);
            targetPitch = (float) ((dz * cos - dx * sin) * strength * MAX_PITCH);
            targetBank = (float) (-(dx * cos + dz * sin) * strength * MAX_BANK);
        }
        pitch = Mth.lerp(0.32f, pitch, targetPitch);
        bank = Mth.lerp(0.32f, bank, targetBank);
    }

    public void reset() {
        lastTick = Integer.MIN_VALUE;
        previousPitch = previousBank = pitch = bank = 0;
    }
}
