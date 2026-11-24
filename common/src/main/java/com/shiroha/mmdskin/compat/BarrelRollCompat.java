package com.shiroha.mmdskin.compat;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.world.entity.player.Player;
import org.apache.logging.log4j.LogManager;

/** Optional read-only access to DABR's interpolated entity roll, including remote players. */
public final class BarrelRollCompat {
    private static final MethodHandle ROLL = findRoll();

    private BarrelRollCompat() {}

    public static float roll(Player player, float partialTick) {
        if (ROLL == null) return Float.NaN;
        try {
            return (float) ROLL.invokeExact(player, partialTick);
        } catch (Throwable error) {
            return Float.NaN;
        }
    }

    private static MethodHandle findRoll() {
        try {
            Class<?> api = Class.forName("nl.enjarai.doabarrelroll.api.RollEntity");
            var lookup = MethodHandles.publicLookup();
            var active = lookup.findVirtual(api, "doABarrelRoll$isRolling", MethodType.methodType(boolean.class))
                    .asType(MethodType.methodType(boolean.class, Player.class));
            var angle = lookup.findVirtual(api, "doABarrelRoll$getRoll", MethodType.methodType(float.class, float.class))
                    .asType(MethodType.methodType(float.class, Player.class, float.class));
            var supported = MethodHandles.insertArguments(lookup.findVirtual(Class.class, "isInstance",
                    MethodType.methodType(boolean.class, Object.class)), 0, api)
                    .asType(MethodType.methodType(boolean.class, Player.class));
            var noRoll = MethodHandles.dropArguments(MethodHandles.constant(float.class, Float.NaN), 0, Player.class, float.class);
            return MethodHandles.guardWithTest(supported, MethodHandles.guardWithTest(active, angle, noRoll), noRoll);
        } catch (ClassNotFoundException ignored) {
            return null;
        } catch (ReflectiveOperationException | LinkageError error) {
            LogManager.getLogger().warn("Could not initialize Do a Barrel Roll integration", error);
            return null;
        }
    }
}
