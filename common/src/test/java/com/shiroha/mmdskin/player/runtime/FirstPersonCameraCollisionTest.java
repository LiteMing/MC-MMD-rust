package com.shiroha.mmdskin.player.runtime;

import com.shiroha.mmdskin.render.scene.MutableRenderPose;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FirstPersonCameraCollisionTest {
    @Test
    void crouchedEyeStopsShortOfWallEvenWhenDesiredEyeIsBeyondIt() {
        Vec3 anchor = new Vec3(0.5, 1.27, 0.7);
        Vec3 desired = new Vec3(0.5, 1.35, 2.1);
        var wall = Shapes.box(0, 1, 1, 1, 2, 2);

        Vec3 result = FirstPersonCameraCollision.limit(anchor, desired, List.of(wall));

        assertEquals(0.849, result.z, 0.002);
        assertTrue(result.y > anchor.y);
    }

    @Test
    void actualBlockShapeLeavesRoomAboveSlabAndProtectsNearPlaneAtCorner() {
        var slab = Shapes.box(0, 0, 1, 1, 0.5, 2);
        Vec3 anchor = new Vec3(0.5, 1.27, 0.7);
        Vec3 desired = new Vec3(0.5, 1.35, 1.2);
        assertEquals(desired, FirstPersonCameraCollision.limit(anchor, desired, List.of(slab)));

        var wall = Shapes.box(0, 1, 1, 1, 2, 2);
        Vec3 beside = new Vec3(-0.1, 1.27, 0.7);
        Vec3 past = new Vec3(-0.1, 1.27, 1.2);
        assertTrue(FirstPersonCameraCollision.limit(beside, past, List.of(wall)).z < 1.0);
    }

    @Test
    void anEyeAlreadyCloseToAWallCanRetreatWithoutGettingCloser() {
        var wall = Shapes.box(0, 1, 1, 1, 2, 2);
        Vec3 anchor = new Vec3(0.5, 1.27, 0.97);
        Vec3 away = anchor.add(0, 0, -0.3);
        assertEquals(away, FirstPersonCameraCollision.limit(anchor, away, List.of(wall)));
        assertEquals(anchor.z, FirstPersonCameraCollision.limit(anchor, anchor.add(0, 0, 0.3), List.of(wall)).z, 1e-6);
    }

    @Test
    void correctionRoundTripsThroughTheModelRenderTransform() {
        MutableRenderPose pose = new MutableRenderPose();
        pose.bodyYaw = 57;
        pose.glideRotation = new Quaternionf().rotationXYZ(0.4f, -0.1f, 0.15f);
        pose.translation.set(1, 2, 3);
        Vec3 correction = new Vec3(0.14, -0.08, -0.26);
        Vector3f result = FirstPersonManager.modelSpaceDirection(correction, pose, 0.12f, 1.4f);
        Vec3 old = FirstPersonManager.transformEyePositionToWorldOffset(new float[]{1, 15, 2}, 0.12f, 1.4f,
                pose.translation, pose.bodyPitch, pose.rotation(), pose.bodyYaw);
        Vec3 moved = FirstPersonManager.transformEyePositionToWorldOffset(new float[]{1 + result.x, 15 + result.y, 2 + result.z},
                0.12f, 1.4f, pose.translation, pose.bodyPitch, pose.rotation(), pose.bodyYaw);
        assertTrue(moved.subtract(old).distanceTo(correction) < 1e-6);
    }
}
