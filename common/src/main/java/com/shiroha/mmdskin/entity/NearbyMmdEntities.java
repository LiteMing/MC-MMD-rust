package com.shiroha.mmdskin.entity;

import com.shiroha.mmdskin.compat.maid.runtime.MaidMMDModelManager;
import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import com.shiroha.mmdskin.render.entity.MobReplacementService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

public final class NearbyMmdEntities {
    private static final double RANGE = 32.0;

    private NearbyMmdEntities() {
    }

    public static List<ModelEntityTarget> scan(boolean includeUnbound) {
        return scan(includeUnbound, RANGE);
    }

    public static List<ModelEntityTarget> scan(boolean includeUnbound, double range) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null) return List.of();

        var player = minecraft.player;
        List<ModelEntityTarget> targets = new ArrayList<>();
        for (LivingEntity entity : minecraft.level.getEntitiesOfClass(
                LivingEntity.class,
                player.getBoundingBox().inflate(range),
                LivingEntity::isAlive)) {
            boolean localPlayer = entity.getUUID().equals(player.getUUID());
            String modelName = resolveModelName(entity, localPlayer);
            if (!includeUnbound && modelName == null) continue;
            targets.add(new ModelEntityTarget(
                    entity.getId(),
                    entity.getUUID(),
                    entity.getDisplayName().getString(),
                    modelName,
                    entity instanceof Player,
                    localPlayer,
                    entity.distanceToSqr(player)));
        }
        targets.sort(Comparator
                .comparing(ModelEntityTarget::localPlayer).reversed()
                .thenComparingDouble(ModelEntityTarget::distanceSquared)
                .thenComparing(ModelEntityTarget::displayName, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(targets);
    }

    public static String resolveModelName(LivingEntity entity) {
        return resolveModelName(entity, entity == Minecraft.getInstance().player);
    }

    public static String resolveModelName(LivingEntity entity, boolean localPlayer) {
        if (entity instanceof Player player) {
            String modelName = PlayerModelSyncService.getPlayerModel(
                    player.getUUID(), player.getName().getString(), localPlayer);
            return isMmdModel(modelName) ? modelName : null;
        }
        String modelName = MobReplacementService.isMaidEntity(entity)
                ? MaidMMDModelManager.getBindingModelName(entity.getUUID())
                : MobReplacementService.getReplacementModelName(entity);
        return isMmdModel(modelName) ? modelName : null;
    }

    private static boolean isMmdModel(String modelName) {
        return modelName != null && !modelName.isBlank()
                && !UIConstants.DEFAULT_MODEL_NAME.equals(modelName);
    }
}
