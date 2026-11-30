package com.shiroha.mmdskin.entity;

import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.render.entity.MobReplacementService;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/** Reconciles loaded living entities against save-local EntityTypeModelRules while preserving explicit per-entity bindings. */
public final class EntityTypeModelRuleService {
    public record ReconcileResult(int applied, int skippedExplicit) {}

    private EntityTypeModelRuleService() {}

    public static void reconcile(LivingEntity entity) {
        if (entity == null || entity instanceof ServerPlayer || MobReplacementService.isMaidEntity(entity)) {
            return;
        }
        if (!(entity.level() instanceof ServerLevel level) || !level.getServer().isSameThread()) {
            return;
        }
        if (ModelStateApi.hasExplicitState(entity)) {
            return;
        }
        ResourceLocation typeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        if (typeId == null) {
            return;
        }
        EntityTypeModelRules.Rule rule = EntityTypeModelRules.get(level.getServer()).getRule(typeId.toString());
        if (rule == null) {
            ModelStateApi.clearTypeRuleState(entity);
        } else {
            ModelStateApi.applyTypeRuleState(entity, rule.toState(), rule.revision());
        }
    }

    public static ReconcileResult refreshType(MinecraftServer server, String entityTypeId) {
        if (server == null || entityTypeId == null || entityTypeId.isBlank()) {
            return new ReconcileResult(0, 0);
        }
        EntityTypeModelRules.Rule rule = EntityTypeModelRules.get(server).getRule(entityTypeId);
        int applied = 0;
        int skippedExplicit = 0;
        for (ServerLevel level : server.getAllLevels()) {
            for (Entity entity : level.getAllEntities()) {
                if (!(entity instanceof LivingEntity living) || living instanceof ServerPlayer
                        || MobReplacementService.isMaidEntity(living)) {
                    continue;
                }
                ResourceLocation key = BuiltInRegistries.ENTITY_TYPE.getKey(living.getType());
                if (key == null || !entityTypeId.equals(key.toString())) {
                    continue;
                }
                if (ModelStateApi.hasExplicitState(living)) {
                    skippedExplicit++;
                    continue;
                }
                if (rule == null) {
                    if (ModelStateApi.clearTypeRuleState(living)) {
                        applied++;
                    }
                } else if (ModelStateApi.applyTypeRuleState(living, rule.toState(), rule.revision())) {
                    applied++;
                }
            }
        }
        return new ReconcileResult(applied, skippedExplicit);
    }
}
