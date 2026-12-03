package com.shiroha.mmdskin.command;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.shiroha.mmdskin.MmdSkin;
import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanMood;
import com.shiroha.mmdskin.asset.catalog.AnimationInfo;
import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.entity.EntityTypeModelRules;
import com.shiroha.mmdskin.render.entity.MobReplacementTargets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.synchronization.SuggestionProviders;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/** Brigadier suggestion providers for /mmdskin entity targets, models, animations, and entity types. */
public final class MmdSkinCommandSuggestions {
    private static final long ANIM_CACHE_TTL_MS = 5_000L;
    private static final Map<String, AnimCacheEntry> ANIM_CACHE = new ConcurrentHashMap<>();

    private record AnimCacheEntry(List<AnimationInfo> animations, long timestamp) {}

    private MmdSkinCommandSuggestions() {}

    public static final SuggestionProvider<CommandSourceStack> ENTITY_TARGETS = SuggestionProviders.register(
            new ResourceLocation(MmdSkin.MOD_ID, "entity_targets"),
            MmdSkinCommandSuggestions::suggestEntityTargets);

    public static final SuggestionProvider<CommandSourceStack> MODEL_IDS = SuggestionProviders.register(
            new ResourceLocation(MmdSkin.MOD_ID, "models"),
            (ctx, builder) -> suggestModels(builder));

    public static final SuggestionProvider<CommandSourceStack> ANIMATION_IDS = SuggestionProviders.register(
            new ResourceLocation(MmdSkin.MOD_ID, "animations"),
            MmdSkinCommandSuggestions::suggestAnimations);

    public static final SuggestionProvider<CommandSourceStack> ENTITY_TYPE_IDS = SuggestionProviders.register(
            new ResourceLocation(MmdSkin.MOD_ID, "entity_types"),
            (ctx, builder) -> suggestEntityTypes(builder));

    public static final SuggestionProvider<CommandSourceStack> BOUND_ENTITY_TYPE_IDS = SuggestionProviders.register(
            new ResourceLocation(MmdSkin.MOD_ID, "bound_entity_types"),
            MmdSkinCommandSuggestions::suggestBoundEntityTypes);

    public static final SuggestionProvider<CommandSourceStack> MOOD_IDS = SuggestionProviders.register(
            new ResourceLocation(MmdSkin.MOD_ID, "dh_moods"),
            (ctx, builder) -> {
                String q = builder.getRemainingLowerCase();
                for (String mood : DigitalHumanMood.canonicalNames()) {
                    if (q.isEmpty() || mood.startsWith(q) || mood.contains(q)) {
                        builder.suggest(mood);
                    }
                }
                return builder.buildFuture();
            });

    /** Forces static initialization so SuggestionProviders are registered identically on client and server. */
    public static void register() {
        // Static fields above register the SuggestionProviders.
    }

    public static void invalidateAnimationCache() {
        ANIM_CACHE.clear();
    }

    private static CompletableFuture<Suggestions> suggestEntityTargets(
            CommandContext<? extends SharedSuggestionProvider> ctx,
            SuggestionsBuilder builder) {
        var vanilla = EntityArgument.entities().listSuggestions(ctx, builder.createOffset(builder.getStart()));
        String prefix = builder.getRemainingLowerCase();
        if (prefix.startsWith("@")) {
            return vanilla;
        }

        CompletableFuture<Suggestions> nearby;
        if (ctx.getSource() instanceof CommandSourceStack source) {
            var candidates = new ArrayList<Entity>();
            double unboundRadiusSqr = EntityTargetSuggestions.NEARBY_UNBOUND_RADIUS * EntityTargetSuggestions.NEARBY_UNBOUND_RADIUS;
            double boundRadiusSqr = EntityTargetSuggestions.NEARBY_BOUND_RADIUS * EntityTargetSuggestions.NEARBY_BOUND_RADIUS;
            for (Entity entity : source.getLevel().getAllEntities()) {
                if (!EntityTargetSuggestions.isEligibleMobCandidate(entity)) {
                    continue;
                }
                double distSqr = entity.position().distanceToSqr(source.getPosition());
                boolean bound = ModelStateApi.isBound(entity);
                if (distSqr > (bound ? boundRadiusSqr : unboundRadiusSqr)) {
                    continue;
                }
                if (EntityTargetSuggestions.matchesEntityFilter(entity, prefix)) {
                    candidates.add(entity);
                }
            }
            candidates.sort(Comparator.comparingDouble(entity -> entity.position().distanceToSqr(source.getPosition())));
            var uuidBuilder = builder.createOffset(builder.getStart());
            candidates.stream().limit(EntityTargetSuggestions.MAX_CANDIDATES).forEach(entity ->
                    uuidBuilder.suggest(entity.getUUID().toString(),
                            EntityTargetSuggestions.tooltip(entity, source.getPosition())));
            nearby = uuidBuilder.buildFuture();
        } else {
            nearby = ctx.getSource().customSuggestion(ctx).thenApply(remote ->
                    EntityTargetSuggestions.mergeCrosshair(
                            builder.getInput(),
                            remote,
                            EntityTargetSuggestions.clientCrosshair(builder)));
        }

        return vanilla.thenCombine(nearby, (local, remote) -> {
            var uniqueLocal = local.getList().stream()
                    .filter(value -> !EntityTargetSuggestions.isUuid(value.getText()))
                    .filter(value -> remote.getList().stream().noneMatch(candidate ->
                            candidate.getRange().equals(value.getRange())
                                    && candidate.getText().equals(value.getText())))
                    .toList();
            return Suggestions.merge(builder.getInput(), List.of(remote, new Suggestions(local.getRange(), uniqueLocal)));
        });
    }

    private static CompletableFuture<Suggestions> suggestModels(SuggestionsBuilder builder) {
        List<ModelCatalogEntry> models = ModelCatalogEntry.scanModels();
        List<QuotedCandidate> candidates = new ArrayList<>(models.size());
        for (ModelCatalogEntry entry : models) {
            Component tooltip = Component.literal(entry.getDisplayName() + " · " + entry.getFormatDescription()
                    + " · " + entry.getFormattedSize());
            candidates.add(new QuotedCandidate(entry.getFolderName(), tooltip));
        }
        return suggestQuotedCandidates(candidates, builder);
    }

    private static CompletableFuture<Suggestions> suggestAnimations(
            CommandContext<? extends SharedSuggestionProvider> ctx,
            SuggestionsBuilder builder) {
        String modelName = resolveContextModelName(ctx);
        List<AnimationInfo> animations = getCachedAnimations(modelName);
        Map<String, QuotedCandidate> unique = new LinkedHashMap<>();
        for (AnimationInfo info : animations) {
            unique.putIfAbsent(info.getAnimName(), new QuotedCandidate(
                    info.getAnimName(),
                    Component.literal(info.getSourceDescription())));
        }
        return suggestQuotedCandidates(new ArrayList<>(unique.values()), builder);
    }

    private static CompletableFuture<Suggestions> suggestEntityTypes(SuggestionsBuilder builder) {
        String query = builder.getRemainingLowerCase();
        List<MobReplacementTargets.Target> prefixMatches = new ArrayList<>();
        List<MobReplacementTargets.Target> substringMatches = new ArrayList<>();
        for (MobReplacementTargets.Target target : MobReplacementTargets.all()) {
            String fullId = target.entityTypeId().toString().toLowerCase(Locale.ROOT);
            String path = target.entityTypeId().getPath().toLowerCase(Locale.ROOT);
            if (query.isEmpty() || fullId.startsWith(query) || path.startsWith(query)) {
                prefixMatches.add(target);
            } else if (fullId.contains(query)) {
                substringMatches.add(target);
            }
        }
        var out = builder.createOffset(builder.getStart());
        for (MobReplacementTargets.Target target : prefixMatches) {
            out.suggest(target.entityTypeId().toString(), target.displayName());
        }
        for (MobReplacementTargets.Target target : substringMatches) {
            out.suggest(target.entityTypeId().toString(), target.displayName());
        }
        return out.buildFuture();
    }

    private static CompletableFuture<Suggestions> suggestBoundEntityTypes(
            CommandContext<? extends SharedSuggestionProvider> ctx,
            SuggestionsBuilder builder) {
        if (ctx.getSource() instanceof CommandSourceStack source) {
            String query = builder.getRemainingLowerCase();
            var rules = EntityTypeModelRules.get(source.getServer()).allRules();
            var out = builder.createOffset(builder.getStart());
            rules.forEach((typeId, rule) -> {
                String lower = typeId.toLowerCase(Locale.ROOT);
                int colon = lower.indexOf(':');
                String path = colon >= 0 ? lower.substring(colon + 1) : lower;
                if (query.isEmpty() || lower.startsWith(query) || path.startsWith(query) || lower.contains(query)) {
                    String summary = rule.animationId().isEmpty()
                            ? rule.modelId()
                            : rule.modelId() + " (" + rule.animationId() + ")";
                    out.suggest(typeId, Component.literal(summary));
                }
            });
            return out.buildFuture();
        }
        return ctx.getSource().customSuggestion(ctx);
    }

    private static List<AnimationInfo> getCachedAnimations(String modelName) {
        String key = modelName == null ? "" : modelName;
        long now = System.currentTimeMillis();
        AnimCacheEntry cached = ANIM_CACHE.get(key);
        if (cached != null && (now - cached.timestamp()) < ANIM_CACHE_TTL_MS) {
            return cached.animations();
        }
        List<AnimationInfo> scanned = AnimationInfo.scanAnimationsForModel(modelName);
        ANIM_CACHE.put(key, new AnimCacheEntry(scanned, now));
        return scanned;
    }

    private static String resolveContextModelName(CommandContext<? extends SharedSuggestionProvider> ctx) {
        try {
            String model = StringArgumentType.getString(ctx, "model");
            if (model != null && !model.isBlank()) {
                return model;
            }
        } catch (IllegalArgumentException ignored) {
        }

        if (ctx.getSource() instanceof CommandSourceStack source) {
            @SuppressWarnings("unchecked")
            var serverCtx = (CommandContext<CommandSourceStack>) ctx;
            try {
                ResourceLocation entityType = ResourceLocationArgument.getId(serverCtx, "entity_type");
                var rule = EntityTypeModelRules.get(source.getServer()).getRule(entityType.toString());
                if (rule != null) {
                    return rule.modelId();
                }
            } catch (IllegalArgumentException ignored) {
            }
            try {
                for (Entity entity : EntityArgument.getEntities(serverCtx, "targets")) {
                    if (entity instanceof LivingEntity living) {
                        ModelStateApi.State state = ModelStateApi.getState(living);
                        if (state != null) {
                            return state.modelId();
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        } else {
            String rawTarget = extractRawTargetToken(ctx.getInput());
            String clientModel = EntityTargetSuggestions.lookupClientModelForTarget(rawTarget);
            if (clientModel != null && !clientModel.isBlank()) {
                return clientModel;
            }
        }
        return null;
    }

    static String extractRawTargetToken(String fullInput) {
        if (fullInput == null || fullInput.isBlank()) return null;
        String[] parts = fullInput.trim().split("\\s+");
        for (String part : parts) {
            if (EntityTargetSuggestions.isUuid(part)) {
                return part;
            }
        }
        return null;
    }

    public record QuotedCandidate(String rawValue, Component tooltip) {}

    public static CompletableFuture<Suggestions> suggestQuotedCandidates(
            List<QuotedCandidate> candidates,
            SuggestionsBuilder builder) {
        String query = normalizeQuery(builder.getRemaining());
        List<QuotedCandidate> prefixMatches = new ArrayList<>();
        List<QuotedCandidate> substringMatches = new ArrayList<>();
        for (QuotedCandidate candidate : candidates) {
            String valueLower = candidate.rawValue().toLowerCase(Locale.ROOT);
            String escapedLower = escapeIfRequired(candidate.rawValue()).toLowerCase(Locale.ROOT);
            if (query.isEmpty() || valueLower.startsWith(query) || escapedLower.startsWith(query)) {
                prefixMatches.add(candidate);
            } else if (valueLower.contains(query) || escapedLower.contains(query)) {
                substringMatches.add(candidate);
            }
        }
        var out = builder.createOffset(builder.getStart());
        for (QuotedCandidate candidate : prefixMatches) {
            String text = escapeIfRequired(candidate.rawValue());
            if (candidate.tooltip() != null) out.suggest(text, candidate.tooltip());
            else out.suggest(text);
        }
        for (QuotedCandidate candidate : substringMatches) {
            String text = escapeIfRequired(candidate.rawValue());
            if (candidate.tooltip() != null) out.suggest(text, candidate.tooltip());
            else out.suggest(text);
        }
        return out.buildFuture();
    }

    public static String normalizeQuery(String rawRemaining) {
        if (rawRemaining == null) return "";
        String trimmed = rawRemaining.trim();
        if (trimmed.startsWith("\"") || trimmed.startsWith("'")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.endsWith("\"") || trimmed.endsWith("'")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    /** Wraps strings containing spaces, CJK characters, or non-unquoted Brigadier chars in double quotes. */
    public static String escapeIfRequired(String input) {
        if (input == null || input.isEmpty()) {
            return "\"\"";
        }
        for (int i = 0; i < input.length(); i++) {
            if (!StringReader.isAllowedInUnquotedString(input.charAt(i))) {
                return "\"" + input.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
            }
        }
        return input;
    }
}
