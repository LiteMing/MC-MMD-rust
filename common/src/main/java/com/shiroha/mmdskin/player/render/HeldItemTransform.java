package com.shiroha.mmdskin.player.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.shiroha.mmdskin.NativeFunc;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.util.Mth;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;

final class HeldItemTransform {
    // ItemRenderer centers baked items by half a block. These pivots are in that centered space.
    private static final Vector3f BOW_GRIP = new Vector3f(-0.23f, 0.21f, 0);
    private static final Vector3f CROSSBOW_STOCK = new Vector3f(0.25f, -0.25f, 0);
    private static final Vector3f SHIELD_HANDLE = new Vector3f(-0.5f, -0.5f, -0.77f);
    private static final Vector3f TRIDENT_CARRY_GRIP = new Vector3f(-0.5f, -1.88f, -0.5f);
    private static final Vector3f TRIDENT_SHAFT = new Vector3f(-0.5f, -1.34f, -0.5f);

    private static final Vector3f HAND_GRIP_PIVOT = new Vector3f(0, -4.0f / 16f, 0);
    private static final Quaternionf DISPLAY_RIGHT = displayToPalm(1);
    private static final Quaternionf DISPLAY_LEFT = displayToPalm(-1);

    private static final Quaternionf BOW_CARRY = spriteRotation(new Vector3f(1, 0, 0), new Vector3f(0, 0, -1));
    private static final Quaternionf CROSSBOW_CARRY_RIGHT = crossbowRotation(false, false);
    private static final Quaternionf CROSSBOW_CARRY_LEFT = crossbowRotation(true, false);
    private static final Quaternionf CROSSBOW_LOAD_RIGHT = crossbowRotation(false, true);
    private static final Quaternionf CROSSBOW_LOAD_LEFT = crossbowRotation(true, true);
    private static final Quaternionf SHIELD_CARRY = new Quaternionf().rotationX((float) -Math.PI / 2);
    private static final Quaternionf SHIELD_REST_RIGHT = Axis.YP.rotationDegrees(-21).rotateZ(0.12f);
    private static final Quaternionf SHIELD_REST_LEFT = Axis.YP.rotationDegrees(21).rotateZ(-0.12f);
    private static final Quaternionf SHIELD_BLOCK_RIGHT = Axis.YP.rotationDegrees(-14);
    private static final Quaternionf SHIELD_BLOCK_LEFT = Axis.YP.rotationDegrees(14);
    private static final Quaternionf TRIDENT_CARRY = Axis.XP.rotationDegrees(-37);
    private static final Quaternionf TRIDENT_CHARGE = Axis.XP.rotationDegrees(90);

    // All callers run on the render thread.
    private static final PoseStack DISPLAY = new PoseStack();
    private static final Quaternionf DISPLAY_CORRECTION = new Quaternionf();
    private static final Vector3f PIVOT_OFFSET = new Vector3f();
    private static final float[] OTHER_HAND = new float[16];
    private static final Vector3f SHOT = new Vector3f();
    private static final Vector3f LIMBS = new Vector3f();
    private static final Matrix3f AIM_BASIS = new Matrix3f();
    private static final Quaternionf TWO_HAND_AIM = new Quaternionf();
    private static final Quaternionf PALM_ROTATION = new Quaternionf();

    private HeldItemTransform() {}

    static void applyBlockPitch(PoseStack pose, ItemStack item, Matrix4fc modelPose) {
        if (item.getItem() instanceof BlockItem) {
            // Express the model's lateral axis in hand space so the pitch keeps the grip in place.
            Vector3f pitchAxis = modelPose.transformDirection(1, 0, 0, new Vector3f());
            pose.last().pose().get3x3(new Matrix3f()).invert().transform(pitchAxis).normalize();
            if (pitchAxis.isFinite()) pose.mulPose(Axis.of(pitchAxis).rotationDegrees(90));
        }
    }

    static void apply(PoseStack pose, ItemStack item, BakedModel model, ItemDisplayContext context,
                      boolean left, boolean using, long avatar, Matrix4f grip, float lookYaw, float lookPitch, boolean shieldGuard) {
        if (item.is(Items.BOW) && !model.isCustomRenderer()) {
            recenter(pose, model, context, left, BOW_GRIP,
                    using ? bowAim(grip, lookYaw, lookPitch) : BOW_CARRY);
        } else if (item.is(Items.CROSSBOW) && !model.isCustomRenderer()) {
            Quaternionf orientation = using ? crossbowAim(avatar, left, grip)
                    : (left ? CROSSBOW_CARRY_LEFT : CROSSBOW_CARRY_RIGHT);
            recenter(pose, model, context, left, CROSSBOW_STOCK, orientation);
        } else if (item.is(Items.SHIELD) && model.isCustomRenderer()) {
            Quaternionf orientation = SHIELD_CARRY;
            if (using) orientation = relativeToPalm(grip, left ? SHIELD_BLOCK_LEFT : SHIELD_BLOCK_RIGHT);
            else if (shieldGuard) orientation = relativeToPalm(grip, left ? SHIELD_REST_LEFT : SHIELD_REST_RIGHT);
            recenter(pose, model, context, left, SHIELD_HANDLE, orientation);
        } else if (shieldGuard && !using) {
            // Keep a modded shield's authored display pivot.
            pose.mulPose(left ? SHIELD_REST_LEFT : SHIELD_REST_RIGHT);
            pose.mulPose(left ? DISPLAY_LEFT : DISPLAY_RIGHT);
        } else if (item.is(Items.TRIDENT) && model.isCustomRenderer()) {
            recenter(pose, model, context, left, using ? TRIDENT_SHAFT : TRIDENT_CARRY_GRIP,
                    using ? relativeToPalm(grip, TRIDENT_CHARGE) : TRIDENT_CARRY);
        } else {
            applyDisplayFrame(pose, model, context, left);
        }
    }

    private static Quaternionf relativeToPalm(Matrix4f grip, Quaternionf modelRotation) {
        // The hand keeps the pivot. The active stance sets the facing relative to the avatar.
        return grip.getUnnormalizedRotation(PALM_ROTATION).normalize().conjugate().mul(modelRotation);
    }

    private static Quaternionf bowAim(Matrix4f grip, float lookYaw, float lookPitch) {
        // The draw hand may move behind or across the bow. Use the actual aim for the arrow's point.
        float yaw = -Mth.clamp(Mth.wrapDegrees(lookYaw), -65f, 65f) * Mth.DEG_TO_RAD;
        float pitch = Mth.clamp(lookPitch, -80f, 80f) * Mth.DEG_TO_RAD;
        SHOT.set(Mth.sin(yaw) * Mth.cos(pitch), -Mth.sin(pitch), Mth.cos(yaw) * Mth.cos(pitch));
        LIMBS.set(Mth.sin(yaw) * Mth.sin(pitch), Mth.cos(pitch), Mth.cos(yaw) * Mth.sin(pitch));
        return aimRelativeToPalm(grip);
    }

    private static Quaternionf crossbowAim(long avatar, boolean left, Matrix4f grip) {
        Quaternionf fallback = left ? CROSSBOW_LOAD_LEFT : CROSSBOW_LOAD_RIGHT;
        if (!NativeFunc.GetInst().GetItemGripTransform(avatar, !left, OTHER_HAND)) return fallback;

        // The crossbow points from its stock toward the support hand.
        SHOT.set(OTHER_HAND[12] - grip.m30(), OTHER_HAND[13] - grip.m31(), OTHER_HAND[14] - grip.m32());
        float horizontal = (float) Math.sqrt(SHOT.x * SHOT.x + SHOT.z * SHOT.z);
        if (horizontal < 0.2f) return fallback;
        SHOT.y = Mth.clamp(SHOT.y, -horizontal, horizontal);
        SHOT.normalize();
        LIMBS.set(SHOT.z, 0, -SHOT.x).normalize();
        return aimRelativeToPalm(grip);
    }

    private static Quaternionf aimRelativeToPalm(Matrix4f grip) {
        grip.get3x3(AIM_BASIS).transpose();
        AIM_BASIS.transform(SHOT);
        AIM_BASIS.transform(LIMBS);
        return spriteRotation(SHOT, LIMBS, TWO_HAND_AIM, AIM_BASIS);
    }

    private static Quaternionf crossbowRotation(boolean left, boolean using) {
        float side = left ? -1 : 1;
        return spriteRotation(new Vector3f(0.66f * side, 0.75f, using ? 0 : 0.62f),
                new Vector3f(0.75f, -0.66f * side, 0));
    }

    private static Quaternionf spriteRotation(Vector3f forward, Vector3f limbs) {
        return spriteRotation(forward.normalize(), limbs.normalize(), new Quaternionf(), new Matrix3f());
    }

    private static Quaternionf spriteRotation(Vector3f forward, Vector3f limbs, Quaternionf rotation, Matrix3f basis) {
        // In the item texture, the shot points up-left and the limbs run up-right.
        float diagonal = 0.70710677f;
        basis.setColumn(0, (limbs.x - forward.x) * diagonal, (limbs.y - forward.y) * diagonal,
                (limbs.z - forward.z) * diagonal);
        basis.setColumn(1, (limbs.x + forward.x) * diagonal, (limbs.y + forward.y) * diagonal,
                (limbs.z + forward.z) * diagonal);
        basis.setColumn(2, limbs.cross(forward));
        return rotation.setFromNormalized(basis).normalize();
    }

    private static void recenter(PoseStack pose, BakedModel model, ItemDisplayContext context, boolean left,
                                 Vector3f pivot, Quaternionf orientation) {
        DISPLAY.setIdentity();
        model.getTransforms().getTransform(context).apply(left, DISPLAY);
        recenter(pose, DISPLAY.last().pose(), pivot, orientation);
    }

    private static void applyDisplayFrame(PoseStack pose, BakedModel model, ItemDisplayContext context, boolean left) {
        applyDisplayFrame(pose, model.getTransforms().getTransform(context), left);
    }

    static void applyDisplayFrame(PoseStack pose, ItemTransform transform, boolean left) {
        DISPLAY.setIdentity();
        transform.apply(left, DISPLAY);
        DISPLAY.last().pose().transformPosition(HAND_GRIP_PIVOT, PIVOT_OFFSET);
        var frame = left ? DISPLAY_LEFT : DISPLAY_RIGHT;
        PIVOT_OFFSET.rotate(frame).negate();
        pose.translate(PIVOT_OFFSET.x, PIVOT_OFFSET.y, PIVOT_OFFSET.z);
        pose.mulPose(frame);
    }

    private static void recenter(PoseStack pose, Matrix4f vanilla, Vector3f pivot, Quaternionf orientation) {
        // Keep the resolved item, display scale, and rendering hooks. Correct the display origin to the grip.
        vanilla.getUnnormalizedRotation(DISPLAY_CORRECTION).normalize().conjugate().premul(orientation);
        if (!DISPLAY_CORRECTION.isFinite()) return;
        vanilla.transformPosition(pivot, PIVOT_OFFSET).rotate(DISPLAY_CORRECTION).negate();
        pose.translate(PIVOT_OFFSET.x, PIVOT_OFFSET.y, PIVOT_OFFSET.z);
        pose.mulPose(DISPLAY_CORRECTION);
    }

    private static Quaternionf displayToPalm(int hand) {
        // +Y is up the held model and -Z is the forward edge. Both frames are proper rotations.
        // The item renderer applies the model's own handed display after this change of basis.
        Vector3f up = new Vector3f(hand * 0.46f, 0.68f, -0.57f).normalize();
        Vector3f back = new Vector3f(0, 0, -1).fma(up.z, up).normalize();
        return new Quaternionf().setFromNormalized(new Matrix3f()
                .setColumn(0, up.cross(back, new Vector3f())).setColumn(1, up).setColumn(2, back))
                .rotateX(10f * Mth.DEG_TO_RAD).normalize();
    }
}
