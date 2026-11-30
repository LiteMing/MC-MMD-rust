package com.shiroha.mmdskin.command;

import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.model.runtime.ScriptedModelStateClient;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.EntityHitResult;

/** Client-only crosshair entity target lookup and client-side bound-model lookup for command suggestions. */
public final class ClientEntityTargetSuggestions {
    private ClientEntityTargetSuggestions() {}

    public static void registerClientHooks() {
        EntityTargetSuggestions.bindClientHooks(
                ClientEntityTargetSuggestions::crosshair,
                ClientEntityTargetSuggestions::crosshairUuid,
                ClientEntityTargetSuggestions::lookupBoundModel);
    }

    public static String crosshairUuid() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || !(minecraft.hitResult instanceof EntityHitResult hit)) {
            return "";
        }
        Entity entity = hit.getEntity();
        if (entity.isRemoved() || !(entity instanceof LivingEntity)) {
            return "";
        }
        return entity.getUUID().toString();
    }

    public static Suggestions crosshair(SuggestionsBuilder input) {
        var builder = input.createOffset(input.getStart());
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null || !(minecraft.hitResult instanceof EntityHitResult hit)) {
            return builder.build();
        }
        Entity target = hit.getEntity();
        if (!(target instanceof LivingEntity) || target.isRemoved()) {
            return builder.build();
        }
        if (target.position().distanceToSqr(minecraft.player.position())
                > EntityTargetSuggestions.NEARBY_BOUND_RADIUS * EntityTargetSuggestions.NEARBY_BOUND_RADIUS) {
            return builder.build();
        }
        String prefix = builder.getRemainingLowerCase();
        if (EntityTargetSuggestions.matchesEntityFilter(target, prefix)) {
            ModelStateApi.State state = ScriptedModelStateClient.getState(target.getUUID());
            String boundModel = state == null ? null : state.modelId();
            builder.suggest(target.getUUID().toString(),
                    EntityTargetSuggestions.tooltip(target, minecraft.player.position(), boundModel));
        }
        return builder.build();
    }

    public static String lookupBoundModel(String rawTarget) {
        if (rawTarget != null && EntityTargetSuggestions.isUuid(rawTarget)) {
            try {
                ModelStateApi.State state = ScriptedModelStateClient.getState(UUID.fromString(rawTarget));
                if (state != null) {
                    return state.modelId();
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.hitResult instanceof EntityHitResult hit) {
            ModelStateApi.State state = ScriptedModelStateClient.getState(hit.getEntity().getUUID());
            if (state != null) {
                return state.modelId();
            }
        }
        return null;
    }
}
