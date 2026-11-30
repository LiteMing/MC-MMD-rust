package com.shiroha.mmdskin.render.pipeline;

import com.shiroha.mmdskin.bridge.runtime.NativeScenePort;
import com.shiroha.mmdskin.compat.cchat.NpcSpeechPresentationController;
import com.shiroha.mmdskin.render.scene.RenderScene;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;

/** 文件职责：计算并同步模型头部朝向。 */
public final class HeadAngleHelper {

    private static final float MAX_PITCH = 50.0f;

    private static final float MAX_YAW = 80.0f;

    private HeadAngleHelper() {
    }

    public static void updateHeadAngle(NativeScenePort scenePort,
                                       long modelHandle,
                                       LivingEntity entity,
                                       float entityYaw,
                                       float tickDelta,
                                       RenderScene context) {
        // 游泳与鞘翅滑翔时全身已按视角俯仰旋转，避免再叠加头部俯仰导致抬头时头颈过度后仰穿到镜头前
        boolean bodyTracksPitch = entity.isSwimming() || (entity.isVisuallySwimming() && entity.isInWater()) || entity.isFallFlying();
        float pitch = Mth.lerp(tickDelta, entity.xRotO, entity.getXRot());
        float headAngleX = bodyTracksPitch ? 0.0f : Mth.clamp(pitch, -MAX_PITCH, MAX_PITCH);
        float headAngleY = relativeYaw(entityYaw, entity.yHeadRotO, entity.yHeadRot, tickDelta);

        float pitchRad = headAngleX * ((float) Math.PI / 180F);
        float yawRad = headAngleY * ((float) Math.PI / 180F);
        float rollRad = 0.0f;
        if (context.isWorldScene()) {
            NpcSpeechPresentationController.PoseOffsets speechOffsets =
                    NpcSpeechPresentationController.getPoseOffsets(entity.getUUID());
            float maxPitchRad = MAX_PITCH * ((float) Math.PI / 180F);
            float maxYawRad = MAX_YAW * ((float) Math.PI / 180F);
            pitchRad = Mth.clamp(pitchRad + speechOffsets.headPitchRad(), -maxPitchRad, maxPitchRad);
            yawRad = Mth.clamp(yawRad + speechOffsets.headYawRad(), -maxYawRad, maxYawRad);
            rollRad = Mth.clamp(speechOffsets.headRollRad(), -0.35f, 0.35f);
        }
        if (context.isInventoryScene()) {
            yawRad = -yawRad;
        }

        scenePort.setHeadAngle(modelHandle, pitchRad, yawRad, rollRad, context.isWorldScene());
    }

    static float relativeYaw(float bodyYaw, float previousHeadYaw, float headYaw, float partialTick) {
        float yaw = Mth.rotLerp(partialTick, previousHeadYaw, headYaw);
        return Mth.clamp(Mth.wrapDegrees(bodyYaw - yaw), -MAX_YAW, MAX_YAW);
    }
}
