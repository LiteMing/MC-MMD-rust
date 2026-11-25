package com.shiroha.mmdskin.player.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.shiroha.mmdskin.NativeFunc;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.TridentItem;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

final class HeldItemTransform {
    private enum Kind { BOW, CROSSBOW, SHIELD, TRIDENT, POLEARM, BLOCK, OTHER }

    private static final TagKey<Item> POLEARMS =
            TagKey.create(Registries.ITEM, new ResourceLocation("mmdskin", "polearms"));
    // ItemRenderer centers baked items by half a block. These pivots are in that centered space.
    private static final Vector3f BOW_GRIP = new Vector3f(-0.23f, 0.21f, 0);
    private static final Vector3f CROSSBOW_STOCK = new Vector3f(0.25f, -0.25f, 0);
    private static final Vector3f SHIELD_HANDLE = new Vector3f(-0.5f, -0.5f, -0.77f);
    private static final Vector3f TRIDENT_CARRY_GRIP = new Vector3f(-0.5f, -1.88f, -0.5f);
    private static final Vector3f TRIDENT_SHAFT = new Vector3f(-0.5f, -1.34f, -0.5f);

    private static final Quaternionf BOW_CARRY = spriteRotation(new Vector3f(1, 0, 0), new Vector3f(0, 0, -1));
    private static final Quaternionf CROSSBOW_CARRY_RIGHT = crossbowRotation(false, false);
    private static final Quaternionf CROSSBOW_CARRY_LEFT = crossbowRotation(true, false);
    private static final Quaternionf CROSSBOW_LOAD_RIGHT = crossbowRotation(false, true);
    private static final Quaternionf CROSSBOW_LOAD_LEFT = crossbowRotation(true, true);
    private static final Quaternionf SHIELD_CARRY = new Quaternionf().rotationX((float) -Math.PI / 2);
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

    private static Kind classify(ItemStack stack) {
        if (stack.getItem() instanceof ShieldItem) return Kind.SHIELD;
        if (stack.getItem() instanceof TridentItem) return Kind.TRIDENT;
        return switch (stack.getUseAnimation()) {
            case BOW -> Kind.BOW;
            case CROSSBOW -> Kind.CROSSBOW;
            case BLOCK -> Kind.SHIELD;
            case SPEAR -> Kind.POLEARM;
            default -> {
                if (stack.is(POLEARMS) || looksLikePolearm(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath())) {
                    yield Kind.POLEARM;
                }
                yield stack.getItem() instanceof BlockItem ? Kind.BLOCK : Kind.OTHER;
            }
        };
    }

    private static boolean looksLikePolearm(String path) {
        return hasName(path, "spear") || hasName(path, "polearm") || hasName(path, "pike")
                || hasName(path, "lance") || hasName(path, "halberd") || hasName(path, "glaive");
    }

    private static boolean hasName(String path, String name) {
        return path.equals(name) || path.startsWith(name + "_") || path.endsWith("_" + name)
                || path.contains("_" + name + "_");
    }

    static void apply(PoseStack pose, ItemStack item, BakedModel model, ItemDisplayContext context,
                      boolean left, boolean using, long avatar, Matrix4f grip, float lookYaw, float lookPitch) {
        if (item.is(Items.BOW) && !model.isCustomRenderer()) {
            recenter(pose, model, context, left, BOW_GRIP,
                    using ? bowAim(grip, lookYaw, lookPitch) : BOW_CARRY);
        } else if (item.is(Items.CROSSBOW) && !model.isCustomRenderer()) {
            Quaternionf orientation = using ? crossbowAim(avatar, left, grip)
                    : (left ? CROSSBOW_CARRY_LEFT : CROSSBOW_CARRY_RIGHT);
            recenter(pose, model, context, left, CROSSBOW_STOCK, orientation);
        } else if (item.is(Items.SHIELD) && model.isCustomRenderer()) {
            recenter(pose, model, context, left, SHIELD_HANDLE, using
                    ? relativeToPalm(grip, left ? SHIELD_BLOCK_LEFT : SHIELD_BLOCK_RIGHT) : SHIELD_CARRY);
        } else if (item.is(Items.TRIDENT) && model.isCustomRenderer()) {
            recenter(pose, model, context, left, using ? TRIDENT_SHAFT : TRIDENT_CARRY_GRIP,
                    using ? relativeToPalm(grip, TRIDENT_CHARGE) : TRIDENT_CARRY);
        } else {
            applyRelative(pose, classify(item), left, using);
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
        var vanilla = DISPLAY.last().pose();
        // Keep the resolved item, display scale, and rendering hooks. Correct the display origin to the grip.
        vanilla.getUnnormalizedRotation(DISPLAY_CORRECTION).normalize().conjugate().premul(orientation);
        if (!DISPLAY_CORRECTION.isFinite()) return;
        vanilla.transformPosition(pivot, PIVOT_OFFSET).rotate(DISPLAY_CORRECTION).negate();
        pose.translate(PIVOT_OFFSET.x, PIVOT_OFFSET.y, PIVOT_OFFSET.z);
        pose.mulPose(DISPLAY_CORRECTION);
    }

    private static void applyRelative(PoseStack pose, Kind kind, boolean left, boolean using) {
        float side = left ? -1 : 1;
        // Modded models keep their own third-person displays and receive a small palm-relative adjustment.
        switch (kind) {
            case BOW -> pose.mulPose(Axis.ZP.rotationDegrees(side * (using ? 0 : 20)));
            case CROSSBOW -> pose.mulPose(Axis.ZP.rotationDegrees(side * (using ? 0 : 15)));
            case SHIELD -> pose.mulPose(Axis.YP.rotationDegrees(side * (using ? 0 : -15)));
            case TRIDENT, POLEARM -> pose.mulPose(Axis.XP.rotationDegrees(using ? -35 : -12));
            case BLOCK -> pose.translate(0, -0.055, 0.04);
            case OTHER -> { }
        }
    }
}
