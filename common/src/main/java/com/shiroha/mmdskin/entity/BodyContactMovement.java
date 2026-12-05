package com.shiroha.mmdskin.entity;

import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

/** Tracks accepted player steps and reads mob movement controls for body contact admission. */
public final class BodyContactMovement {
    private static final double STEP_MIN = 0.025;
    private static final int PLAYER_STEP_TICKS = 2;
    private static final Map<ServerPlayer, Integer> PLAYER_STEPS = new WeakHashMap<>();

    private BodyContactMovement() {}

    /** Vanilla calls checkMovementStatistics after applying an accepted position update. */
    public static void recordPlayerStep(ServerPlayer player, double dx, double dz) {
        boolean forcedMovement = player.hurtTime > 0 || player.hurtMarked || player.hasImpulse;
        if (acceptedStep(player.onGround(), player.isPassenger(), forcedMovement, dx, dz)) {
            PLAYER_STEPS.put(player, player.serverLevel().getServer().getTickCount());
        } else if (!player.onGround() || player.isPassenger() || forcedMovement) {
            PLAYER_STEPS.remove(player);
        }
    }

    static boolean acceptedStep(boolean grounded, boolean passenger, boolean knockedBack, double dx, double dz) {
        return grounded && !passenger && !knockedBack && moved(dx, dz);
    }

    public static boolean activelyWalking(LivingEntity target) {
        if (target.level().isClientSide || target.isPassenger() || target.hurtTime > 0 || target.hurtMarked) return false;
        if (target instanceof ServerPlayer player) {
            Integer lastStep = PLAYER_STEPS.get(player);
            return lastStep != null && player.onGround() && !player.hasImpulse
                    && player.serverLevel().getServer().getTickCount() - lastStep <= PLAYER_STEP_TICKS;
        }
        if (target instanceof Mob mob) {
            boolean input = Math.abs(mob.xxa) > 0.005 || Math.abs(mob.zza) > 0.005;
            boolean walking = moved(mob.getX() - mob.xOld, mob.getZ() - mob.zOld);
            LivingEntity rider = mob.getControllingPassenger();
            if (rider != null && walking && (Math.abs(rider.xxa) > 0.005 || Math.abs(rider.zza) > 0.005)) return true;
            return !mob.isNoAi() && (input || walking && mob.getMoveControl().hasWanted());
        }
        return false;
    }

    private static boolean moved(double dx, double dz) {
        return dx * dx + dz * dz >= STEP_MIN * STEP_MIN;
    }
}
