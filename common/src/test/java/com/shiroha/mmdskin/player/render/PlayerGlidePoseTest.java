package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.compat.BarrelRollCompat;
import com.shiroha.mmdskin.compat.GlidePoseCompat;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelRenderProperties;
import com.shiroha.mmdskin.player.runtime.EntityAnimState;
import java.util.Properties;
import net.minecraft.SharedConstants;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlayerGlidePoseTest {
    private AbstractClientPlayer player;
    private ManagedModel model;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void setUp() {
        player = mock(AbstractClientPlayer.class);
        player.yBodyRotO = 20f;
        player.yBodyRot = 40f;
        when(player.isAlive()).thenReturn(true);
        when(player.isFallFlying()).thenReturn(true);
        when(player.getFallFlyingTicks()).thenReturn(10);
        when(player.getViewVector(0.5f)).thenReturn(new Vec3(0, 0, 1));
        when(player.getDeltaMovementLerped(0.5f)).thenReturn(new Vec3(1, 0, 0));
        Properties properties = new Properties();
        properties.setProperty("flyingPitch", "12");
        properties.setProperty("flyingTrans", "1,2,3");
        model = mock(ManagedModel.class);
        when(model.entityState()).thenReturn(new EntityAnimState(4, null));
        when(model.renderProperties()).thenReturn(ModelRenderProperties.from(properties));
    }

    @Test
    void thirdPersonTakesOneCorrectionAndKeepsModelPlacement() {
        var correction = new Quaternionf().rotationZ(1.2f).rotateX(-0.3f);
        try (var provider = mockStatic(GlidePoseCompat.class)) {
            provider.when(() -> GlidePoseCompat.rotation(player, 30f, 12f)).thenReturn(correction);
            var pose = PlayerRenderHelper.calculateMutableRenderPose(player, model, 0.5f, true);
            assertEquals(correction, pose.rotation());
            assertEquals(30f, pose.bodyYaw);
            assertEquals(new Vector3f(1, 2, 3), pose.translation);
            verify(player, never()).getDeltaMovementLerped(anyFloat());
        }
    }

    @Test
    void firstPersonVrAndStageKeepNativeRotation() {
        try (var provider = mockStatic(GlidePoseCompat.class)) {
            var nativePose = PlayerRenderHelper.calculateMutableRenderPose(player, model, 0.5f, false);
            model.entityState().playStageAnim = true;
            var staged = PlayerRenderHelper.calculateMutableRenderPose(player, model, 0.5f, true);
            provider.verifyNoInteractions();
            assertEquals(102f, nativePose.bodyPitch);
            assertEquals(nativePose.rotation(), staged.rotation());
        }
    }

    @Test
    void noProviderPreservesVelocityAndBarrelRollBanking() {
        var pose = PlayerRenderHelper.calculateMutableRenderPose(player, model, 0.5f, true);
        var pitch = new Quaternionf().rotationX(102f * Mth.DEG_TO_RAD);
        assertTrue(pose.rotation().equals(new Quaternionf(pitch).rotateY(90f * Mth.DEG_TO_RAD), 1e-5f));
        try (var roll = mockStatic(BarrelRollCompat.class)) {
            roll.when(() -> BarrelRollCompat.roll(player, 0.5f)).thenReturn(-55f);
            var banked = PlayerRenderHelper.calculateMutableRenderPose(player, model, 0.5f, true);
            assertTrue(banked.rotation().equals(pitch.rotateY(-55f * Mth.DEG_TO_RAD), 1e-5f));
        }
    }
}
