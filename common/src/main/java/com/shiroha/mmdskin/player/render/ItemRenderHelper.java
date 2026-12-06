/* 文件职责：根据手部矩阵驱动双手物品的渲染姿态。 */
package com.shiroha.mmdskin.player.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.bridge.runtime.NativeMatrixPort;
import com.shiroha.mmdskin.config.ModelConfigData;
import com.shiroha.mmdskin.config.ModelConfigData.HandMount;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.player.animation.AnimationStateManager;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 文件职责：根据手部矩阵驱动双手物品的渲染姿态。 */
public class ItemRenderHelper {
    public interface ExternalItemRenderer {
        boolean renderItems(AbstractClientPlayer player, ManagedModel model,
                            PoseStack matrixStack, MultiBufferSource vertexConsumers,
                            int packedLight, float tickDelta, float modelScale, float heldItemScale);
    }

    private static final ExternalItemRenderer NOOP_EXTERNAL_ITEM_RENDERER = (player, model, matrixStack,
                                                                             vertexConsumers, packedLight,
                                                                             tickDelta, modelScale,
                                                                             heldItemScale) -> false;

    private static final float DEG_TO_RAD = (float) Math.PI / 180F;
    private static final float[] GRIP_MATRIX = new float[16];
    private static final NativeMatrixPort NOOP_MATRIX_PORT = new NativeMatrixPort() {
        @Override
        public long createMatrix() {
            return 0L;
        }

        @Override
        public void deleteMatrix(long matrixHandle) {
        }

        @Override
        public void populateHandMatrix(long modelHandle, long handMatrixHandle, boolean mainHand) {
        }

        @Override
        public boolean copyMatrixToBuffer(long matrixHandle, ByteBuffer targetBuffer) {
            return false;
        }
    };

    private static volatile NativeMatrixPort matrixPort = NOOP_MATRIX_PORT;
    private static volatile ExternalItemRenderer externalItemRenderer = NOOP_EXTERNAL_ITEM_RENDERER;

    public static void configureRuntimeCollaborators(NativeMatrixPort matrixPort) {
        ItemRenderHelper.matrixPort = matrixPort != null ? matrixPort : NOOP_MATRIX_PORT;
    }

    public static void setExternalItemRenderer(ExternalItemRenderer renderer) {
        externalItemRenderer = renderer != null ? renderer : NOOP_EXTERNAL_ITEM_RENDERER;
    }

    public static void renderItems(AbstractClientPlayer player, ManagedModel model,
                                   PoseStack matrixStack, MultiBufferSource vertexConsumers,
                                   int packedLight, ModelConfigData config, float tickDelta, float modelScale) {
        if (externalItemRenderer.renderItems(player, model, matrixStack, vertexConsumers,
                packedLight, tickDelta, modelScale, config.heldItemScale)) {
            return;
        }

        renderHandItem(
                player,
                model,
                matrixStack,
                vertexConsumers,
                packedLight,
                InteractionHand.MAIN_HAND,
                config, tickDelta);
        renderHandItem(
                player,
                model,
                matrixStack,
                vertexConsumers,
                packedLight,
                InteractionHand.OFF_HAND,
                config, tickDelta);
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            if (slot != EquipmentSlot.HEAD || !FirstPersonManager.isLocalFirstPersonView()
                    || player != Minecraft.getInstance().player || InventoryRenderHelper.isRenderingPreview()) {
                EquipmentAttachments.render(player, model, slot, matrixStack, packedLight, tickDelta);
            }
        }
    }

    private static final EquipmentSlot[] ARMOR_SLOTS = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    public static boolean applyMmdHandMatrix(ManagedModel model, PoseStack matrixStack, InteractionHand hand) {
        matrixStack.last().pose().mul(getMmdHandMatrix(model, hand));
        return true;
    }

    public static Matrix4f getMmdHandMatrix(ManagedModel model, InteractionHand hand) {
        return getMmdHandMatrix(model, hand == InteractionHand.MAIN_HAND ? HumanoidArm.RIGHT : HumanoidArm.LEFT);
    }

    private static Matrix4f getMmdHandMatrix(ManagedModel model, HumanoidArm arm) {
        boolean right = arm == HumanoidArm.RIGHT;
        NativeMatrixPort runtimeBridge = matrixPort;
        long modelHandle = model.modelInstance().getModelHandle();
        long handMat = right ? model.entityState().rightHandMat : model.entityState().leftHandMat;

        runtimeBridge.populateHandMatrix(modelHandle, handMat, right);
        return convertToMatrix4f(runtimeBridge, handMat, model.entityState().matBuffer);
    }

    private static void renderHandItem(AbstractClientPlayer player, ManagedModel model,
                                          PoseStack matrixStack, MultiBufferSource vertexConsumers,
                                          int packedLight, InteractionHand hand, ModelConfigData config, float tickDelta) {
        ItemStack itemStack = player.getItemInHand(hand);
        if (itemStack.isEmpty()) {
            return;
        }
        var slot = hand == InteractionHand.MAIN_HAND ? EquipmentSlot.MAINHAND : EquipmentSlot.OFFHAND;
        if (EquipmentAttachments.render(player, model, slot, matrixStack, packedLight, tickDelta)) return;

        HumanoidArm arm = hand == InteractionHand.MAIN_HAND ? player.getMainArm() : player.getMainArm().getOpposite();
        boolean left = arm == HumanoidArm.LEFT;
        var modelPose = matrixStack.last().pose();
        matrixStack.pushPose();
        try {
            long avatar = model.modelInstance().modelHandle();
            var nativeFunc = NativeFunc.GetInst();
            HandMount mount = InventoryRenderHelper.resolveHandMount(model.modelName(), left, config.handMount(left));
            boolean namedMount = mount != null && !mount.bone().isEmpty()
                    && nativeFunc.GetBoneTransform(avatar, mount.bone(), GRIP_MATRIX);
            if (mount != null && !mount.bone().isEmpty() && !namedMount) mount = null;
            boolean hasGrip = namedMount || nativeFunc.GetItemGripTransform(avatar, left, GRIP_MATRIX);
            Matrix4f grip = hasGrip ? new Matrix4f().set(GRIP_MATRIX) : getMmdHandMatrix(model, arm);
            var socket = namedMount ? null : model.sidecar().sockets().get(left ? "leftHand" : "rightHand");
            if (socket != null && !socket.bone().isEmpty()
                    && nativeFunc.GetBoneTransform(avatar, socket.bone(), GRIP_MATRIX)) grip.set(GRIP_MATRIX);
            matrixStack.mulPoseMatrix(grip);
            matrixStack.last().normal().mul(grip.get3x3(new Matrix3f()).invert().transpose());
            if (mount != null) matrixStack.translate(mount.x(), mount.y(), mount.z());
            if (!hasGrip) {
                matrixStack.mulPose(new Quaternionf().rotateX(90.0f * DEG_TO_RAD).rotateY(180.0f * DEG_TO_RAD));
            }
            if (socket != null) socket.apply(matrixStack);
            if (mount != null) matrixStack.mulPose(new Quaternionf().rotationXYZ(
                    mount.pitch() * DEG_TO_RAD, mount.yaw() * DEG_TO_RAD, mount.roll() * DEG_TO_RAD));
            applyConfiguredRotation(matrixStack, player, model, hand);
            float baseScale = (hasGrip ? 7.0f : 10.0f) * resolveItemScale(config.heldItemScale);
            matrixStack.scale(baseScale, baseScale, baseScale);
            HeldItemTransform.applyBlockPitch(matrixStack, itemStack, modelPose);

            ItemDisplayContext displayCtx = left ? ItemDisplayContext.THIRD_PERSON_LEFT_HAND
                    : ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
            var renderer = Minecraft.getInstance().getItemRenderer();
            var itemModel = renderer.getModel(itemStack, player.level(), player, 0);
            if (hasGrip) {
                boolean using = !model.entityState().playStageAnim && player.isUsingItem() && player.getUsedItemHand() == hand;
                float lookYaw = player.getViewYRot(tickDelta) - player.yBodyRot;
                float lookPitch = Mth.lerp(tickDelta, player.xRotO, player.getXRot());
                HeldItemTransform.apply(matrixStack, itemStack, itemModel, displayCtx, left, using, avatar, grip,
                        lookYaw, lookPitch, AnimationStateManager.isShield(itemStack)
                                && AnimationStateManager.isHoldingShieldPose(model, arm));
            }
            renderer.render(itemStack, displayCtx, left, matrixStack, vertexConsumers, packedLight,
                    OverlayTexture.NO_OVERLAY, itemModel);
        } finally {
            matrixStack.popPose();
        }
    }

    private static void applyConfiguredRotation(PoseStack matrixStack, AbstractClientPlayer player,
                                                ManagedModel model, InteractionHand hand) {
        for (String axis : new String[]{"x", "y", "z"}) {
            float rotation = getItemRotation(player, model, hand, axis);
            if (rotation != 0.0f) {
                Quaternionf q = new Quaternionf();
                switch (axis) {
                    case "x" -> q.rotateX(rotation * DEG_TO_RAD);
                    case "y" -> q.rotateY(rotation * DEG_TO_RAD);
                    case "z" -> q.rotateZ(rotation * DEG_TO_RAD);
                }
                matrixStack.mulPose(q);
            }
        }
    }

    private static float getItemRotation(AbstractClientPlayer player, ManagedModel model,
                                        InteractionHand hand, String axis) {
        String itemId = getItemId(player, hand);
        String handStr = (hand == InteractionHand.MAIN_HAND) ? "Right" : "Left";
        String handState = getHandState(player, hand);

        String specificKey = itemId + "_" + handStr + "_" + handState + "_" + axis;
        String specificValue = model.properties.getProperty(specificKey);
        if (specificValue != null) {
            return parseFloatSafe(specificValue, 0.0f);
        }

        String defaultKey = "default_" + axis;
        String defaultValue = model.properties.getProperty(defaultKey);
        if (defaultValue != null) {
            return parseFloatSafe(defaultValue, 0.0f);
        }

        return 0.0f;
    }

    private static float parseFloatSafe(String value, float defaultValue) {
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static boolean isFinitePositive(float value) {
        return Float.isFinite(value) && value > 0.0f;
    }

    private static float resolveItemScale(float heldItemScale) {
        return isFinitePositive(heldItemScale)
                ? heldItemScale
                : ModelConfigData.DEFAULT_HELD_ITEM_SCALE;
    }

    private static String getHandState(AbstractClientPlayer player, InteractionHand hand) {
        if (hand == player.getUsedItemHand() && player.isUsingItem()) {
            return "using";
        } else if (hand == player.swingingArm && player.swinging) {
            return "swinging";
        }
        return "idle";
    }

    private static String getItemId(AbstractClientPlayer player, InteractionHand hand) {
        String descriptionId = player.getItemInHand(hand).getItem().getDescriptionId();
        return descriptionId.substring(descriptionId.indexOf(".") + 1);
    }

    public static Matrix4f convertToMatrix4f(NativeMatrixPort runtimeBridge, long matId, ByteBuffer buf) {
        buf.clear();
        buf.order(ByteOrder.LITTLE_ENDIAN);
        if (!runtimeBridge.copyMatrixToBuffer(matId, buf)) {
            return new Matrix4f();
        }
        buf.position(0);
        Matrix4f result = new Matrix4f(
            buf.getFloat(0),  buf.getFloat(16), buf.getFloat(32), buf.getFloat(48),
            buf.getFloat(4),  buf.getFloat(20), buf.getFloat(36), buf.getFloat(52),
            buf.getFloat(8),  buf.getFloat(24), buf.getFloat(40), buf.getFloat(56),
            buf.getFloat(12), buf.getFloat(28), buf.getFloat(44), buf.getFloat(60)
        );
        result.transpose();
        return result;
    }
}
