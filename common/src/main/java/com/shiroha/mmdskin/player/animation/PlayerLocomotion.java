package com.shiroha.mmdskin.player.animation;

import com.shiroha.mmdskin.player.runtime.EntityAnimState.State;

/** Tick-based locomotion inputs shared by local and replicated players. */
public final class PlayerLocomotion {
    private static final double TAKEOFF_SPEED = 0.20;
    private static final double LONG_FALL_HEIGHT = 1.5;
    private static final double STEP_GRACE_MAX_FALL = 1.25;
    private static final int STEP_GRACE_TICKS = 4;
    private static final double MOVE_START = 0.025;
    private static final double MOVE_STOP = 0.012;
    private int sampledTick = Integer.MIN_VALUE;
    private boolean moving;
    private boolean movingOrIntent;
    private boolean airborne;
    private boolean jumped;
    private boolean descending;
    private boolean longFall;
    private double peakY;
    private int departureTick;
    private double departureY;
    private boolean landing;
    private boolean heavyLanding;
    private int landingTick;
    private double currentFallDistance;

    public void sample(int tick, boolean onGround, double y, double previousY, double fallDistance,
                       double horizontalDistanceSquared, boolean hasInput) {
        if (sampledTick == tick) return;
        if ((long) tick - sampledTick > 4 || tick < sampledTick) reset();
        sampledTick = tick;
        currentFallDistance = fallDistance;

        double threshold = moving ? MOVE_STOP : MOVE_START;
        moving = horizontalDistanceSquared > threshold * threshold;
        movingOrIntent = moving || hasInput;
        if (onGround) {
            if (airborne) {
                heavyLanding = longFall || peakY - y >= LONG_FALL_HEIGHT;
                landing = heavyLanding || (jumped && !movingOrIntent);
                landingTick = tick;
                airborne = false;
            }
            return;
        }

        landing = false;
        if (!airborne) {
            airborne = true;
            jumped = y - previousY >= TAKEOFF_SPEED;
            descending = false;
            longFall = false;
            departureTick = tick;
            departureY = previousY;
            peakY = previousY;
        }
        peakY = Math.max(peakY, y);
        if (y - previousY < -0.025) descending = true;
        if (!descending && tick - departureTick <= 2 && y - departureY > 0.22) jumped = true;
        if (Math.max(peakY - y, fallDistance) >= LONG_FALL_HEIGHT) longFall = true;
    }

    public State airPose(boolean splitJump) {
        if (!airborne) return null;
        if (longFall || (jumped && descending && splitJump)) return State.Air;
        return jumped ? State.Jump : null;
    }

    public boolean shouldLand(boolean landAnimationActive) {
        if (!landing || (sampledTick != landingTick && !landAnimationActive)) return false;
        return !movingOrIntent || (heavyLanding && sampledTick - landingTick < 4);
    }

    public boolean shouldHoldGroundPose() {
        return airborne && !jumped && !longFall
                && sampledTick - departureTick <= STEP_GRACE_TICKS
                && currentFallDistance < STEP_GRACE_MAX_FALL;
    }

    public boolean isMoving() {
        return moving;
    }

    public void reset() {
        sampledTick = Integer.MIN_VALUE;
        moving = false;
        movingOrIntent = false;
        airborne = false;
        landing = false;
    }
}
