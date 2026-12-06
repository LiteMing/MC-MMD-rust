package com.shiroha.mmdskin.player.runtime;

import com.shiroha.mmdskin.bridge.runtime.NativeModelPort;
import com.shiroha.mmdskin.config.RuntimeConfigPortHolder;
import com.shiroha.mmdskin.model.runtime.ModelRenderProperties;
import com.shiroha.mmdskin.model.runtime.ModelInstance;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.config.FirstPersonCameraMode;
import com.shiroha.mmdskin.config.RuntimeConfigPort;
import com.shiroha.mmdskin.player.animation.AnimationStateManager;
import com.shiroha.mmdskin.player.port.VrRuntimePort;
import com.shiroha.mmdskin.player.render.PlayerModelRenderCoordinator;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.policy.RenderPriorityService;
import com.shiroha.mmdskin.render.scene.MutableRenderPose;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import com.shiroha.mmdskin.ui.selector.ModelGrabView;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** 文件职责：维护本地第一人称与 VR 视角相关的模型状态。 */
public final class FirstPersonManager {
    private static final Logger logger = LogManager.getLogger();
    private static final float MODEL_SCALE = 0.09f;

    private static final NativeModelPort NOOP_MODEL_PORT = new NativeModelPort() {
        @Override public boolean setLayerBoneMask(long h, int l, String b) { return false; }
        @Override public boolean setLayerBoneExclude(long h, int l, String b) { return false; }
        @Override public long getModelMemoryUsage(long h) { return 0L; }
        @Override public void setFirstPersonMode(long h, boolean e) {}
        @Override public void getEyeBonePosition(long h, float[] o) {}
        @Override public void applyVrTrackingInput(long h, float[] d) {}
        @Override public void setVrEnabled(long h, boolean e) {}
        @Override public void setVrIkParams(long h, float s) {}
        @Override public int getMaterialCount(long h) { return 0; }
        @Override public void setMaterialVisible(long h, int i, boolean v) {}
        @Override public void setAllMaterialsVisible(long h, boolean v) {}
        @Override public void deleteModel(long h) {}
    };

    private static volatile NativeModelPort modelPort = NOOP_MODEL_PORT;
    private static volatile VrRuntimePort vrRuntimePort = VrRuntimePort.noop();

    private static float cachedModelScale = 1.0f;
    private static float cachedOuterScale = 1.0f;
    private static float cachedConfigModelScale = 1.0f;
    private static ModelRenderProperties cachedRenderProperties = ModelRenderProperties.DEFAULT;
    private static final Quaternionf cachedGlideRotation = new Quaternionf();
    private static boolean hasCachedGlideRotation = false;
    private static float cachedSleepYawOffset = 180.0f;
    private static long trackedModelHandle = 0;
    private static boolean activeDesktopFirstPerson = false;
    private static boolean activeVrEyeCamera = false;
    private static final float[] eyeBonePos = new float[3];
    private static boolean eyeBoneValid = false;
    private static EyeCameraFrame eyeCameraFrame;
    private static BaseModelInstance constrainedHeadModel;

    private record EyeCameraFrame(AbstractClientPlayer player, BaseModelInstance model, long frame,
                                  MutableRenderPose pose, Vec3 camera) {}

    private static Vec3 vrModelRootOffset = Vec3.ZERO;
    private static boolean vrModelRootOffsetValid = false;
    private static Vec3 lastCameraPos = Vec3.ZERO;

    private FirstPersonManager() {}

    public static void configureRuntimeCollaborators(NativeModelPort port) {
        modelPort = port != null ? port : NOOP_MODEL_PORT;
    }

    public static void configureVrRuntime(VrRuntimePort vrRuntimePort) {
        FirstPersonManager.vrRuntimePort = vrRuntimePort != null ? vrRuntimePort : VrRuntimePort.noop();
    }

    public static VrRuntimePort vrRuntime() {
        return vrRuntimePort;
    }

    public static void setLastCameraPos(Vec3 pos) {
        lastCameraPos = pos;
    }

    public static Vec3 getLastCameraPos() {
        return lastCameraPos;
    }

    public static boolean shouldRenderFirstPerson() {
        if (isLocalVrMmdModelActive()) return false;
        if (!RuntimeConfigPortHolder.get().isFirstPersonModelEnabled()) return false;
        return isLocalFirstPersonView()
                && MmdSkinRendererPlayerHelper.isUsingMmdModel(Minecraft.getInstance().player);
    }

    public static boolean isLocalFirstPersonView() {
        Minecraft mc = Minecraft.getInstance();
        // A follow camera can keep the first-person control setting while using a separate camera entity.
        return mc.player != null && mc.getCameraEntity() == mc.player && mc.options.getCameraType().isFirstPerson();
    }

    public static void preRender(long modelHandle, float modelScale, boolean isLocalPlayer) {
        if (!isLocalPlayer) return;

        boolean desktopFirstPerson = shouldRenderFirstPerson();
        boolean vrModelActive = isLocalVrMmdModelActive();
        boolean vrEyeCamera = vrModelActive && isVrFirstPersonRequested() && vrRuntimePort.isLocalPlayerEyePass();
        activeVrEyeCamera = vrEyeCamera;

        // 切换模型时先关闭旧模型的第一人称模式
        if (modelHandle != trackedModelHandle) {
            if (trackedModelHandle != 0 && activeDesktopFirstPerson) {
                disableTrackedModel();
            }
            trackedModelHandle = modelHandle;
            activeDesktopFirstPerson = false;
        }

        // 仅桌面第一人称需要驱动 native SetFirstPersonMode
        if (desktopFirstPerson != activeDesktopFirstPerson) {
            try {
                modelPort.setFirstPersonMode(modelHandle, desktopFirstPerson);
            } catch (Exception e) {
                logger.warn("SetFirstPersonMode failed for model {}", modelHandle, e);
            }
            activeDesktopFirstPerson = desktopFirstPerson;
        }

        if (desktopFirstPerson || vrModelActive) {
            cachedModelScale = modelScale;
            cachedConfigModelScale = cachedOuterScale > 0.0f ? (modelScale / cachedOuterScale) : modelScale;
        }
    }

    public static void syncRenderTransform(float outerScale,
                                           float configModelScale,
                                           ModelRenderProperties renderProperties,
                                           Quaternionfc glideRotation) {
        syncRenderTransform(outerScale, configModelScale, renderProperties, glideRotation, 180.0f);
    }

    public static void syncRenderTransform(float outerScale,
                                           float configModelScale,
                                           ModelRenderProperties renderProperties,
                                           Quaternionfc glideRotation,
                                           float sleepYawOffsetDegrees) {
        cachedSleepYawOffset = Float.isFinite(sleepYawOffsetDegrees) ? sleepYawOffsetDegrees : 180.0f;
        cachedOuterScale = Float.isFinite(outerScale) && outerScale > 0.0f ? outerScale : 1.0f;
        cachedConfigModelScale = Float.isFinite(configModelScale) && configModelScale > 0.0f ? configModelScale : 1.0f;
        cachedModelScale = cachedOuterScale * cachedConfigModelScale;
        cachedRenderProperties = renderProperties != null ? renderProperties : ModelRenderProperties.DEFAULT;
        if (glideRotation != null) {
            cachedGlideRotation.set(glideRotation);
            hasCachedGlideRotation = true;
        } else {
            hasCachedGlideRotation = false;
        }
    }

    public static boolean refreshEyeBonePosition(long modelHandle) {
        if (activeDesktopFirstPerson && modelHandle != 0) {
            try {
                modelPort.getEyeBonePosition(modelHandle, eyeBonePos);
                eyeBoneValid = validEyePosition();
                return eyeBoneValid;
            } catch (Exception e) {
                logger.warn("GetEyeBonePosition failed for model {}", modelHandle, e);
                clearEyeBoneState();
                return false;
            }
        }
        clearEyeBoneState();
        return false;
    }

    private static boolean validEyePosition() {
        return Float.isFinite(eyeBonePos[0]) && Float.isFinite(eyeBonePos[1]) && Float.isFinite(eyeBonePos[2])
                && (eyeBonePos[0] != 0.0f || eyeBonePos[1] != 0.0f || eyeBonePos[2] != 0.0f);
    }

    /** Prepare the local eye pose ahead of GameRenderer.pick and Camera.setup. */
    public static void prepareEyeCamera(float partialTick, boolean ysmActive) {
        eyeCameraFrame = null;
        Minecraft mc = Minecraft.getInstance();
        var player = mc.player;
        if (player == null || ysmActive || mc.screen instanceof ModelGrabView
                || MMDCameraController.getInstance().isActive() || !shouldRenderFirstPerson()
                || RuntimeConfigPortHolder.get().getFirstPersonCameraMode() != FirstPersonCameraMode.MODEL_CAMERA
                || isLargeBodyRotationPose(player)) {
            clearHeadConstraint();
            return;
        }

        var runtime = ClientRenderRuntime.get();
        if (runtime == null) return;
        String selected = PlayerModelSyncService.getPlayerModel(player.getUUID(), player.getName().getString(), true);
        var managed = runtime.modelRepository().findLoaded(ModelRequestKey.player(player, selected));
        if (managed == null || !(managed.modelInstance() instanceof BaseModelInstance model)
                || !model.isModelReady() || managed.entityState().playStageAnim) {
            clearHeadConstraint();
            clearEyeBoneState();
            return;
        }
        if (constrainedHeadModel != model) clearHeadConstraint();

        long frame = RenderPriorityService.get().currentFrameIndex();
        var pose = new MutableRenderPose();
        if (PlayerModelRenderCoordinator.prepareWorldState(player, managed, selected, true, partialTick, frame, pose)
                != RenderScene.FIRST_PERSON) return;
        model.prepareFirstPersonPose(player, pose.bodyYaw, partialTick, pose.rotation());

        long handle = model.getModelHandle();
        modelPort.getUnconstrainedEyeBonePosition(handle, eyeBonePos);
        eyeBoneValid = validEyePosition();
        if (!eyeBoneValid) {
            clearHeadConstraint();
            return;
        }

        Vec3 origin = fallbackRenderOrigin(player, partialTick).add(getEntityRenderOffset(player, partialTick));
        Vec3 eye = origin.add(eyeOffset(pose));
        Vec3 cameraOffset = getCameraOffset(player, partialTick);
        Vec3 desiredCamera = eye.add(cameraOffset);
        Vec3 camera = desiredCamera;
        if (player.isInWall()) {
            clearHeadConstraint();
        } else {
            Vec3 anchor = cameraCollisionAnchor(player, partialTick);
            Vec3 safeCamera = FirstPersonCameraCollision.limit(player.level(), player, anchor, desiredCamera);
            Vec3 safeEye = cameraOffset.lengthSqr() == 0 ? safeCamera
                    : FirstPersonCameraCollision.limit(player.level(), player, anchor, safeCamera.subtract(cameraOffset));
            Vec3 correction = safeEye.subtract(eye);
            camera = safeCamera;
            if (player.isAlive() && correction.lengthSqr() > 1e-8) {
                Vector3f target = modelSpaceDirection(correction, pose, MODEL_SCALE * cachedConfigModelScale, cachedOuterScale)
                        .add(eyeBonePos[0], eyeBonePos[1], eyeBonePos[2]);
                if (modelPort.constrainFirstPersonEye(handle, true, target.x, target.y, target.z, model.usesCpuSkinningForBatch())) {
                    model.invalidateRenderedPose();
                }
                constrainedHeadModel = model;
                if (refreshEyeBonePosition(handle)) {
                    desiredCamera = origin.add(eyeOffset(pose)).add(cameraOffset);
                    camera = FirstPersonCameraCollision.limit(player.level(), player, anchor, desiredCamera);
                }
            } else {
                clearHeadConstraint();
            }
        }
        eyeCameraFrame = new EyeCameraFrame(player, model, frame, pose, camera);
    }

    public static MutableRenderPose preparedEyeRenderPose(ModelInstance model, long frame) {
        var prepared = eyeCameraFrame;
        return prepared != null && prepared.model() == model && prepared.frame() == frame ? prepared.pose() : null;
    }

    private static Vec3 eyeOffset(MutableRenderPose pose) {
        return transformEyePositionToWorldOffset(eyeBonePos, MODEL_SCALE * cachedConfigModelScale, cachedOuterScale,
                pose.translation, pose.bodyPitch, pose.rotation(), pose.bodyYaw);
    }

    static Vector3f modelSpaceDirection(Vec3 direction, MutableRenderPose pose, float innerScale, float outerScale) {
        Vector3f local = new Vector3f((float) direction.x, (float) direction.y, (float) direction.z)
                .div(outerScale).rotateY(pose.bodyYaw * Mth.DEG_TO_RAD);
        var rotation = pose.rotation();
        if (rotation != null) {
            new Quaternionf(rotation).conjugate().transform(local);
        } else {
            local.rotateX(-pose.bodyPitch * Mth.DEG_TO_RAD);
        }
        return local.div(innerScale);
    }

    private static void clearHeadConstraint() {
        BaseModelInstance model = constrainedHeadModel;
        constrainedHeadModel = null;
        if (model != null && model.isModelReady()
                && modelPort.constrainFirstPersonEye(model.getModelHandle(), false, 0, 0, 0, model.usesCpuSkinningForBatch())) {
            model.invalidateRenderedPose();
        }
    }

    private static Vec3 cameraCollisionAnchor(Player player, float partialTick) {
        return FirstPersonCameraCollision.safeAnchor(player.level(), player, getVanillaEyePosition(player, partialTick),
                player.getEyePosition());
    }

    public static void postRender(long modelHandle, Player player, float tickDelta) {
        refreshEyeBonePosition(modelHandle);
        updateVrModelRootOffset(player, tickDelta);
    }

    public static boolean isActive() {
        ensureActiveState();
        return activeDesktopFirstPerson;
    }

    /** 判断实体是否处于游泳或鞘翅滑翔等大幅度身体旋转姿态。 */
    public static boolean isLargeBodyRotationPose(Entity entity) {
        return entity instanceof Player player && (AnimationStateManager.isSwimmingPose(player)
                || player.isFallFlying() || player.isVisuallyCrawling());
    }

    /** 纯策略判断：桌面第一人称是否采用“原版镜头 + 平移模型头部对齐镜头”。 */
    public static boolean shouldUseModelShiftAlignment(boolean swimming,
                                                       boolean fallFlying,
                                                       FirstPersonCameraMode mode) {
        return shouldUseModelShiftAlignment(swimming, fallFlying, false, mode);
    }

    public static boolean shouldUseModelShiftAlignment(boolean swimming,
                                                       boolean fallFlying,
                                                       boolean crawling,
                                                       FirstPersonCameraMode mode) {
        if (mode == FirstPersonCameraMode.VANILLA_CAMERA) {
            return true;
        }
        return swimming || fallFlying || crawling;
    }

    /** 判断桌面第一人称在当前实体姿态下是否采用“原版镜头 + 模型头部对齐镜头”。 */
    public static boolean shouldUseModelShiftAlignment(Entity entity) {
        if (!isActive()) {
            return false;
        }
        boolean swimming = entity instanceof Player player && AnimationStateManager.isSwimmingPose(player);
        boolean fallFlying = entity instanceof Player player && player.isFallFlying();
        boolean crawling = entity instanceof Player player && player.isVisuallyCrawling();
        return shouldUseModelShiftAlignment(swimming, fallFlying, crawling,
                RuntimeConfigPortHolder.get().getFirstPersonCameraMode());
    }

    /** 判断桌面第一人称在当前实体姿态下是否应移动相机以跟随模型动画眼睛骨骼。 */
    public static boolean shouldMoveCameraToEyeBone(Entity entity) {
        return eyeCameraFrame != null && eyeCameraFrame.player() == entity && isActive();
    }

    public static boolean isEyeCameraActive() {
        ensureActiveState();
        if (activeVrEyeCamera) {
            return true;
        }
        Minecraft mc = Minecraft.getInstance();
        return activeDesktopFirstPerson && mc != null && !shouldUseModelShiftAlignment(mc.player);
    }

    public static boolean isVrEyeCameraActive() {
        ensureActiveState();
        return activeVrEyeCamera;
    }

    public static boolean isEyeBoneValid() {
        return eyeBoneValid;
    }

    public static Vec3 getLocalVrModelRootOffset(Player player) {
        Minecraft minecraft = Minecraft.getInstance();
        if (player == null || minecraft.player == null || !minecraft.player.getUUID().equals(player.getUUID())) {
            return Vec3.ZERO;
        }
        return vrModelRootOffsetValid ? vrModelRootOffset : Vec3.ZERO;
    }

    public static void getEyeWorldOffset(float[] out) {
        float scale = MODEL_SCALE * cachedModelScale;
        out[0] = eyeBonePos[0] * scale;
        out[1] = eyeBonePos[1] * scale;
        out[2] = eyeBonePos[2] * scale;
    }

    /**
     * 将模型局部空间的眼睛骨骼坐标按与模型渲染 PoseStack 完全一致的顺序变换到世界空间偏移。
     * 渲染矩阵顺序：Scale(outerScale) * RotateY(-bodyYaw) * (glideRotation ? rotateGlide : RotateX(bodyPitch)) * Translate(translation) * Scale(innerScale)
     */
    public static Vec3 transformEyePositionToWorldOffset(float[] eyeBone,
                                                         float innerScale,
                                                         float outerScale,
                                                         Vector3fc translation,
                                                         float bodyPitchDegrees,
                                                         Quaternionfc glideRotation,
                                                         float bodyYawDegrees) {
        Vector3f pos = new Vector3f(
                eyeBone[0] * innerScale,
                eyeBone[1] * innerScale,
                eyeBone[2] * innerScale
        );
        if (translation != null) {
            pos.add(translation);
        }
        if (glideRotation != null) {
            pos.y -= 0.86f;
            glideRotation.transform(pos);
            pos.y += 0.86f;
        } else if (bodyPitchDegrees != 0.0f) {
            pos.rotateX(bodyPitchDegrees * Mth.DEG_TO_RAD);
        }
        pos.rotateY(-bodyYawDegrees * Mth.DEG_TO_RAD);
        pos.mul(outerScale);
        return new Vec3(pos.x, pos.y, pos.z);
    }

    /**
     * 计算桌面第一人称模型世界空间平移量，使模型当前帧动画眼睛骨骼对准原版默认镜头（并应用用户前后/上下偏移）。
     * 相机保持原版位置不动，避免动画导致镜头穿模方块，同时统一覆盖站立、潜行、游泳、鞘翅滑翔、爬行与自定义动作。
     */
    public static Vec3 computeFirstPersonModelShift(Vec3 cameraPos,
                                                    Vec3 playerOrigin,
                                                    Vec3 renderOffset,
                                                    float[] eyeBone,
                                                    float innerScale,
                                                    float outerScale,
                                                    Vector3fc translation,
                                                    float bodyPitchDegrees,
                                                    Quaternionfc glideRotation,
                                                    float bodyYawDegrees,
                                                    Vec3 cameraForward,
                                                    Vec3 cameraUp,
                                                    double forwardOffset,
                                                    double verticalOffset) {
        if (cameraPos == null || playerOrigin == null || eyeBone == null || eyeBone.length < 3) {
            return Vec3.ZERO;
        }
        Vec3 effectiveRenderOffset = renderOffset != null ? renderOffset : Vec3.ZERO;
        Vec3 eyeWorldOffset = transformEyePositionToWorldOffset(
                eyeBone, innerScale, outerScale, translation, bodyPitchDegrees, glideRotation, bodyYawDegrees);
        Vec3 eyeWorldPos = playerOrigin.add(effectiveRenderOffset).add(eyeWorldOffset);

        Vec3 camOffset = Vec3.ZERO;
        if (forwardOffset != 0.0d && cameraForward != null) {
            camOffset = camOffset.add(cameraForward.scale(forwardOffset));
        }
        if (verticalOffset != 0.0d && cameraUp != null) {
            camOffset = camOffset.add(cameraUp.scale(verticalOffset));
        }

        Vec3 shift = cameraPos.subtract(eyeWorldPos).subtract(camOffset);
        if (!Double.isFinite(shift.x) || !Double.isFinite(shift.y) || !Double.isFinite(shift.z)) {
            return Vec3.ZERO;
        }
        return shift;
    }

    /** 基于当前帧原版主相机与模型渲染姿态，计算桌面第一人称模型世界空间对齐偏移。 */
    public static Vec3 computeFirstPersonModelShift(AbstractClientPlayer player,
                                                    float tickDelta,
                                                    float outerScale,
                                                    float configModelScale,
                                                    MutableRenderPose params) {
        if (player == null || !eyeBoneValid || params == null) {
            return Vec3.ZERO;
        }

        Minecraft mc = Minecraft.getInstance();
        Camera camera = mc.gameRenderer != null ? mc.gameRenderer.getMainCamera() : null;
        boolean useMainCamera = camera != null && camera.isInitialized() && camera.getEntity() == player;
        Vec3 cameraPos = useMainCamera ? camera.getPosition() : getVanillaEyePosition(player, tickDelta);

        Vec3 playerOrigin = new Vec3(
                Mth.lerp(tickDelta, player.xo, player.getX()),
                Mth.lerp(tickDelta, player.yo, player.getY()),
                Mth.lerp(tickDelta, player.zo, player.getZ())
        );

        Vec3 renderOffset = getEntityRenderOffset(player, tickDelta);

        Vec3 cameraForward;
        Vec3 cameraUp;
        if (useMainCamera) {
            Vector3f look = camera.getLookVector();
            Vector3f up = camera.getUpVector();
            cameraForward = new Vec3(look.x(), look.y(), look.z());
            cameraUp = new Vec3(up.x(), up.y(), up.z());
        } else {
            float lookPitchRad = player.getViewXRot(tickDelta) * Mth.DEG_TO_RAD;
            float lookYawRad = player.getViewYRot(tickDelta) * Mth.DEG_TO_RAD;
            float cosP = Mth.cos(lookPitchRad);
            float sinP = Mth.sin(lookPitchRad);
            float cosY = Mth.cos(lookYawRad);
            float sinY = Mth.sin(lookYawRad);
            cameraForward = new Vec3(-sinY * cosP, -sinP, cosY * cosP);
            cameraUp = new Vec3(-sinY * sinP, cosP, cosY * sinP);
        }

        RuntimeConfigPort runtimeConfig = RuntimeConfigPortHolder.get();
        double forwardOffset = runtimeConfig.getFirstPersonCameraForwardOffset();
        double verticalOffset = runtimeConfig.getFirstPersonCameraVerticalOffset();
        float safeOuterScale = Float.isFinite(outerScale) && outerScale > 0.0f ? outerScale : 1.0f;
        float safeConfigScale = Float.isFinite(configModelScale) && configModelScale > 0.0f ? configModelScale : 1.0f;

        return computeFirstPersonModelShift(
                cameraPos,
                playerOrigin,
                renderOffset,
                eyeBonePos,
                MODEL_SCALE * safeConfigScale,
                safeOuterScale,
                params.translation,
                params.bodyPitch,
                params.rotation(),
                params.bodyYaw,
                cameraForward,
                cameraUp,
                forwardOffset,
                verticalOffset
        );
    }

    public static Vec3 getRotatedEyePosition(Entity entity, float partialTick) {
        Vec3 renderOrigin = entity instanceof Player player
                ? fallbackRenderOrigin(player, partialTick)
                : new Vec3(
                        Mth.lerp(partialTick, entity.xo, entity.getX()),
                        Mth.lerp(partialTick, entity.yo, entity.getY()),
                        Mth.lerp(partialTick, entity.zo, entity.getZ())
                );
        if (entity instanceof Player player) {
            renderOrigin = renderOrigin.add(getLocalVrModelRootOffset(player));
            if (!isLocalVrMmdModelActive()) {
                renderOrigin = renderOrigin.add(getEntityRenderOffset(player, partialTick));
            }
        }

        float bodyYaw = entity instanceof Player player
                ? fallbackBodyYawDegrees(player, partialTick)
                : entity instanceof LivingEntity livingEntity
                ? Mth.rotLerp(partialTick, livingEntity.yBodyRotO, livingEntity.yBodyRot)
                : Mth.rotLerp(partialTick, entity.yRotO, entity.getYRot());
        float bodyPitch = 0.0f;
        Vector3fc translation = null;
        Quaternionfc glideRotation = null;

        if (entity instanceof Player player && player.isAlive()) {
            ModelRenderProperties props = cachedRenderProperties != null
                    ? cachedRenderProperties : ModelRenderProperties.DEFAULT;
            if (player.isFallFlying()) {
                glideRotation = hasCachedGlideRotation ? cachedGlideRotation : null;
                translation = props.flyingTranslation();
            } else if (player.isSleeping()) {
                var bedDir = player.getBedOrientation();
                if (bedDir != null) {
                    bodyYaw = bedDir.toYRot() + cachedSleepYawOffset;
                }
                bodyPitch = props.sleepingPitch();
                translation = props.sleepingTranslation();
            } else if (player.isPassenger()) {
                // 骑乘时与 PlayerRenderHelper 保持一致，不应用游泳/爬行俯仰
            } else if (AnimationStateManager.isSwimmingPose(player)) {
                if (!isLocalVrMmdModelActive()) {
                    bodyYaw = Mth.rotLerp(partialTick, player.yRotO, player.getYRot());
                }
                if (hasCachedGlideRotation) {
                    glideRotation = cachedGlideRotation;
                } else {
                    bodyPitch = Mth.lerp(partialTick, player.xRotO, player.getXRot()) + props.swimmingPitch();
                }
                translation = props.swimmingTranslation();
            } else if (player.isVisuallyCrawling()) {
                bodyPitch = props.crawlingPitch();
                translation = props.crawlingTranslation();
            } else if (hasCachedGlideRotation) {
                glideRotation = cachedGlideRotation;
            }
        }

        float innerScale = MODEL_SCALE * cachedConfigModelScale;
        Vec3 worldOffset = transformEyePositionToWorldOffset(
                eyeBonePos, innerScale, cachedOuterScale, translation, bodyPitch, glideRotation, bodyYaw);
        return renderOrigin.add(worldOffset);
    }

    public static Vec3 getVanillaEyePosition(LivingEntity entity, float partialTick) {
        double px = Mth.lerp(partialTick, entity.xo, entity.getX());
        double py = Mth.lerp(partialTick, entity.yo, entity.getY()) + entity.getEyeHeight();
        double pz = Mth.lerp(partialTick, entity.zo, entity.getZ());
        return new Vec3(px, py, pz);
    }

    /** 计算“模型视角”模式下基于眼睛骨骼与前后/上下偏移的相机目标世界坐标。 */
    public static Vec3 computeModelEyeCameraPosition(Entity entity, float partialTick) {
        var prepared = eyeCameraFrame;
        if (prepared != null && prepared.player() == entity) return prepared.camera();
        Vec3 desired = getRotatedEyePosition(entity, partialTick).add(getCameraOffset(entity, partialTick));
        if (entity instanceof Player player && !player.isInWall()) {
            return FirstPersonCameraCollision.limit(player.level(), player, cameraCollisionAnchor(player, partialTick), desired);
        }
        return desired;
    }

    private static Vec3 getCameraOffset(Entity entity, float partialTick) {
        float originalYaw = entity.getViewYRot(partialTick);
        float originalPitch = entity.getViewXRot(partialTick);
        float lookPitchRad = originalPitch * Mth.DEG_TO_RAD;
        float lookYawRad = originalYaw * Mth.DEG_TO_RAD;
        float cosLookPitch = Mth.cos(lookPitchRad);
        float sinLookPitch = Mth.sin(lookPitchRad);
        float cosLookYaw = Mth.cos(lookYawRad);
        float sinLookYaw = Mth.sin(lookYawRad);
        RuntimeConfigPort runtimeConfig = RuntimeConfigPortHolder.get();

        double forwardOffset = runtimeConfig.getFirstPersonCameraForwardOffset();
        double verticalOffset = runtimeConfig.getFirstPersonCameraVerticalOffset();

        double rotatedY = verticalOffset * cosLookPitch - forwardOffset * sinLookPitch;
        double horizontalDist = verticalOffset * sinLookPitch + forwardOffset * cosLookPitch;

        return new Vec3(-sinLookYaw * horizontalDist, rotatedY, cosLookYaw * horizontalDist);
    }

    /** 仅当桌面第一人称实际移动了相机到模型眼睛骨骼时，启用原版 reach 距离校验。 */
    public static boolean shouldUseVanillaReachValidation(LivingEntity entity) {
        if (!shouldMoveCameraToEyeBone(entity)) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || !mc.player.getUUID().equals(entity.getUUID())) return false;
        return mc.options.getCameraType() == CameraType.FIRST_PERSON;
    }

    @SuppressWarnings("unchecked")
    private static Vec3 getEntityRenderOffset(Player player, float tickDelta) {
        if (player == null) {
            return Vec3.ZERO;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getEntityRenderDispatcher() != null) {
            EntityRenderer<? super Player> renderer = mc.getEntityRenderDispatcher().getRenderer(player);
            if (renderer != null) {
                return renderer.getRenderOffset(player, tickDelta).add(0.0,
                        com.shiroha.mmdskin.player.render.PlayerRenderHelper.crouchOriginCorrection(player), 0.0);
            }
        }
        return Vec3.ZERO;
    }

    public static Vec3 getVrCameraPosition(Entity entity, float partialTick) {
        if (!(entity instanceof Player player)) {
            return getRotatedEyePosition(entity, partialTick);
        }
        Vec3 headRenderPos = vrRuntimePort.getWorldRenderHeadPosition(player);
        if (headRenderPos == null) {
            return getRotatedEyePosition(entity, partialTick);
        }
        return headRenderPos;
    }

    public static void reset() {
        clearHeadConstraint();
        eyeCameraFrame = null;
        disableTrackedModel();
        activeDesktopFirstPerson = false;
        activeVrEyeCamera = false;
        trackedModelHandle = 0;
        cachedModelScale = 1.0f;
        cachedOuterScale = 1.0f;
        cachedConfigModelScale = 1.0f;
        cachedRenderProperties = ModelRenderProperties.DEFAULT;
        hasCachedGlideRotation = false;
        cachedSleepYawOffset = 180.0f;
        clearEyeBoneState();
        clearVrModelRootOffset();
        lastCameraPos = Vec3.ZERO;
    }

    private static void ensureActiveState() {
        if (!activeDesktopFirstPerson && !activeVrEyeCamera) return;

        boolean desktopFirstPerson = shouldRenderFirstPerson();
        boolean vrModelActive = isLocalVrMmdModelActive();
        boolean vrEyeCamera = vrModelActive && isVrFirstPersonRequested() && vrRuntimePort.isLocalPlayerEyePass();
        if (desktopFirstPerson || vrEyeCamera) return;

        if (vrModelActive) {
            activeDesktopFirstPerson = false;
            activeVrEyeCamera = false;
            lastCameraPos = Vec3.ZERO;
            return;
        }

        reset();
    }

    private static boolean isLocalVrMmdModelActive() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.player != null
                && vrRuntimePort.isLocalPlayerInVr()
                && MmdSkinRendererPlayerHelper.isUsingMmdModel(minecraft.player);
    }

    private static boolean isVrFirstPersonRequested() {
        return Minecraft.getInstance().options.getCameraType() == CameraType.FIRST_PERSON;
    }

    private static Vec3 fallbackRenderOrigin(Player player, float tickDelta) {
        Vec3 renderOrigin = vrRuntimePort.getRenderOrigin(player, tickDelta);
        if (renderOrigin != null) return renderOrigin;
        return new Vec3(
                Mth.lerp(tickDelta, player.xo, player.getX()),
                Mth.lerp(tickDelta, player.yo, player.getY()),
                Mth.lerp(tickDelta, player.zo, player.getZ())
        );
    }

    private static float fallbackBodyYawDegrees(Player player, float tickDelta) {
        float bodyYaw = vrRuntimePort.getBodyYawDegrees(player, tickDelta);
        if (Float.isFinite(bodyYaw)) return bodyYaw;
        return Mth.rotLerp(tickDelta, player.yBodyRotO, player.yBodyRot);
    }

    private static void updateVrModelRootOffset(Player player, float tickDelta) {
        if (player == null || !eyeBoneValid || !isLocalVrMmdModelActive()) return;
        Vec3 headRenderPos = vrRuntimePort.getWorldRenderHeadPosition(player);
        if (headRenderPos == null) return;
        Vec3 avatarEyePos = getRotatedEyePosition(player, tickDelta);
        double correctedY = Mth.clamp(vrModelRootOffset.y + (headRenderPos.y - avatarEyePos.y), -2.5d, 2.5d);
        vrModelRootOffset = new Vec3(0.0d, correctedY, 0.0d);
        vrModelRootOffsetValid = true;
    }

    private static void disableTrackedModel() {
        if (!activeDesktopFirstPerson || trackedModelHandle == 0) return;
        try {
            modelPort.setFirstPersonMode(trackedModelHandle, false);
        } catch (Exception e) {
            logger.warn("Failed to disable first-person mode for model {}", trackedModelHandle, e);
        }
    }

    private static void clearEyeBoneState() {
        eyeBonePos[0] = 0.0f;
        eyeBonePos[1] = 0.0f;
        eyeBonePos[2] = 0.0f;
        eyeBoneValid = false;
    }

    private static void clearVrModelRootOffset() {
        vrModelRootOffset = Vec3.ZERO;
        vrModelRootOffsetValid = false;
    }
}
