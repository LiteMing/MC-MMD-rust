package com.shiroha.mmdskin.stage.client.sync;

import com.shiroha.mmdskin.bridge.runtime.NativeAnimationPort;
import com.shiroha.mmdskin.compat.maid.runtime.MaidMMDModelManager;
import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.entity.NearbyMmdEntities;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.player.model.PlayerModelResolver;
import com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.entity.MobReplacementService;
import com.shiroha.mmdskin.stage.client.StageClientRuntime;
import com.shiroha.mmdskin.stage.client.camera.port.StageFrameQueryPort;
import com.shiroha.mmdskin.stage.domain.model.StageDescriptor;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 文件职责：同步远端舞台动画到本地玩家模型并管理临时动画句柄。 */
public final class StageAnimSyncHelper {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final int MAX_RETRY_TICKS = 100;

    private final Map<UUID, RemoteStageBinding> remoteStageModels = new ConcurrentHashMap<>();
    private final Map<UUID, ManagedModel> stageEntityModels = new ConcurrentHashMap<>();
    private final Map<UUID, Long> stageEntityMotions = new LinkedHashMap<>();
    private final Map<String, Long> stageEntityMotionHandles = new HashMap<>();
    private final Map<UUID, PendingStageAnim> pendingAnims = new ConcurrentHashMap<>();
    private final StageFrameQueryPort frameQueryPort;
    private final NativeAnimationPort animationPort;
    private UUID remoteSessionId;
    private float stageEntityFrame;

    private record RemoteStageBinding(ManagedModel model, long motionHandle) {}

    private record PendingStageAnim(UUID playerUUID, StageDescriptor descriptor, int ticksWaited, Long startTime) {
        private PendingStageAnim nextTick() {
            return new PendingStageAnim(playerUUID, descriptor, ticksWaited + 1, startTime);
        }
    }

    public StageAnimSyncHelper(StageFrameQueryPort frameQueryPort, NativeAnimationPort animationPort) {
        this.frameQueryPort = Objects.requireNonNull(frameQueryPort, "frameQueryPort");
        this.animationPort = Objects.requireNonNull(animationPort, "animationPort");
    }

    public static StageAnimSyncHelper getInstance() {
        return StageClientRuntime.get().animSyncHelper();
    }

    public static void startStageAnim(Player player, StageDescriptor descriptor) {
        getInstance().start(player, descriptor);
    }

    public static void endStageAnim(Player player) {
        getInstance().end(player);
    }

    public static void endStageAnim(UUID playerUUID) {
        getInstance().end(playerUUID);
    }

    public static void syncAllRemoteStageFrame(float frame) {
        getInstance().syncRemoteFrame(frame);
    }

    public static void syncLocalStageFrame(float frame) {
        getInstance().syncLocalFrame(frame);
    }

    public static void onDisconnect() {
        getInstance().disconnect();
    }

    public void start(Player player, StageDescriptor descriptor) { start(player, descriptor, null); }

    public void start(Player player, StageDescriptor descriptor, Long startTime) {
        if (player == null || descriptor == null || !descriptor.isValid()) {
            return;
        }

        PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(player);
        if (resolved == null) {
            pendingAnims.put(player.getUUID(), new PendingStageAnim(player.getUUID(), descriptor.copy(), 0, startTime));
            LOGGER.info("[StageSync] Player model still loading for {}", player.getName().getString());
            return;
        }

        pendingAnims.remove(player.getUUID());
        applyStageAnim(player.getUUID(), resolved, descriptor, startTime);
    }

    public void remember(UUID owner, StageDescriptor descriptor, Long startTime) {
        if (descriptor != null && descriptor.isValid()) {
            pendingAnims.put(owner, new PendingStageAnim(owner, descriptor.copy(), 0, startTime));
        }
    }

    public void end(Player player) {
        if (player == null) {
            return;
        }
        end(player.getUUID(), player);
    }

    public void end(UUID playerUUID) {
        if (playerUUID == null) {
            return;
        }
        var level = Minecraft.getInstance().level;
        end(playerUUID, level == null ? null : level.getPlayerByUUID(playerUUID));
    }

    private void end(UUID playerUUID, Player player) {
        pendingAnims.remove(playerUUID);
        cleanupRemoteStageAnim(playerUUID, player);
    }

    public void tickPending() {
        synchronizeSession(StageClientRuntime.get().sessionService().getSessionId());
        updateStageEntityPerformers(stageEntityFrame);
        if (pendingAnims.isEmpty()) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }

        var iterator = pendingAnims.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            PendingStageAnim pending = entry.getValue();
            PendingStageAnim next = pending.nextTick();
            if (next.ticksWaited() > MAX_RETRY_TICKS) {
                LOGGER.warn("[StageSync] Timed out waiting for player model {}", pending.playerUUID());
                iterator.remove();
                continue;
            }

            Player player = minecraft.level.getPlayerByUUID(pending.playerUUID());
            if (player == null) {
                pendingAnims.put(pending.playerUUID(), next);
                continue;
            }

            PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(player);
            if (resolved != null) {
                iterator.remove();
                applyStageAnim(pending.playerUUID(), resolved, pending.descriptor(), pending.startTime());
            } else {
                pendingAnims.put(pending.playerUUID(), next);
            }
        }
    }

    public void synchronizeSession(UUID sessionId) {
        if (Objects.equals(remoteSessionId, sessionId)) return;
        remoteSessionId = sessionId;
        pendingAnims.clear();
        stopStageEntityPerformers();
        var level = Minecraft.getInstance().level;
        for (UUID playerId : remoteStageModels.keySet()) {
            cleanupRemoteStageAnim(playerId, level == null ? null : level.getPlayerByUUID(playerId));
        }
    }

    public void syncRemoteFrame(float frame) {
        if (remoteStageModels.isEmpty()) {
            return;
        }
        for (RemoteStageBinding binding : remoteStageModels.values()) {
            long modelHandle = binding.model().modelInstance().getModelHandle();
            if (modelHandle != 0L) {
                animationPort.seekLayer(modelHandle, 0, frame);
            }
        }
    }

    public void syncLocalFrame(float frame) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) {
            PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(minecraft.player);
            if (resolved != null && resolved.model().entityState().playStageAnim) {
                long modelHandle = resolved.model().modelInstance().getModelHandle();
                if (modelHandle != 0L) animationPort.seekLayer(modelHandle, 0, frame);
            }
        }
        stageEntityFrame = Math.max(0f, frame);
        for (ManagedModel model : stageEntityModels.values()) {
            long modelHandle = model.modelInstance().getModelHandle();
            if (modelHandle != 0L) animationPort.seekLayer(modelHandle, 0, stageEntityFrame);
        }
    }

    public synchronized List<UUID> startEntityPerformers(StageDescriptor descriptor, List<UUID> entityIds, float startFrame) {
        stopStageEntityPerformers();
        if (entityIds.isEmpty()) return List.of();
        File stageDir = new File(PathConstants.getStageAnimDir(), descriptor.getPackName());
        for (UUID entityId : entityIds) {
            String motionFile = descriptor.getEntityMotions().get(entityId.toString());
            if (!StageDescriptor.isMotionFileName(motionFile)) continue;
            long handle = stageEntityMotionHandles.computeIfAbsent(motionFile, name -> {
                File file = new File(stageDir, name);
                return file.isFile() ? loadAndMergeAnimations(stageDir, List.of(name)) : 0L;
            });
            if (handle != 0L) stageEntityMotions.put(entityId, handle);
        }
        stageEntityFrame = Math.max(0f, startFrame);
        updateStageEntityPerformers(stageEntityFrame);
        return List.copyOf(stageEntityMotions.keySet());
    }

    public synchronized float getEntityMaxFrame() {
        float maxFrame = 0f;
        for (long handle : stageEntityMotionHandles.values()) {
            if (handle != 0L) maxFrame = Math.max(maxFrame, animationPort.getAnimationMaxFrame(handle));
        }
        return maxFrame;
    }

    public synchronized void stopStageEntityPerformers() {
        for (ManagedModel model : stageEntityModels.values()) {
            MmdSkinRendererPlayerHelper.resetModelAnimationState(model);
        }
        stageEntityModels.clear();
        stageEntityMotions.clear();
        for (long handle : stageEntityMotionHandles.values()) {
            if (handle != 0L) animationPort.deleteAnimation(handle);
        }
        stageEntityMotionHandles.clear();
        stageEntityFrame = 0f;
    }

    public void disconnect() {
        remoteSessionId = null;
        pendingAnims.clear();
        stopStageEntityPerformers();
        for (UUID playerId : remoteStageModels.keySet()) {
            cleanupRemoteStageAnim(playerId, null);
        }
    }

    private void updateStageEntityPerformers(float frame) {
        if (stageEntityMotions.isEmpty()) return;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) return;

        Map<UUID, LivingEntity> loadedEntities = new HashMap<>();
        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (entity instanceof LivingEntity living && !(living instanceof Player) && living.isAlive()) {
                loadedEntities.put(living.getUUID(), living);
            }
        }

        for (var assignment : stageEntityMotions.entrySet()) {
            UUID entityId = assignment.getKey();
            LivingEntity entity = loadedEntities.get(entityId);
            if (entity == null) {
                resetStageEntityModel(entityId);
                continue;
            }
            long motionHandle = assignment.getValue();
            String modelName = NearbyMmdEntities.resolveModelName(entity, false);
            if (modelName == null) {
                resetStageEntityModel(entityId);
                continue;
            }
            ManagedModel model = resolveEntityModel(entity, modelName);
            if (model == null) continue;

            ManagedModel previous = stageEntityModels.get(entityId);
            if (previous != model) {
                resetStageEntityModel(entityId);
                MmdSkinRendererPlayerHelper.startStageAnimation(model, motionHandle);
                stageEntityModels.put(entityId, model);
            } else if (!model.entityState().playStageAnim) {
                MmdSkinRendererPlayerHelper.startStageAnimation(model, motionHandle);
            }
            long modelHandle = model.modelInstance().getModelHandle();
            if (modelHandle != 0L) animationPort.seekLayer(modelHandle, 0, frame);
        }
    }

    private ManagedModel resolveEntityModel(LivingEntity entity, String modelName) {
        if (MobReplacementService.isMaidEntity(entity)) {
            return MaidMMDModelManager.getModel(entity.getUUID());
        }
        return ClientRenderRuntime.get().modelRepository().acquire(ModelRequestKey.mob(entity, modelName));
    }

    private void resetStageEntityModel(UUID entityId) {
        ManagedModel previous = stageEntityModels.remove(entityId);
        if (previous != null) MmdSkinRendererPlayerHelper.resetModelAnimationState(previous);
    }

    private void applyStageAnim(UUID playerUUID, PlayerModelResolver.Result resolved, StageDescriptor descriptor, Long startTime) {
        var level = Minecraft.getInstance().level;
        cleanupRemoteStageAnim(playerUUID, level == null ? null : level.getPlayerByUUID(playerUUID));

        File stageDir = new File(PathConstants.getStageAnimDir(), descriptor.getPackName());
        if (!stageDir.exists() || !stageDir.isDirectory()) {
            LOGGER.warn("[StageSync] Missing local stage pack {}", descriptor.getPackName());
            return;
        }

        long mergedAnim = loadAndMergeAnimations(stageDir, descriptor.getMotionFiles());
        if (mergedAnim == 0L) {
            return;
        }

        ManagedModel modelData = resolved.model();
        long modelHandle = modelData.modelInstance().getModelHandle();
        MmdSkinRendererPlayerHelper.startStageAnimation(modelData, mergedAnim);

        remoteStageModels.put(playerUUID, new RemoteStageBinding(modelData, mergedAnim));

        if (frameQueryPort.isStagePresentationActive()) {
            animationPort.seekLayer(modelHandle, 0, frameQueryPort.getCurrentFrame());
        } else if (startTime != null && Minecraft.getInstance().level != null) {
            float frame = Math.max(0, Minecraft.getInstance().level.getGameTime() - startTime) * 1.5f;
            float end = animationPort.getAnimationMaxFrame(mergedAnim);
            if (end > 0) animationPort.seekLayer(modelHandle, 0, frame % end);
        }
    }

    private long loadAndMergeAnimations(File stageDir, List<String> motionFiles) {
        if (motionFiles == null || motionFiles.isEmpty()) {
            return 0L;
        }

        List<Long> loadedAnimations = new ArrayList<>();
        String firstFile = new File(stageDir, motionFiles.get(0)).getAbsolutePath();
        long mergedAnimation = animationPort.loadAnimation(0, firstFile);
        if (mergedAnimation == 0L) {
            LOGGER.warn("[StageSync] Failed to load motion {}", firstFile);
            return 0L;
        }
        loadedAnimations.add(mergedAnimation);

        for (int i = 1; i < motionFiles.size(); i++) {
            String filePath = new File(stageDir, motionFiles.get(i)).getAbsolutePath();
            long tempAnimation = animationPort.loadAnimation(0, filePath);
            if (tempAnimation != 0L) {
                animationPort.mergeAnimation(mergedAnimation, tempAnimation);
                loadedAnimations.add(tempAnimation);
            }
        }

        for (int i = 1; i < loadedAnimations.size(); i++) {
            animationPort.deleteAnimation(loadedAnimations.get(i));
        }

        return mergedAnimation;
    }

    private void cleanupRemoteStageAnim(UUID playerUUID, Player player) {
        RemoteStageBinding binding = remoteStageModels.remove(playerUUID);
        if (binding == null) return;
        try {
            if (binding.model().modelInstance().getModelHandle() != 0L) {
                MmdSkinRendererPlayerHelper.resetModelAnimationState(player, binding.model());
            }
        } finally {
            animationPort.deleteAnimation(binding.motionHandle());
        }
    }
}
