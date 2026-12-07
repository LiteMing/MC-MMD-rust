package com.shiroha.mmdskin.render.terrain;

import net.minecraft.world.entity.Pose;

/** Gives animation blends time to finish before the cloth solver sees the new collider pose. */
public final class PosePhysicsRecovery {
    public static final int RECOVERY_TICKS = 8;
    private Pose previous = Pose.STANDING;
    private long until = Long.MIN_VALUE;

    public boolean update(Pose current, long tick) {
        if (current != previous && (horizontal(current) || horizontal(previous))) {
            until = tick + RECOVERY_TICKS;
        }
        previous = current;
        return active(tick);
    }

    public boolean active(long tick) { return tick < until && until - tick <= RECOVERY_TICKS; }

    private static boolean horizontal(Pose pose) {
        return pose == Pose.SLEEPING || pose == Pose.SWIMMING;
    }
}
