package com.shiroha.mmdskin.player.render;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.block.model.ItemTransform;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeldItemTransformTest {
    @Test
    void displayGripMapsToThePalmInEitherHand() {
        for (boolean left : new boolean[]{false, true}) {
            PoseStack pose = new PoseStack();
            float side = left ? -1f : 1f;
            ItemTransform vanillaDisplay = new ItemTransform(new Vector3f(0, -90 * side, 55 * side),
                    new Vector3f(0, 0.25f, 0.03125f), new Vector3f(0.85f));
            HeldItemTransform.applyDisplayFrame(pose, vanillaDisplay, left);
            vanillaDisplay.apply(left, pose);
            Matrix4f frame = pose.last().pose();
            Vector3f grip = frame.transformPosition(new Vector3f(-4.5f / 16, -4.5f / 16, 0));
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

    private static Matrix4f displayFrame(boolean left) {
        PoseStack pose = new PoseStack();
        HeldItemTransform.applyDisplayFrame(pose, ItemTransform.NO_TRANSFORM, left);
        return pose.last().pose();
    }
}
