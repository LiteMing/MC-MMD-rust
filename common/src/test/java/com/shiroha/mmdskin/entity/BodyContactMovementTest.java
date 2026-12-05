package com.shiroha.mmdskin.entity;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BodyContactMovementTest {
    @Test
    void acceptedGroundedStepsIncludeWalkingAndDiagonalSteps() {
        assertTrue(BodyContactMovement.acceptedStep(true, false, false, 0.08, 0));
        assertTrue(BodyContactMovement.acceptedStep(true, false, false, 0.02, 0.02));
    }

    @Test
    void residualDriftPassengerMotionAndExternalImpulseDoNotCountAsWalking() {
        assertFalse(BodyContactMovement.acceptedStep(true, false, false, 0.005, 0.005));
        assertFalse(BodyContactMovement.acceptedStep(true, true, false, 0.15, 0.02));
        assertFalse(BodyContactMovement.acceptedStep(true, false, true, 0.15, 0.02));
        assertFalse(BodyContactMovement.acceptedStep(false, false, false, 0.15, 0.02));
    }
}
