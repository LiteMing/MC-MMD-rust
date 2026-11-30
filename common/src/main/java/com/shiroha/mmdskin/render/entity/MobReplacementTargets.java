package com.shiroha.mmdskin.render.entity;

import java.util.Comparator;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;

/**
 * 可用于 MMD 替换的生物目标列表（支持原版及模组生物，排除玩家与车万女仆）。
 */
public final class MobReplacementTargets {

    private static volatile List<Target> cachedTargets;
    private static volatile int cachedRegistrySize = -1;

    private MobReplacementTargets() {
    }

    public static List<Target> all() {
        int currentSize = BuiltInRegistries.ENTITY_TYPE.size();
        List<Target> snapshot = cachedTargets;
        if (snapshot != null && cachedRegistrySize == currentSize) {
            return snapshot;
        }
        List<Target> built = BuiltInRegistries.ENTITY_TYPE.stream()
            .filter(MobReplacementTargets::isSupported)
            .map(entityType -> new Target(
                BuiltInRegistries.ENTITY_TYPE.getKey(entityType),
                entityType,
                entityType.getDescription()))
            .sorted(Comparator
                .<Target, Boolean>comparing(target -> !"minecraft".equals(target.entityTypeId().getNamespace()))
                .thenComparing(target -> target.entityTypeId().toString()))
            .toList();
        cachedTargets = built;
        cachedRegistrySize = currentSize;
        return built;
    }

    public static boolean isSupported(EntityType<?> entityType) {
        if (entityType == null || entityType == EntityType.PLAYER) {
            return false;
        }
        ResourceLocation entityTypeId = BuiltInRegistries.ENTITY_TYPE.getKey(entityType);
        if (entityTypeId == null || isMaidType(entityTypeId)) {
            return false;
        }
        return DefaultAttributes.hasSupplier(entityType) || entityType.getCategory() != MobCategory.MISC;
    }

    public static boolean isMaidType(ResourceLocation entityTypeId) {
        return entityTypeId != null
            && "touhou_little_maid".equals(entityTypeId.getNamespace())
            && "maid".equals(entityTypeId.getPath());
    }

    public record Target(ResourceLocation entityTypeId, EntityType<?> entityType, Component displayName) {
    }
}
