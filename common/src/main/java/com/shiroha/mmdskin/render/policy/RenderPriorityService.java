package com.shiroha.mmdskin.render.policy;

import com.shiroha.mmdskin.stage.client.StageActorPlacement;

import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import com.shiroha.mmdskin.render.entity.MobReplacementService;
import com.shiroha.mmdskin.render.pipeline.RenderPerformanceProfiler;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/** 文件职责：基于可见性与距离预算决定渲染更新优先级。 */
public final class RenderPriorityService {
    private static final RenderPriorityService INSTANCE = new RenderPriorityService();
    private final RenderPerformanceConfig config = ConfigManagerRenderPerformanceConfig.get();

    private final ConcurrentMap<Long, Long> lastAnimationUpdateFrameByModel = new ConcurrentHashMap<>();
    private final Set<UUID> prioritizedVisibleEntities = new HashSet<>();
    private final Set<UUID> prioritizedPhysicsEntities = new HashSet<>();

    private final Set<UUID> clothCollisionPlayers = new HashSet<>();
    private final List<PrioritizedModelTarget> prioritizedVisibleTargets = new ArrayList<>();

    private long currentFrameKey = Long.MIN_VALUE;
    private long currentFrameIndex = 0L;
    private int visibleModelsThisFrame = 0;
    private int physicsModelsThisFrame = 0;

    private RenderPriorityService() {
    }

    public static RenderPriorityService get() {
        return INSTANCE;
    }

    public synchronized long currentFrameIndex() {
        beginWorldFrame();
        return currentFrameIndex;
    }

    public synchronized void beginWorldFrame() {
        long nextFrameKey = computeFrameKey();
        if (nextFrameKey == currentFrameKey) {
            return;
        }

        if (currentFrameKey != Long.MIN_VALUE) {
            RenderPerformanceProfiler.get().completeFrame(visibleModelsThisFrame, physicsModelsThisFrame);
        }

        currentFrameKey = nextFrameKey;
        currentFrameIndex++;
        rebuildPrioritySets();
    }

    public synchronized boolean shouldUsePlayerModel(AbstractClientPlayer player) {
        beginWorldFrame();
        if (player == null) {
            return false;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null && minecraft.player.getUUID().equals(player.getUUID())) {
            return true;
        }
        return prioritizedVisibleEntities.contains(player.getUUID());
    }

    public synchronized boolean shouldUseMobReplacement(LivingEntity entity) {
        beginWorldFrame();
        return entity != null && prioritizedVisibleEntities.contains(entity.getUUID());
    }

    public boolean shouldUpdateAnimation(long modelHandle, double distanceSq, boolean localPlayer) {
        if (localPlayer) {
            lastAnimationUpdateFrameByModel.put(modelHandle, currentFrameIndex);
            return true;
        }

        int updateInterval = resolveAnimationUpdateInterval(distanceSq);
        if (updateInterval <= 1) {
            lastAnimationUpdateFrameByModel.put(modelHandle, currentFrameIndex);
            return true;
        }

        Long lastFrame = lastAnimationUpdateFrameByModel.get(modelHandle);
        if (lastFrame == null || currentFrameIndex - lastFrame >= updateInterval) {
            lastAnimationUpdateFrameByModel.put(modelHandle, currentFrameIndex);
            return true;
        }

        return false;
    }

    public synchronized boolean shouldEnablePhysics(Entity entity, boolean localPlayer) {
        beginWorldFrame();
        if (!config.isPhysicsEnabled()) {
            return false;
        }
        if (localPlayer) {
            return true;
        }
        return entity != null && prioritizedPhysicsEntities.contains(entity.getUUID());
    }

    public synchronized boolean shouldUseWorldClothCollision(AbstractClientPlayer player) {
        beginWorldFrame();
        return clothCollisionPlayers.contains(player.getUUID());
    }

    public synchronized void snapshotVisibleTargets(List<PrioritizedModelTarget> out) {
        beginWorldFrame();
        out.clear();
        out.addAll(prioritizedVisibleTargets);
    }

    /** 距离物理步频 LOD：本地玩家及 8 格内保持配置步频，更远的非本地角色平滑限制在 60Hz 以避免 120Hz 多子步雪崩。 */
    public static float resolvePhysicsFpsCap(boolean localPlayer, double distanceSq) {
        if (localPlayer || distanceSq <= 64.0d) {
            return 0.0f;
        }
        return 60.0f;
    }

    public double distanceSqToCamera(Entity entity, boolean localPlayer) {
        if (entity == null || localPlayer) {
            return 0.0d;
        }

        Minecraft minecraft = Minecraft.getInstance();
        Entity cameraEntity = minecraft.getCameraEntity();
        var origin = StageActorPlacement.origin(entity);
        if (origin != null) {
            return minecraft.gameRenderer.getMainCamera().getPosition().distanceToSqr(origin.x(), origin.y(), origin.z());
        }
        if (cameraEntity == null) {
            return 0.0d;
        }

        return entity.distanceToSqr(cameraEntity);
    }

    private int resolveAnimationUpdateInterval(double distanceSq) {
        double mediumDistance = config.getAnimationLodMediumDistance();
        double farDistance = config.getAnimationLodFarDistance();
        double mediumSq = mediumDistance * mediumDistance;
        double farSq = farDistance * farDistance;

        if (distanceSq <= mediumSq) {
            return 1;
        }
        if (distanceSq <= farSq) {
            return config.getAnimationLodMediumUpdateInterval();
        }
        return config.getAnimationLodFarUpdateInterval();
    }

    private long computeFrameKey() {
        Minecraft minecraft = Minecraft.getInstance();
        long gameTime = minecraft.level != null ? minecraft.level.getGameTime() : 0L;
        long frameTimeBits = Float.floatToRawIntBits(minecraft.getFrameTime()) & 0xffffffffL;
        return (gameTime << 32) ^ frameTimeBits;
    }

    private void rebuildPrioritySets() {
        prioritizedVisibleEntities.clear();
        prioritizedPhysicsEntities.clear();
        clothCollisionPlayers.clear();
        prioritizedVisibleTargets.clear();
        visibleModelsThisFrame = 0;
        physicsModelsThisFrame = 0;

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }

        List<PrioritizedEntity> candidates = new ArrayList<>();

        for (AbstractClientPlayer player : minecraft.level.players()) {
            boolean localPlayer = minecraft.player != null && minecraft.player.getUUID().equals(player.getUUID());
            String selectedModel = resolvePlayerModelName(player, localPlayer);
            if (selectedModel != null) {
                candidates.add(new PrioritizedEntity(player, selectedModel, distanceSqToCamera(player, localPlayer), localPlayer));
            }
        }

        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (entity instanceof LivingEntity living && !(entity instanceof AbstractClientPlayer)) {
                String replacementModel = MobReplacementService.getReplacementModelName(living);
                if (replacementModel != null) {
                    candidates.add(new PrioritizedEntity(living, replacementModel, distanceSqToCamera(living, false), false));
                }
            }
        }

        candidates.sort(Comparator
                .comparing(PrioritizedEntity::localPlayer).reversed()
                .thenComparingDouble(PrioritizedEntity::distanceSq));

        int visibleCap = config.getMaxVisibleModelsPerFrame();
        int physicsCap = config.getMaxPhysicsModelsPerFrame();
        double physicsDistance = config.getPhysicsLodMaxDistance();
        double physicsDistanceSq = physicsDistance * physicsDistance;

        for (PrioritizedEntity candidate : candidates) {
            Entity entity = candidate.entity();
            UUID uuid = entity.getUUID();
            boolean visible = candidate.localPlayer() || visibleCap <= 0 || prioritizedVisibleEntities.size() < visibleCap;
            if (visible) {
                prioritizedVisibleEntities.add(uuid);
            }

            boolean physicsAllowed = false;
            if (config.isPhysicsEnabled()) {
                if (candidate.localPlayer()) {
                    prioritizedPhysicsEntities.add(uuid);
                    physicsAllowed = true;
                } else if ((physicsDistance <= 0.0d || candidate.distanceSq() <= physicsDistanceSq)
                        && (physicsCap <= 0 || prioritizedPhysicsEntities.size() < physicsCap)) {
                    prioritizedPhysicsEntities.add(uuid);
                    physicsAllowed = true;
                }
            }

            if (visible) {
                prioritizedVisibleTargets.add(new PrioritizedModelTarget(
                        entity, candidate.modelName(), candidate.distanceSq(), candidate.localPlayer(), physicsAllowed));
            }
        }

        if (ConfigManager.isWorldClothCollisionEnabled()) {
            var camera = minecraft.gameRenderer.getMainCamera().getPosition();
            for (PrioritizedEntity candidate : candidates) {
                Entity entity = candidate.entity();
                if (!(entity instanceof AbstractClientPlayer) || !entity.isAlive() || clothCollisionPlayers.size() >= 3) continue;
                UUID id = entity.getUUID();
                if (candidate.localPlayer() || (entity.distanceToSqr(camera) < 64.0
                        && prioritizedVisibleEntities.contains(id) && prioritizedPhysicsEntities.contains(id))) {
                    clothCollisionPlayers.add(id);
                }
            }
        }

        visibleModelsThisFrame = prioritizedVisibleEntities.size();
        physicsModelsThisFrame = prioritizedPhysicsEntities.size();
    }

    private String resolvePlayerModelName(AbstractClientPlayer player, boolean localPlayer) {
        if (player == null || player.isSpectator()) {
            return null;
        }

        String selectedModel = PlayerModelSyncService.getPlayerModel(player.getUUID(), player.getName().getString(), localPlayer);
        if (selectedModel == null || selectedModel.isBlank() || UIConstants.DEFAULT_MODEL_NAME.equals(selectedModel)) {
            return null;
        }
        return selectedModel;
    }

    public record PrioritizedModelTarget(Entity entity, String modelName, double distanceSq,
                                         boolean localPlayer, boolean physicsEnabled) {
    }

    private record PrioritizedEntity(Entity entity, String modelName, double distanceSq, boolean localPlayer) {
    }
}
