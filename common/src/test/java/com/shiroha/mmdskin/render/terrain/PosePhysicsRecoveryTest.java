package com.shiroha.mmdskin.render.terrain;

import net.minecraft.world.entity.Pose;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PosePhysicsRecoveryTest {
    @Test
    void sleepAndWakeEachGetARecoveryWindow() {
        var recovery = new PosePhysicsRecovery();
        assertFalse(recovery.update(Pose.CROUCHING, 100));
        assertTrue(recovery.update(Pose.SLEEPING, 101));
        assertTrue(recovery.update(Pose.SLEEPING, 108));
        assertFalse(recovery.update(Pose.SLEEPING, 109));
        assertTrue(recovery.update(Pose.STANDING, 130));
        assertTrue(recovery.active(137));
        assertFalse(recovery.active(138));
    }

    @Test
    void aSecondHorizontalPoseChangeExtendsRecovery() {
        var recovery = new PosePhysicsRecovery();
        assertTrue(recovery.update(Pose.SWIMMING, 100));
        assertTrue(recovery.update(Pose.SLEEPING, 106));
        assertTrue(recovery.active(113));
        assertFalse(recovery.active(114));
    }
}
