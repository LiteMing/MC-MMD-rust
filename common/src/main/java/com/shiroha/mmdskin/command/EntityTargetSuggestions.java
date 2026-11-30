package com.shiroha.mmdskin.command;

import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.render.entity.MobReplacementService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/** Shared entity target suggestion metadata, filtering, and crosshair-first ranking (inspired by OpenYSM). */
public final class EntityTargetSuggestions {
    public static final String TOOLTIP = "message.mmdskin.command.entity_target.tooltip";
    public static final String TOOLTIP_BOUND = "message.mmdskin.command.entity_target.tooltip_bound";
    public static final double NEARBY_UNBOUND_RADIUS = 48.0;
    public static final double NEARBY_BOUND_RADIUS = 128.0;
    public static final int MAX_CANDIDATES = 64;

    private static volatile Function<SuggestionsBuilder, Suggestions> clientCrosshairSuggester;
    private static volatile Supplier<String> clientCrosshairUuidSupplier;
    private static volatile Function<String, String> clientModelLookup;

    private EntityTargetSuggestions() {}

    public static void bindClientHooks(
            Function<SuggestionsBuilder, Suggestions> crosshairSuggester,
            Supplier<String> crosshairUuidSupplier,
            Function<String, String> modelLookup) {
        clientCrosshairSuggester = crosshairSuggester;
        clientCrosshairUuidSupplier = crosshairUuidSupplier;
        clientModelLookup = modelLookup;
    }

    public static Suggestions clientCrosshair(SuggestionsBuilder builder) {
        var hook = clientCrosshairSuggester;
        return hook == null ? builder.createOffset(builder.getStart()).build() : hook.apply(builder);
    }

    public static String clientCrosshairUuid() {
        var hook = clientCrosshairUuidSupplier;
        return hook == null ? "" : hook.get();
    }

    public static String lookupClientModelForTarget(String rawTarget) {
        var hook = clientModelLookup;
        return hook == null ? null : hook.apply(rawTarget);
    }

    public static boolean isUuid(String value) {
        if (value == null || value.length() != 36) return false;
        try {
            UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public static boolean isEligibleMobCandidate(Entity entity) {
        if (!(entity instanceof LivingEntity living) || entity.isRemoved()) return false;
        if (entity instanceof Player) return false;
        return !MobReplacementService.isMaidEntity(living);
    }

    public static boolean matchesEntityFilter(Entity entity, String prefixLower) {
        if (prefixLower == null || prefixLower.isEmpty()) return true;
        if (entity.getUUID().toString().toLowerCase(Locale.ROOT).startsWith(prefixLower)) return true;
        String name = entity.getName().getString().toLowerCase(Locale.ROOT);
        if (name.contains(prefixLower)) return true;
        var key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        return key != null && key.toString().toLowerCase(Locale.ROOT).contains(prefixLower);
    }

    public static Component tooltip(Entity entity, Vec3 origin, String boundModelId) {
        double distance = entity.position().distanceTo(origin);
        String name = entity.getName().getString();
        var key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        String typeId = key == null ? "unknown" : key.toString();
        String formattedDist = String.format(Locale.ROOT, "%.1f", distance);
        if (boundModelId != null && !boundModelId.isBlank()) {
            return Component.translatableWithFallback(
                    TOOLTIP_BOUND,
                    "%1$s · %2$s · %3$s m [MMD: %5$s]",
                    name, typeId, formattedDist, Double.toString(distance), boundModelId);
        }
        return Component.translatableWithFallback(
                TOOLTIP,
                "%s · %s · %s m",
                name, typeId, formattedDist, Double.toString(distance));
    }

    public static Component tooltip(Entity entity, Vec3 origin) {
        String boundModel = null;
        if (entity instanceof LivingEntity living) {
            ModelStateApi.State state = ModelStateApi.getState(living);
            if (state != null) {
                boundModel = state.modelId();
            }
        }
        return tooltip(entity, origin, boundModel);
    }

    static double distance(Suggestion suggestion) {
        if (!(suggestion.getTooltip() instanceof Component component)
                || !(component.getContents() instanceof TranslatableContents contents)) {
            return Double.NaN;
        }
        String key = contents.getKey();
        if ((!TOOLTIP.equals(key) && !TOOLTIP_BOUND.equals(key)) || contents.getArgs().length < 4) {
            return Double.NaN;
        }
        Object rawDistance = contents.getArgs()[3];
        if (rawDistance == null) {
            return Double.NaN;
        }
        String distanceText = rawDistance instanceof Component argComponent
                ? argComponent.getString()
                : rawDistance.toString();
        try {
            return Double.parseDouble(distanceText);
        } catch (NumberFormatException ignored) {
            return Double.NaN;
        }
    }

    public static Suggestions mergeCrosshair(String input, Suggestions remote, Suggestions crosshair) {
        if (crosshair == null || crosshair.isEmpty()) return remote;
        var unique = remote.getList().stream()
                .filter(server -> crosshair.getList().stream().noneMatch(local ->
                        server.getRange().equals(local.getRange()) && server.getText().equals(local.getText())))
                .toList();
        return Suggestions.merge(input, List.of(new Suggestions(remote.getRange(), unique), crosshair));
    }

    /** Ranks crosshair UUID first, then nearby entity UUIDs by exact distance, followed by other suggestions. */
    public static List<Suggestion> rank(List<Suggestion> vanilla, String crosshairUuid) {
        var ranked = new ArrayList<Suggestion>();
        var other = new ArrayList<Suggestion>();
        for (Suggestion suggestion : vanilla) {
            if (isUuid(suggestion.getText()) && Double.isFinite(distance(suggestion))) {
                ranked.add(suggestion);
            } else {
                other.add(suggestion);
            }
        }
        if (ranked.isEmpty()) return vanilla;
        ranked.sort(Comparator
                .<Suggestion, Boolean>comparing(value -> !value.getText().equals(crosshairUuid))
                .thenComparingDouble(EntityTargetSuggestions::distance)
                .thenComparing(Suggestion::getText));
        ranked.addAll(other);
        return ranked;
    }
}
