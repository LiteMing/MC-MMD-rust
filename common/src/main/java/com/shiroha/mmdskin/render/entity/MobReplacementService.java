package com.shiroha.mmdskin.render.entity;

import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.model.runtime.ScriptedModelStateClient;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;

/**
 * 解析生物到 MMD 模型的替换映射：优先使用服务端指令/规则同步的状态，其次回退到本地配置。
 */
public final class MobReplacementService {

    private static final String IGNORED_ENTITY_TYPE = "";
    private static final ConcurrentHashMap<EntityType<?>, String> ENTITY_TYPE_ID_CACHE = new ConcurrentHashMap<>();

    private static final ClassValue<Boolean> MAID_CLASS_CACHE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            String className = type.getName();
            return className.contains("EntityMaid") || className.contains("touhoulittlemaid");
        }
    };

    private MobReplacementService() {
    }

    public static String getReplacementModelName(LivingEntity entity) {
        if (entity == null || isPlayerLike(entity) || isMaidEntity(entity)) {
            return null;
        }
        String scriptedModel = ScriptedModelStateClient.modelId(entity.getUUID());
        if (scriptedModel != null) {
            return scriptedModel;
        }

        String entityTypeKey = resolveEntityTypeKey(entity.getType());
        if (entityTypeKey.isEmpty()) {
            return null;
        }

        String modelName = ConfigManager.getMobModelReplacement(entityTypeKey);
        if (modelName == null || modelName.isBlank() || UIConstants.DEFAULT_MODEL_NAME.equals(modelName)) {
            return null;
        }

        return ModelCatalogEntry.findByFolderName(modelName) != null ? modelName : null;
    }

    public static boolean isMaidEntity(LivingEntity entity) {
        return entity != null && MAID_CLASS_CACHE.get(entity.getClass());
    }

    private static String resolveEntityTypeKey(EntityType<?> entityType) {
        if (entityType == null) {
            return IGNORED_ENTITY_TYPE;
        }
        String cached = ENTITY_TYPE_ID_CACHE.get(entityType);
        if (cached != null) {
            return cached;
        }
        ResourceLocation entityTypeId = BuiltInRegistries.ENTITY_TYPE.getKey(entityType);
        String resolved = (entityTypeId == null || MobReplacementTargets.isMaidType(entityTypeId))
                ? IGNORED_ENTITY_TYPE
                : entityTypeId.toString();
        ENTITY_TYPE_ID_CACHE.putIfAbsent(entityType, resolved);
        return resolved;
    }

    private static boolean isPlayerLike(LivingEntity entity) {
        return entity.getType() == EntityType.PLAYER;
    }
}
