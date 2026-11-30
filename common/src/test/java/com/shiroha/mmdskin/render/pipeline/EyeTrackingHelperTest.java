package com.shiroha.mmdskin.render.pipeline;

import com.shiroha.mmdskin.render.pipeline.EyeTrackingHelper.EyeAngles;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EyeTrackingHelperTest {

    private static final float DEFAULT_MAX = 0.1745f; // 10 deg

    @Test
    void headAndEyesTakeTheShortArcAcrossBothYawBoundaries() {
        for (int i = 0; i <= 10; i++) {
            float t = i / 10.0f;
            assertEquals(1 - 2 * t, HeadAngleHelper.relativeYaw(180, 179, -179, t), 0.0001f);
            assertEquals(-1 + 2 * t, HeadAngleHelper.relativeYaw(-180, -179, 179, t), 0.0001f);
        }
    }

    @Test
    void holdsStraightGazeWhenHeadAlreadyFacesViewer() {
        // Head turned +35 deg toward left (MC yaw = -35 deg), viewer stands directly along that ray at 2.5m
        float headYawRad = (float) Math.toRadians(-35.0);
        float dx = (float) (-Math.sin(headYawRad) * 2.5);
        float dz = (float) (Math.cos(headYawRad) * 2.5);

        EyeAngles result = EyeTrackingHelper.computeTargetGaze(
                dx, 0.0f, dz, headYawRad, 0.0f, DEFAULT_MAX, 0.0f, 0.0f);

        assertEquals(0.0f, result.yawRad(), 1e-4f);
        assertEquals(0.0f, result.pitchRad(), 1e-4f);
    }

    @Test
    void absorbsSmallFaceToFaceHeightOffsetInsideDeadzone() {
        // Standing 2.5m in front with 0.18m height difference (~4.1 deg) should stay crisp straight gaze
        EyeAngles result = EyeTrackingHelper.computeTargetGaze(
                0.0f, 0.18f, 2.5f, 0.0f, 0.0f, DEFAULT_MAX, 0.0f, 0.0f);

        assertEquals(0.0f, result.pitchRad(), 1e-4f);
        assertEquals(0.0f, result.yawRad(), 1e-4f);
    }

    @Test
    void returnsToStraightGazeWhenCameraIsBehindOrFarToTheSide() {
        // Behind the model (3rd-person back view)
        EyeAngles behind = EyeTrackingHelper.computeTargetGaze(
                0.3f, 0.1f, -3.0f, 0.0f, 0.0f, DEFAULT_MAX, 0.0f, 0.0f);
        assertEquals(0.0f, behind.yawRad(), 1e-4f);
        assertEquals(0.0f, behind.pitchRad(), 1e-4f);

        // 80 deg off to the side
        EyeAngles farSide = EyeTrackingHelper.computeTargetGaze(
                3.0f, 0.0f, 0.4f, 0.0f, 0.0f, DEFAULT_MAX, 0.0f, 0.0f);
        assertEquals(0.0f, farSide.yawRad(), 1e-4f);
    }

    @Test
    void tracksGentlyWithinFrontalConeWithTightVerticalClamp() {
        // Viewer ~22 deg to character's left (+X) and ~18 deg above (+Y)
        EyeAngles glance = EyeTrackingHelper.computeTargetGaze(
                1.0f, 0.8f, 2.5f, 0.0f, 0.0f, DEFAULT_MAX, 0.0f, 0.0f);

        assertTrue(glance.yawRad() > 0.02f && glance.yawRad() <= DEFAULT_MAX * 0.58f + 1e-4f,
                "Horizontal glance should be gentle and natural, got " + glance.yawRad());
        assertTrue(glance.pitchRad() < -0.005f && Math.abs(glance.pitchRad()) <= DEFAULT_MAX * 0.58f * 0.48f + 1e-4f,
                "Vertical glance should be compressed to avoid eye rolling, got " + glance.pitchRad());
    }

    @Test
    void subtractsHeadPitchSoLookingUpOrDownDoesNotDoubleRotateEyes() {
        // Viewer is 20 deg below, and NPC head is already pitched +20 deg down toward viewer
        float headPitchDown = (float) Math.toRadians(20.0);
        float dy = (float) (-Math.tan(headPitchDown) * 2.5);

        EyeAngles result = EyeTrackingHelper.computeTargetGaze(
                0.0f, dy, 2.5f, 0.0f, headPitchDown, DEFAULT_MAX, 0.0f, 0.0f);

        assertEquals(0.0f, result.pitchRad(), 1e-4f);
    }
}
