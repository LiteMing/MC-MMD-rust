package com.shiroha.mmdskin.render.pipeline;

import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.bridge.runtime.NativeRuntimeBridgeHolder;
import com.shiroha.mmdskin.model.runtime.ModelSubjectKind;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.model.port.ModelRepositoryPort;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.player.model.PlayerModelResolver;
import com.shiroha.mmdskin.player.render.InventoryRenderHelper;
import com.shiroha.mmdskin.player.render.PlayerModelRenderCoordinator;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.entity.EntityAnimationResolver;
import com.shiroha.mmdskin.render.policy.RenderPriorityService;
import com.shiroha.mmdskin.render.policy.WorldRenderPolicy;
import com.shiroha.mmdskin.render.scene.MutableRenderPose;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * 文件职责：在每帧世界渲染前收集近期可见的 GPU 蒙皮 MMD 模型，
 * 统一同步状态后提交 Rust Rayon 多核并行批量更新（动画 + Bullet3 物理），
 * 避免多个角色在 Render 线程串行步进物理导致帧率雪崩。
 */
public final class WorldModelBatchUpdater {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final long RECENT_RENDER_MAX_AGE_FRAMES = 2L;
    private static final int INITIAL_CAPACITY = 16;

    private static final List<RenderPriorityService.PrioritizedModelTarget> TARGET_SCRATCH = new ArrayList<>();
    private static final MutableRenderPose POSE_SCRATCH = new MutableRenderPose();

    private static long lastBatchFrame = Long.MIN_VALUE;
    private static long[] handleBuf = new long[INITIAL_CAPACITY];
    private static float[] dtBuf = new float[INITIAL_CAPACITY];
    private static float[] fpsCapBuf = new float[INITIAL_CAPACITY];
    private static byte[] cpuSkinningBuf = new byte[INITIAL_CAPACITY];
    private static BaseModelInstance[] instanceBuf = new BaseModelInstance[INITIAL_CAPACITY];

    private WorldModelBatchUpdater() {
    }

    public static void prepareWorldFrame(float partialTick) {
        if (IrisCompat.isRenderingShadows() || InventoryRenderHelper.isRenderingPreview()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null || minecraft.isPaused()) {
            return;
        }

        RenderPriorityService priorityService = RenderPriorityService.get();
        long frame = priorityService.currentFrameIndex();
        if (frame == lastBatchFrame) {
            return;
        }
        lastBatchFrame = frame;

        ClientRenderRuntime runtime = ClientRenderRuntime.get();
        if (runtime == null) {
            return;
        }
        ModelRepositoryPort repository = runtime.modelRepository();
        NativeRenderBackendPort backendPort = NativeRuntimeBridgeHolder.get();
        if (repository == null || backendPort == null) {
            return;
        }

        long prevWaitTimer = RenderPerformanceProfiler.get().startTimer();
        try {
            backendPort.awaitBatchUpdates();
        } finally {
            RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_NATIVE_MODEL_UPDATE, prevWaitTimer);
        }
        priorityService.snapshotVisibleTargets(TARGET_SCRATCH);
        if (TARGET_SCRATCH.isEmpty()) {
            return;
        }

        int batchCount = 0;
        for (int i = 0; i < TARGET_SCRATCH.size(); i++) {
            RenderPriorityService.PrioritizedModelTarget target = TARGET_SCRATCH.get(i);
            Entity entity = target.entity();
            if (!(entity instanceof LivingEntity living)) {
                continue;
            }

            try {
                ManagedModel managed = resolveLoadedModel(repository, living, target);
                if (managed == null || !(managed.modelInstance() instanceof BaseModelInstance base)) {
                    continue;
                }
                if (!base.supportsBatchAnimationUpdate()
                        || !base.isModelReady()
                        || !base.wasRenderedInWorldRecently(frame, RECENT_RENDER_MAX_AGE_FRAMES)
                        || base.isUpdatedForFrame(frame)) {
                    continue;
                }

                long modelHandle = base.getModelHandle();
                if (modelHandle == 0L || containsHandle(handleBuf, batchCount, modelHandle)) {
                    continue;
                }

                POSE_SCRATCH.reset();
                RenderScene scene;
                if (living instanceof AbstractClientPlayer player) {
                    scene = PlayerModelRenderCoordinator.prepareWorldStateForBatch(
                            player, managed, target.modelName(), target.localPlayer(), partialTick, frame, POSE_SCRATCH);
                } else {
                    EntityAnimationResolver.resolve(living, managed, living.getYRot(), partialTick, POSE_SCRATCH);
                    scene = RenderScene.WORLD;
                }

                WorldRenderPolicy.Decision decision = WorldRenderPolicy.get().resolve(modelHandle, living);
                base.applyWorldPhysicsState(decision.physicsEnabled());
                if (!decision.shouldUpdate()) {
                    continue;
                }

                boolean stagePlaying = MMDCameraController.getInstance().isStagePlayingModel(modelHandle);
                long syncTimer = RenderPerformanceProfiler.get().startTimer();
                base.syncModelMorphPreview(living);
                LivingEntityModelStateHelper.syncModelState(
                        modelHandle,
                        living,
                        POSE_SCRATCH.bodyYaw,
                        partialTick,
                        scene,
                        base.getModelName(),
                        stagePlaying,
                        base.isVrActive(),
                        POSE_SCRATCH.rotation());
                RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_LIVING_STATE_SYNC, syncTimer);

                float deltaTime = base.consumeBatchDeltaTime(frame);
                if (deltaTime <= 0.0f) {
                    continue;
                }

                ensureCapacity(batchCount + 1);
                handleBuf[batchCount] = modelHandle;
                dtBuf[batchCount] = deltaTime;
                fpsCapBuf[batchCount] = RenderPriorityService.resolvePhysicsFpsCap(target.localPlayer(), target.distanceSq());
                cpuSkinningBuf[batchCount] = (byte) (base.usesCpuSkinningForBatch() ? 1 : 0);
                instanceBuf[batchCount] = base;
                batchCount++;
            } catch (Exception e) {
                LOGGER.debug("Skipping entity {} in parallel batch pre-update", entity.getUUID(), e);
            }
        }

        if (batchCount <= 0) {
            return;
        }

        long updateTimer = RenderPerformanceProfiler.get().startTimer();
        try {
            backendPort.beginBatchUpdateModels(handleBuf, dtBuf, fpsCapBuf, cpuSkinningBuf, batchCount);
        } finally {
            RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_NATIVE_MODEL_UPDATE, updateTimer);
        }

        for (int i = 0; i < batchCount; i++) {
            instanceBuf[i].markBatchUpdated(frame);
            instanceBuf[i] = null;
        }
    }

    public static void finishWorldFrame() {
        if (IrisCompat.isRenderingShadows() || InventoryRenderHelper.isRenderingPreview()) {
            return;
        }
        NativeRenderBackendPort backendPort = NativeRuntimeBridgeHolder.get();
        if (backendPort != null) {
            long waitTimer = RenderPerformanceProfiler.get().startTimer();
            try {
                backendPort.awaitBatchUpdates();
            } finally {
                RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_NATIVE_MODEL_UPDATE, waitTimer);
            }
        }
    }

    private static ManagedModel resolveLoadedModel(ModelRepositoryPort repository,
                                                   LivingEntity living,
                                                   RenderPriorityService.PrioritizedModelTarget target) {
        if (living instanceof AbstractClientPlayer player) {
            boolean allowed = target.localPlayer()
                    ? ConfigManager.isOwnPlayerMmdRenderingEnabled()
                    : ConfigManager.isOtherPlayersMmdRenderingEnabled();
            if (!allowed) {
                return null;
            }
            ModelRequestKey key = new ModelRequestKey(
                    ModelSubjectKind.PLAYER, PlayerModelResolver.getCacheKey(player), target.modelName());
            return repository.findLoaded(key);
        }
        return repository.findLoaded(ModelRequestKey.mob(living, target.modelName()));
    }

    private static boolean containsHandle(long[] handles, int count, long targetHandle) {
        for (int i = 0; i < count; i++) {
            if (handles[i] == targetHandle) {
                return true;
            }
        }
        return false;
    }

    private static void ensureCapacity(int required) {
        if (required <= handleBuf.length) {
            return;
        }
        int next = Math.max(required, handleBuf.length * 2);
        handleBuf = Arrays.copyOf(handleBuf, next);
        dtBuf = Arrays.copyOf(dtBuf, next);
        fpsCapBuf = Arrays.copyOf(fpsCapBuf, next);
        cpuSkinningBuf = Arrays.copyOf(cpuSkinningBuf, next);
        instanceBuf = Arrays.copyOf(instanceBuf, next);
    }
}
