package com.shiroha.mmdskin.compat;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.util.Mth;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;

/**
 * Optional public method on AbstractClientPlayer for third-person gliding:
 * {@code Quaternionf flightpose$getGlideRotation(Quaternionfc body, Quaternionfc glideBind)}.
 * A single provider owns the render sample and interpolation. The inputs are read-only unit
 * rotations for body yaw and the level-flight bind (+Z forward, +Y up). Apply the returned
 * correction once after yaw, keeping our pivot and translation. Missing or null uses native glide.
 */
public final class GlidePoseCompat {
    private static final MethodHandle ROTATION = findRotation();

    private GlidePoseCompat() {}

    public static Quaternionf rotation(AbstractClientPlayer player, float bodyYaw, float flyingPitch) {
        if (ROTATION == null) return null;
        Quaternionfc body = new Quaternionf().rotationY(-bodyYaw * Mth.DEG_TO_RAD);
        float offset = Float.isFinite(flyingPitch) ? flyingPitch : 0f;
        Quaternionfc bind = new Quaternionf().rotationX((90f + offset) * Mth.DEG_TO_RAD);
        try {
            Quaternionf result = (Quaternionf) ROTATION.invokeExact(player, body, bind);
            return result != null && Math.abs(result.lengthSquared() - 1f) < 1e-3f ? result : null;
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(failure instanceof LinkageError)) throw error;
            return null;
        }
    }

    private static MethodHandle findRotation() {
        try {
            return MethodHandles.publicLookup().findVirtual(AbstractClientPlayer.class, "flightpose$getGlideRotation",
                    MethodType.methodType(Quaternionf.class, Quaternionfc.class, Quaternionfc.class));
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }
}
