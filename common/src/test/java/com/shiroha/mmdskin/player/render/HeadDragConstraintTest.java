package com.shiroha.mmdskin.player.render;

import org.joml.Matrix4d;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeadDragConstraintTest {
    private static HeadDragConstraint constraint() {
        return HeadDragConstraint.fromTransforms(
                new Matrix4d().translation(0, 1, 0), new Matrix4d(), 1_000_000_000L);
    }

    @Test
    void clampsLargeHeadOffsetsToTwentyFiveDegrees() {
        var constraint = constraint();
        var offset = constraint.constrainLocalOffset(new Vector3d(8, 0, 0), 2_000_000_000L);

        assertEquals(Math.toRadians(25), constraint.angleFromRest(offset), 1e-8);
    }

    @Test
    void limitsHeadTurnRateAcrossCursorCrossings() {
        var constraint = constraint();
        var left = constraint.constrainLocalOffset(new Vector3d(-8, 0, 0), 1_016_666_667L);
        var right = constraint.constrainLocalOffset(new Vector3d(8, 0, 0), 1_033_333_334L);

        assertTrue(constraint.angleFromRest(left) < Math.toRadians(4));
        assertTrue(constraint.angleFromRest(right) < Math.toRadians(7));
        assertTrue(constraint.angleFromRest(right) - constraint.angleFromRest(left) < Math.toRadians(4));
    }
}
