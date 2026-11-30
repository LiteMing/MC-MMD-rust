package com.shiroha.mmdskin.render.pipeline;

import com.shiroha.mmdskin.bridge.runtime.NativeScenePort;
import com.shiroha.mmdskin.compat.cchat.NpcSpeechPresentationController;
import com.shiroha.mmdskin.config.ModelConfigData;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.render.scene.RenderScene;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;

/** 文件职责：在头部局部坐标系下计算并平滑同步模型眼球追踪姿态，兼顾自然注视与正眼稳定性。 */
public final class EyeTrackingHelper {

    private static final float MAX_EYE_ANGLE = 0.1745f;
    private static final float MIN_HORIZONTAL_DIST = 0.01f;

    // Matches HeadAngleHelper clamps so eye tracking subtracts the exact rotation applied to the head bone.
    private static final float MAX_HEAD_PITCH_DEG = 50.0f;
    private static final float MAX_HEAD_YAW_DEG = 80.0f;

    // Frontal attention cone (radians): outside this cone eyes smoothly return to straight-ahead (正眼).
    private static final float YAW_FULL_RAD = 0.5236f;   // 30 deg
    private static final float YAW_ZERO_RAD = 1.0821f;   // 62 deg
    private static final float PITCH_FULL_RAD = 0.3840f; // 22 deg
    private static final float PITCH_ZERO_RAD = 0.7854f; // 45 deg

    // Distance attention envelope (blocks).
    private static final float MIN_DIST_ZERO = 0.45f;
    private static final float MIN_DIST_FULL = 0.90f;
    private static final float MAX_DIST_FULL = 7.50f;
    private static final float MAX_DIST_ZERO = 11.00f;

    // Comfort deadzone & gentle follow gain so models hold calm, natural front-facing gaze.
    private static final float HORIZ_DEADZONE_RAD = 0.065f; // ~3.7 deg
    private static final float VERT_DEADZONE_RAD = 0.085f;  // ~4.9 deg
    private static final float HORIZ_FOLLOW_GAIN = 0.34f;
    private static final float VERT_FOLLOW_GAIN = 0.22f;

    // Anatomical anime eye envelope scaled from configured eyeMaxAngle (prevents extreme side-eye / eye rolling).
    private static final float HORIZ_LIMIT_RATIO = 0.58f;
    private static final float VERT_LIMIT_RATIO = 0.48f;

    private static final float SMOOTH_RATE = 9.0f;
    private static final float MAX_DT = 0.10f;

    private static final Map<UUID, SmoothedEyeState> SMOOTH_STATES = new ConcurrentHashMap<>();

    public record EyeAngles(float pitchRad, float yawRad) {}

    private static final class SmoothedEyeState {
        float pitchRad;
        float yawRad;
        long lastUpdateMs;
    }

    private EyeTrackingHelper() {
    }

    public static void clear() {
        SMOOTH_STATES.clear();
    }

    public static void removeEntity(UUID entityId) {
        if (entityId != null) {
            SMOOTH_STATES.remove(entityId);
        }
    }

    public static void updateEyeTracking(NativeScenePort scenePort,
                                         long modelHandle,
                                         LivingEntity entity,
                                         float entityYaw,
                                         float tickDelta,
                                         String modelName,
                                         RenderScene context) {
        ModelConfigData modelConfig = ModelConfigManager.getConfig(modelName);
        if (!modelConfig.eyeTrackingEnabled) {
            scenePort.setEyeTrackingEnabled(modelHandle, false);
            return;
        }
        if (context != null && !context.isWorldScene()) {
            scenePort.setEyeTrackingEnabled(modelHandle, true);
            scenePort.setEyeMaxAngle(modelHandle, modelConfig.eyeMaxAngle);
            scenePort.setEyeAngle(modelHandle, 0.0f, 0.0f);
            return;
        }

        updateEyeTrackingInternal(scenePort, modelHandle, entity, entityYaw, tickDelta, modelConfig.eyeMaxAngle);
    }

    public static void updateEyeTracking(NativeScenePort scenePort,
                                         long modelHandle,
                                         LivingEntity entity,
                                         float entityYaw,
                                         float tickDelta,
                                         String modelName) {
        updateEyeTracking(scenePort, modelHandle, entity, entityYaw, tickDelta, modelName, RenderScene.WORLD);
    }

    public static void updateEyeTracking(NativeScenePort scenePort,
                                         long modelHandle,
                                         LivingEntity entity,
                                         float entityYaw,
                                         float tickDelta) {
        updateEyeTrackingInternal(scenePort, modelHandle, entity, entityYaw, tickDelta, MAX_EYE_ANGLE);
    }

    private static void updateEyeTrackingInternal(NativeScenePort scenePort,
                                                  long modelHandle,
                                                  LivingEntity entity,
                                                  float entityYaw,
                                                  float tickDelta,
                                                  float maxAngle) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.gameRenderer == null) {
            return;
        }

        float camX = (float) mc.gameRenderer.getMainCamera().getPosition().x;
        float camY = (float) mc.gameRenderer.getMainCamera().getPosition().y;
        float camZ = (float) mc.gameRenderer.getMainCamera().getPosition().z;

        float eyeX = (float) Mth.lerp(tickDelta, entity.xo, entity.getX());
        float eyeY = (float) (Mth.lerp(tickDelta, entity.yo, entity.getY()) + entity.getEyeHeight());
        float eyeZ = (float) Mth.lerp(tickDelta, entity.zo, entity.getZ());

        float dx = camX - eyeX;
        float dy = camY - eyeY;
        float dz = camZ - eyeZ;

        NpcSpeechPresentationController.PoseOffsets speechOffsets =
                NpcSpeechPresentationController.getPoseOffsets(entity.getUUID());

        // Reconstruct the exact world yaw & pitch the head bone is facing after HeadAngleHelper + speech offsets.
        float headAngleYDeg = HeadAngleHelper.relativeYaw(entityYaw, entity.yHeadRotO, entity.yHeadRot, tickDelta);
        float headYawRad = headAngleYDeg * Mth.DEG_TO_RAD;
        float maxYawRad = MAX_HEAD_YAW_DEG * Mth.DEG_TO_RAD;
        float totalHeadYawOffsetRad = Mth.clamp(headYawRad + speechOffsets.headYawRad(), -maxYawRad, maxYawRad);
        float effectiveHeadYawRad = entityYaw * Mth.DEG_TO_RAD - totalHeadYawOffsetRad;

        float headPitchDeg = Mth.clamp(Mth.lerp(tickDelta, entity.xRotO, entity.getXRot()), -MAX_HEAD_PITCH_DEG, MAX_HEAD_PITCH_DEG);
        float maxPitchRad = MAX_HEAD_PITCH_DEG * Mth.DEG_TO_RAD;
        float effectiveHeadPitchRad = Mth.clamp(headPitchDeg * Mth.DEG_TO_RAD + speechOffsets.headPitchRad(), -maxPitchRad, maxPitchRad);

        EyeAngles target = computeTargetGaze(
                dx, dy, dz,
                effectiveHeadYawRad,
                effectiveHeadPitchRad,
                maxAngle,
                speechOffsets.eyePitchRad(),
                speechOffsets.eyeYawRad());

        EyeAngles smoothed = smoothForEntity(entity.getUUID(), target);

        scenePort.setEyeTrackingEnabled(modelHandle, true);
        scenePort.setEyeMaxAngle(modelHandle, maxAngle);
        scenePort.setEyeAngle(modelHandle, smoothed.pitchRad(), smoothed.yawRad());
    }

    /**
     * Pure gaze solver in head-local coordinates:
     * returns (0, 0) straight-ahead gaze when the head already faces the viewer, when the viewer is behind/off-axis,
     * or within the central comfort zone.
     */
    public static EyeAngles computeTargetGaze(float dx,
                                              float dy,
                                              float dz,
                                              float effectiveHeadYawRad,
                                              float effectiveHeadPitchRad,
                                              float maxAngle,
                                              float speechEyePitchRad,
                                              float speechEyeYawRad) {
        float safeMax = Math.max(0.02f, maxAngle);
        float horizLimit = safeMax * HORIZ_LIMIT_RATIO;
        float vertLimit = horizLimit * VERT_LIMIT_RATIO;

        float cosYaw = Mth.cos(effectiveHeadYawRad);
        float sinYaw = Mth.sin(effectiveHeadYawRad);

        float localX = dx * cosYaw + dz * sinYaw;
        float localZ = -dx * sinYaw + dz * cosYaw;
        float horizontalDist = Mth.sqrt(localX * localX + localZ * localZ);
        float totalDist = Mth.sqrt(horizontalDist * horizontalDist + dy * dy);

        float trackPitch = 0.0f;
        float trackYaw = 0.0f;

        if (horizontalDist > MIN_HORIZONTAL_DIST && localZ > 0.05f) {
            float relYaw = (float) Math.atan2(localX, localZ);
            float camPitch = (float) Math.atan2(-dy, horizontalDist);
            float relPitch = camPitch - effectiveHeadPitchRad;

            float wYaw = falloffWeight(Math.abs(relYaw), YAW_FULL_RAD, YAW_ZERO_RAD);
            float wPitch = falloffWeight(Math.abs(relPitch), PITCH_FULL_RAD, PITCH_ZERO_RAD);
            float wDist = distanceWeight(totalDist);
            float weight = wYaw * wPitch * wDist;

            if (weight > 0.001f) {
                trackYaw = applyDeadzone(relYaw, HORIZ_DEADZONE_RAD) * HORIZ_FOLLOW_GAIN * weight;
                trackPitch = applyDeadzone(relPitch, VERT_DEADZONE_RAD) * VERT_FOLLOW_GAIN * weight;
            }
        }

        float finalPitch = Mth.clamp(trackPitch + speechEyePitchRad, -vertLimit, vertLimit);
        float finalYaw = Mth.clamp(trackYaw + speechEyeYawRad, -horizLimit, horizLimit);
        return new EyeAngles(finalPitch, finalYaw);
    }

    private static EyeAngles smoothForEntity(UUID entityId, EyeAngles target) {
        if (entityId == null) {
            return target;
        }
        long nowMs = System.currentTimeMillis();
        SmoothedEyeState state = SMOOTH_STATES.computeIfAbsent(entityId, id -> {
            SmoothedEyeState s = new SmoothedEyeState();
            s.pitchRad = target.pitchRad();
            s.yawRad = target.yawRad();
            s.lastUpdateMs = nowMs;
            return s;
        });
        long elapsedMs = nowMs - state.lastUpdateMs;
        state.lastUpdateMs = nowMs;
        float dt = elapsedMs <= 0L ? 0.0f : Math.min(MAX_DT, elapsedMs / 1000.0f);
        if (dt > 0.0f) {
            float alpha = 1.0f - (float) Math.exp(-SMOOTH_RATE * dt);
            state.pitchRad += (target.pitchRad() - state.pitchRad) * alpha;
            state.yawRad += (target.yawRad() - state.yawRad) * alpha;
        }
        return new EyeAngles(state.pitchRad, state.yawRad);
    }

    private static float applyDeadzone(float value, float deadzone) {
        float abs = Math.abs(value);
        if (abs <= deadzone) {
            return 0.0f;
        }
        return Math.copySign(abs - deadzone, value);
    }

    private static float falloffWeight(float absAngle, float fullUntil, float zeroAt) {
        if (absAngle <= fullUntil) {
            return 1.0f;
        }
        if (absAngle >= zeroAt) {
            return 0.0f;
        }
        float t = (absAngle - fullUntil) / (zeroAt - fullUntil);
        return 1.0f - t * t * (3.0f - 2.0f * t);
    }

    private static float distanceWeight(float dist) {
        if (dist <= MIN_DIST_ZERO || dist >= MAX_DIST_ZERO) {
            return 0.0f;
        }
        if (dist < MIN_DIST_FULL) {
            return (dist - MIN_DIST_ZERO) / (MIN_DIST_FULL - MIN_DIST_ZERO);
        }
        if (dist > MAX_DIST_FULL) {
            return 1.0f - (dist - MAX_DIST_FULL) / (MAX_DIST_ZERO - MAX_DIST_FULL);
        }
        return 1.0f;
    }

    public static void disableEyeTracking(NativeScenePort scenePort, long modelHandle) {
        scenePort.setEyeTrackingEnabled(modelHandle, false);
    }
}
