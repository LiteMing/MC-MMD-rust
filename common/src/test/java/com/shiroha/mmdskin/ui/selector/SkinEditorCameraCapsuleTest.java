package com.shiroha.mmdskin.ui.selector;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SkinEditorCameraCapsuleTest {

    @Test
    void cylinderAndHemisphereCapsMaintainExactRadiusAndFaceTheAnchor() {
        Vec3 bot = new Vec3(0, 0.5, 0);
        Vec3 top = new Vec3(0, 1.5, 0);
        Vec3 refU = new Vec3(1, 0, 0);
        double radius = 1.8;

        for (double s : new double[]{-0.35, -0.15, 0.0, 0.5, 1.0, 1.2, 1.35}) {
            for (double phi : new double[]{0.0, Math.PI * 0.5, Math.PI, -Math.PI * 0.5}) {
                var pose = SkinEditorCamera.evaluateCapsulePose(bot, top, refU, s, phi, radius);
                assertEquals(radius, pose.position().distanceTo(pose.anchor()), 1e-6,
                        "camera must stay on capsule shell of radius R at s=" + s);
                Vec3 lookDir = Vec3.directionFromRotation(pose.pitch(), pose.yaw());
                Vec3 expectedLook = pose.anchor().subtract(pose.position()).normalize();
                assertTrue(lookDir.dot(expectedLook) > 0.999,
                        "camera must face torso anchor at s=" + s + ", phi=" + phi);
            }
        }
    }

    @Test
    void positivePhiMovesCameraToScreenRightFacingSubject() {
        Vec3 bot = new Vec3(0, 0.5, 0);
        Vec3 top = new Vec3(0, 1.5, 0);
        Vec3 refU = new Vec3(1, 0, 0);
        // At phi = pi/2 with axis = +Y and u = +X -> v = axis x u = (0,1,0)x(1,0,0) = (0,0,-1).
        // Let's verify screen-right movement directly from camera's look x up vector!
        var p0 = SkinEditorCamera.evaluateCapsulePose(bot, top, refU, 0.5, 0.0, 2.0);
        var pRight = SkinEditorCamera.evaluateCapsulePose(bot, top, refU, 0.5, 0.1, 2.0);
        Vec3 look = p0.anchor().subtract(p0.position()).normalize();
        Vec3 screenRight = look.cross(new Vec3(0, 1, 0)).normalize();
        Vec3 step = pRight.position().subtract(p0.position()).normalize();
        assertTrue(step.dot(screenRight) > 0.95,
                "increasing phi (pressing D) must orbit camera to screen right, dot=" + step.dot(screenRight));
    }

    @Test
    void horizontalLyingTorsoRotatesCapsuleShellCleanlyWithoutGimbalFlip() {
        Vec3 bot = new Vec3(0, 0.3, 0);
        Vec3 top = new Vec3(0, 0.3, 1.1); // lying along +Z
        Vec3 refU = new Vec3(1, 0, 0);
        double radius = 1.5;

        var mid = SkinEditorCamera.evaluateCapsulePose(bot, top, refU, 0.5, 0.0, radius);
        var headCap = SkinEditorCamera.evaluateCapsulePose(bot, top, mid.nextRefU(), 1.35, 0.0, radius);
        assertEquals(radius, mid.position().distanceTo(mid.anchor()), 1e-6);
        assertEquals(radius, headCap.position().distanceTo(headCap.anchor()), 1e-6);
        assertTrue(headCap.position().z > mid.position().z + 0.5,
                "pressing W on a lying subject must glide along the horizontal torso toward the head");
    }
}
