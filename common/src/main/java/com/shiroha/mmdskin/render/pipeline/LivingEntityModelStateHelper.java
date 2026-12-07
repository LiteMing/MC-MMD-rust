package com.shiroha.mmdskin.render.pipeline;

import com.shiroha.mmdskin.stage.client.StageActorPlacement;

import com.shiroha.mmdskin.bridge.runtime.NativeScenePort;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.render.scene.RenderScene;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3fc;

/** 文件职责：同步生物实体到模型运行时的姿态状态。 */
public final class LivingEntityModelStateHelper {
    private static final NativeScenePort NOOP_SCENE_PORT = new NativeScenePort() {
        @Override
        public void setHeadAngle(long modelHandle, float x, float y, float z, boolean worldSpace) {
        }

        @Override
        public void setModelPositionAndYaw(long modelHandle, float x, float y, float z, float yawRadians) {
        }

        @Override
        public void setAutoBlinkEnabled(long modelHandle, boolean enabled) {
        }

        @Override
        public void setEyeTrackingEnabled(long modelHandle, boolean enabled) {
        }

        @Override
        public void setEyeMaxAngle(long modelHandle, float maxAngle) {
        }

        @Override
        public void setEyeAngle(long modelHandle, float eyeX, float eyeY) {
        }
    };

    private static final float MODEL_SCALE = 0.09f;
    private static volatile NativeScenePort scenePort = NOOP_SCENE_PORT;

    private LivingEntityModelStateHelper() {
    }

    public static void configureRuntimeCollaborators(NativeScenePort scenePort) {
        LivingEntityModelStateHelper.scenePort = scenePort != null ? scenePort : NOOP_SCENE_PORT;
    }

    public static void syncModelState(long modelHandle,
                                      LivingEntity entity,
                                      float entityYaw,
                                      float tickDelta,
                                      RenderScene context,
                                      String modelName,
                                      boolean stagePlaying,
                                      boolean vrActive,
                                      Quaternionfc bodyRotation,
                                      Vector3fc sleepOffset, float sleepPitch) {
        var stageOrigin = context != null && context.isWorldScene() ? StageActorPlacement.origin(entity) : null;
        if (stageOrigin != null) {
            scenePort.setHeadAngle(modelHandle, 0f, 0f, 0f, true);
            scenePort.setEyeAngle(modelHandle, 0f, 0f);
            scenePort.setModelPositionAndYaw(modelHandle, (float) (stageOrigin.x() * MODEL_SCALE),
                    (float) (stageOrigin.y() * MODEL_SCALE), (float) (stageOrigin.z() * MODEL_SCALE), 0f);
            return;
        }
        if (sleepOffset != null) {
            scenePort.setHeadAngle(modelHandle, 0f, 0f, 0f, true);
            scenePort.setEyeAngle(modelHandle, 0f, 0f);
        } else if (stagePlaying) {
            scenePort.setHeadAngle(modelHandle, 0.0f, 0.0f, 0.0f, context.isWorldScene());
        } else if (!vrActive) {
            HeadAngleHelper.updateHeadAngle(scenePort, modelHandle, entity, entityYaw, tickDelta, context);
            EyeTrackingHelper.updateEyeTracking(scenePort, modelHandle, entity, entityYaw, tickDelta, modelName, context);
        }

        Vec3 renderOrigin = entity instanceof Player player
                ? resolveRenderOrigin(player, tickDelta)
                : new Vec3(
                        Mth.lerp(tickDelta, entity.xo, entity.getX()),
                        Mth.lerp(tickDelta, entity.yo, entity.getY()),
                        Mth.lerp(tickDelta, entity.zo, entity.getZ())
                );
        if (entity instanceof Player player) {
            renderOrigin = renderOrigin.add(FirstPersonManager.getLocalVrModelRootOffset(player));
        }
        if (sleepOffset != null) renderOrigin = renderOrigin.add(sleepOffset.x(), sleepOffset.y(), sleepOffset.z());

        float posX = (float) (renderOrigin.x * MODEL_SCALE);
        float posY = (float) (renderOrigin.y * MODEL_SCALE);
        float posZ = (float) (renderOrigin.z * MODEL_SCALE);
        if (sleepOffset != null) {
            var rotation = new Quaternionf().rotationY(-entityYaw * Mth.DEG_TO_RAD).rotateX(sleepPitch * Mth.DEG_TO_RAD);
            scenePort.setModelOrientation(modelHandle, posX, posY, posZ, rotation);
        } else if (bodyRotation == null) {
            float bodyYaw = entity instanceof Player player
                    ? resolveBodyYaw(player, tickDelta)
                    : Mth.rotLerp(tickDelta, entity.yBodyRotO, entity.yBodyRot) * Mth.DEG_TO_RAD;
            scenePort.setModelPositionAndYaw(modelHandle, posX, posY, posZ, bodyYaw);
        } else {
            Quaternionf modelToWorld = new Quaternionf().rotationY(-entityYaw * Mth.DEG_TO_RAD).mul(bodyRotation);
            if (entity.isFallFlying()) {
                scenePort.setModelGlideTransform(modelHandle, posX, posY, posZ, modelToWorld);
            } else {
                scenePort.setModelOrientation(modelHandle, posX, posY, posZ, modelToWorld);
            }
        }
    }

    private static Vec3 resolveRenderOrigin(Player player, float tickDelta) {
        Vec3 renderOrigin = FirstPersonManager.vrRuntime().getRenderOrigin(player, tickDelta);
        if (renderOrigin != null) {
            return renderOrigin;
        }
        return new Vec3(
                Mth.lerp(tickDelta, player.xo, player.getX()),
                Mth.lerp(tickDelta, player.yo, player.getY()),
                Mth.lerp(tickDelta, player.zo, player.getZ())
        );
    }

    private static float resolveBodyYaw(Player player, float tickDelta) {
        float vrBodyYaw = FirstPersonManager.vrRuntime().getBodyYawRad(player, tickDelta);
        if (Float.isFinite(vrBodyYaw)) {
            return vrBodyYaw;
        }
        return Mth.rotLerp(tickDelta, player.yBodyRotO, player.yBodyRot) * ((float) Math.PI / 180F);
    }
}
