package com.shiroha.mmdskin.player.animation;

import com.shiroha.mmdskin.player.runtime.EntityAnimState.State;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PlayerLocomotionTest {
    @Test
    void halfBlockDropDoesNotPlayFallOrLanding() {
        var motion = new PlayerLocomotion();
        motion.sample(1, true, 64, 64, 0, 0, true);
        motion.sample(2, false, 63.9, 64, 0.1, 0, true);
        assertNull(motion.airPose(false));
        motion.sample(3, true, 63.5, 63.9, 0, 0, true);
        assertFalse(motion.shouldLand(false));
    }

    @Test
    void remoteStepDepartureHoldsGroundPoseForFourTicks() {
        var motion = new PlayerLocomotion();
        motion.sample(1, true, 64, 64, 0, 0, false);
        motion.sample(2, false, 63.9, 64, 0.1, 0, false);
        assertTrue(motion.shouldHoldGroundPose());
        motion.sample(3, false, 63.8, 63.9, 0.2, 0, false);
        motion.sample(4, false, 63.7, 63.8, 0.3, 0, false);
        motion.sample(5, false, 63.6, 63.7, 0.4, 0, false);
        assertTrue(motion.shouldHoldGroundPose());
        motion.sample(6, false, 63.5, 63.6, 0.5, 0, false);
        assertTrue(motion.shouldHoldGroundPose());
        motion.sample(7, false, 63.4, 63.5, 0.6, 0, false);
        assertFalse(motion.shouldHoldGroundPose());
        assertNull(motion.airPose(false));
    }

    @Test
    void standingHopCanPlayThroughTheApexAndLand() {
        var motion = new PlayerLocomotion();
        motion.sample(1, true, 64, 64, 0, 0, false);
        motion.sample(2, false, 64.42, 64, 0, 0, false);
        assertEquals(State.Jump, motion.airPose(false));
        motion.sample(3, false, 65, 64.42, 0, 0, false);
        motion.sample(4, false, 64.8, 65, 0.2, 0, false);
        assertEquals(State.Jump, motion.airPose(false));
        assertEquals(State.Air, motion.airPose(true));
        motion.sample(5, true, 64, 64.8, 0, 0, false);
        assertTrue(motion.shouldLand(false));
        motion.sample(6, true, 64, 64, 0, 0, false);
        assertTrue(motion.shouldLand(true));
        assertFalse(motion.shouldLand(false));
    }

    @Test
    void movingHopSkipsTheRecoveryButLongFallCanLandBriefly() {
        var motion = new PlayerLocomotion();
        motion.sample(1, false, 64.42, 64, 0, 0, true);
        motion.sample(2, true, 64, 64.42, 0, 0, true);
        assertFalse(motion.shouldLand(false));
        motion.sample(3, false, 63.2, 64, 0.8, 0, true);
        motion.sample(4, false, 62.4, 63.2, 1.6, 0, true);
        assertEquals(State.Air, motion.airPose(false));
        motion.sample(5, true, 62, 62.4, 0, 0, true);
        assertTrue(motion.shouldLand(false));
        motion.sample(9, true, 62, 62, 0, 0, true);
        assertFalse(motion.shouldLand(true));
    }

    @Test
    void detectsTakeoffFromInterpolatedRemoteSamples() {
        var motion = new PlayerLocomotion();
        motion.sample(1, true, 64.0, 64.0, 0, 0, false);
        motion.sample(2, false, 64.1, 64.0, 0, 0, false);
        motion.sample(3, false, 64.2, 64.1, 0, 0, false);
        assertNull(motion.airPose(false));
        motion.sample(4, false, 64.3, 64.2, 0, 0, false);
        assertEquals(State.Jump, motion.airPose(false));
    }

    @Test
    void pressingIntoAWallDoesNotStartAGait() {
        var motion = new PlayerLocomotion();
        motion.sample(1, true, 64, 64, 0, 0, true);
        assertFalse(motion.isMoving());
    }

    @Test
    void movementHasHysteresisAndSamplesOncePerTick() {
        var motion = new PlayerLocomotion();
        motion.sample(1, true, 0, 0, 0, 0.02 * 0.02, false);
        assertFalse(motion.isMoving());
        motion.sample(1, true, 0, 0, 0, 1, false);
        assertFalse(motion.isMoving());
        motion.sample(2, true, 0, 0, 0, 0.03 * 0.03, false);
        assertTrue(motion.isMoving());
        motion.sample(3, true, 0, 0, 0, 0.02 * 0.02, false);
        assertTrue(motion.isMoving());
        motion.sample(4, true, 0, 0, 0, 0.01 * 0.01, false);
        assertFalse(motion.isMoving());
    }
}
