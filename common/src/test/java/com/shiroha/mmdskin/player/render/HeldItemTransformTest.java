package com.shiroha.mmdskin.player.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeldItemTransformTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void bottomQuarterGripMapsToThePalmInEitherHand() {
        for (boolean left : new boolean[]{false, true}) {
            PoseStack pose = new PoseStack();
            float side = left ? -1f : 1f;
            ItemTransform vanillaDisplay = new ItemTransform(new Vector3f(0, -90 * side, 55 * side),
                    new Vector3f(0, 0.25f, 0.03125f), new Vector3f(0.85f));
            HeldItemTransform.applyDisplayFrame(pose, vanillaDisplay, left);
            vanillaDisplay.apply(left, pose);
            Matrix4f frame = pose.last().pose();
            Vector3f grip = frame.transformPosition(new Vector3f(0, -4.0f / 16, 0));
            assertTrue(grip.lengthSquared() < 1e-10f);
            assertEquals(0.85f * 0.85f * 0.85f, frame.determinant(), 1e-5f);
        }
    }

    @Test
    void bothHandsKeepTheItemEdgeFacingTheSameWay() {
        Matrix4f right = displayFrame(false);
        Matrix4f left = displayFrame(true);
        // The standard held-model edge points down and forward in the third-person display.
        Vector3f edge = new Vector3f(0, -0.174f, -0.985f);
        Vector3f rightEdge = right.transformDirection(edge, new Vector3f());
        Vector3f leftEdge = left.transformDirection(edge, new Vector3f());
        rightEdge.x = -rightEdge.x;
        assertTrue(rightEdge.equals(leftEdge, 1e-5f));
        assertTrue(leftEdge.z > 0.7f);
    }

    @Test
    void uprightBlockItemsTurnTowardThePlayerFrontForEitherWrist() {
        for (float wristYaw : new float[]{-90, 90}) {
            PoseStack pose = new PoseStack();
            pose.translate(4, 5, 6);
            pose.mulPose(Axis.YP.rotationDegrees(35));
            pose.scale(0.5f, 0.5f, 0.5f);
            Matrix4f modelPose = pose.last().pose();
            Matrix3f modelNormal = pose.last().normal();
            pose.pushPose();
            pose.translate(1, 2, 3);
            pose.mulPose(Axis.YP.rotationDegrees(wristYaw));
            pose.scale(2, 2, 2);
            Vector3f grip = pose.last().pose().getTranslation(new Vector3f());

            HeldItemTransform.applyBlockPitch(pose, new ItemStack(Items.FURNACE), modelPose);

            Vector3f modelForward = modelPose.transformDirection(0, 0, 1, new Vector3f()).normalize();
            Vector3f blockTop = pose.last().pose().transformDirection(0, 1, 0, new Vector3f()).normalize();
            assertTrue(modelForward.equals(blockTop, 1e-6f));
            assertEquals(grip, pose.last().pose().getTranslation(new Vector3f()));
            Matrix3f expectedNormal = new Matrix3f(modelNormal)
                    .rotate(Axis.XP.rotationDegrees(90)).rotate(Axis.YP.rotationDegrees(wristYaw));
            assertTrue(expectedNormal.equals(pose.last().normal(), 1e-6f));
        }
    }

    @Test
    void otherItemsKeepTheirOrientation() {
        PoseStack pose = new PoseStack();
        HeldItemTransform.applyBlockPitch(pose, new ItemStack(Items.STICK), new Matrix4f());

        assertEquals(new Matrix4f(), pose.last().pose());
    }

    private static Matrix4f displayFrame(boolean left) {
        PoseStack pose = new PoseStack();
        HeldItemTransform.applyDisplayFrame(pose, ItemTransform.NO_TRANSFORM, left);
        return pose.last().pose();
    }
}
