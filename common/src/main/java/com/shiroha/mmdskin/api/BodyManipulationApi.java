package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.api.BodyInteractionApi.Sample;
import com.shiroha.mmdskin.api.BodyMorphProfiles.Rule;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

/** Server-thread restrictions on F8 body manipulation. Each script owner controls its own restrictions. */
public final class BodyManipulationApi {
    private record Scope(UUID player, UUID target, String model) {}
    private enum Action { ALT, PULL, REMOVE }
    private record Restriction(Action action, String key) {}

    private static final Map<Scope, Map<Restriction, Set<String>>> DENIED = new HashMap<>();
    private static BiConsumer<ServerPlayer, BodyPullGuides.Reply> invalidation = (player, reply) -> {};

    private BodyManipulationApi() {}

    public static boolean setAltAllowed(String owner, ServerPlayer player, LivingEntity target, String model,
                                        String morph, boolean allowed) {
        return validName(morph) && set(owner, player, target, model, new Restriction(Action.ALT, morph), allowed);
    }

    public static boolean setPullAllowed(String owner, ServerPlayer player, LivingEntity target, String model,
                                         String profileId, String partId, boolean allowed) {
        var profile = profileId == null ? null : ResourceLocation.tryParse(profileId);
        return profile != null && validName(partId)
                && set(owner, player, target, model, new Restriction(Action.PULL, partKey(profile, partId)), allowed);
    }

    public static boolean setRemovalAllowed(String owner, ServerPlayer player, LivingEntity target, String model,
                                            String ruleId, boolean allowed) {
        var rule = ruleId == null ? null : ResourceLocation.tryParse(ruleId);
        return rule != null && set(owner, player, target, model, new Restriction(Action.REMOVE, rule.toString()), allowed);
    }

    /** Clear this script owner's restrictions, including scopes for players who are currently offline. */
    public static void clearOwner(MinecraftServer server, String owner) {
        if (server == null || !server.isSameThread() || !validName(owner)) return;
        for (Scope scope : List.copyOf(DENIED.keySet())) {
            var rules = DENIED.get(scope);
            boolean changed = false;
            for (var entry : rules.entrySet()) changed |= entry.getValue().remove(owner);
            rules.values().removeIf(Set::isEmpty);
            if (rules.isEmpty()) DENIED.remove(scope);
            var player = server.getPlayerList().getPlayer(scope.player);
            if (changed && player != null) notifyClient(player, scope);
        }
    }

    private static boolean set(String owner, ServerPlayer player, LivingEntity target, String model,
                               Restriction restriction, boolean allowed) {
        if (!validName(owner) || player == null || target == null || target.level() != player.level()
                || !player.serverLevel().getServer().isSameThread() || !ModelStateApi.isValidId(model)) return false;
        var scope = new Scope(player.getUUID(), target.getUUID(), model);
        boolean changed;
        if (allowed) {
            var restrictions = DENIED.get(scope);
            if (restrictions == null) return true;
            var owners = restrictions.get(restriction);
            if (owners == null) return true;
            changed = owners.remove(owner);
            if (owners.isEmpty()) restrictions.remove(restriction);
            if (restrictions.isEmpty()) DENIED.remove(scope);
        } else {
            changed = DENIED.computeIfAbsent(scope, unused -> new HashMap<>())
                    .computeIfAbsent(restriction, unused -> new HashSet<>()).add(owner);
        }
        if (changed) {
            BodyInteractionApi.recheckManipulation(scope.player);
            BodyMorphTransitionApi.recheckArm(scope.player, target, model);
            notifyClient(player, scope);
        }
        return true;
    }

    private static boolean validName(String name) {
        return name != null && !name.isBlank() && name.length() <= 128 && name.chars().noneMatch(Character::isISOControl);
    }

    private static String partKey(ResourceLocation profile, String part) {
        return profile + "#" + part;
    }

    static boolean allowsPreview(UUID player, UUID target, Sample sample) {
        var scope = new Scope(player, target, sample.model());
        var rules = DENIED.get(scope);
        if (rules == null) return true;
        if ("adjust".equals(sample.gesture())) {
            return !rules.containsKey(new Restriction(Action.ALT, sample.morph()))
                    && sample.morphInputs().stream().noneMatch(name -> rules.containsKey(new Restriction(Action.ALT, name)));
        }
        if (!"pull".equals(sample.gesture())) return true;
        return BodyMorphProfiles.parts(sample.model()).stream().noneMatch(entry ->
                rules.containsKey(new Restriction(Action.PULL, partKey(entry.profile(), entry.part().id())))
                        && entry.part().matches(sample));
    }

    static boolean allowsRule(UUID player, UUID target, String model, Rule rule) {
        var rules = DENIED.get(new Scope(player, target, model));
        if (rules == null) return true;
        if (rule.direction() == null) {
            return !rule.isStateChange() || rule.change() != null && !rules.containsKey(new Restriction(Action.ALT, rule.change().morph()));
        }
        return (rule.part() == null || !rules.containsKey(new Restriction(Action.PULL, partKey(rule.profile(), rule.part().id()))))
                && (!rule.isStateChange() || !rules.containsKey(new Restriction(Action.REMOVE, rule.id().toString())));
    }

    static Set<ResourceLocation> allowedRemovals(UUID player, UUID target, Sample sample, List<Rule> rules) {
        if (!"pull".equals(sample.gesture())) return Set.of();
        var allowed = new HashSet<ResourceLocation>();
        for (Rule rule : rules) {
            if (rule.direction() != null && rule.isStateChange() && (rule.part() == null || rule.part().matches(sample))
                    && allowsRule(player, target, sample.model(), rule)) allowed.add(rule.id());
        }
        return allowed;
    }

    static Set<String> deniedAlt(UUID player, UUID target, String model) {
        var rules = DENIED.get(new Scope(player, target, model));
        if (rules == null) return Set.of();
        var denied = new HashSet<String>();
        for (Restriction restriction : rules.keySet()) {
            if (restriction.action == Action.ALT) denied.add(restriction.key);
        }
        return denied;
    }

    static List<BodyPullGuides.PartMask> deniedPull(UUID player, UUID target, String model) {
        var rules = DENIED.get(new Scope(player, target, model));
        if (rules == null) return List.of();
        return BodyMorphProfiles.parts(model).stream().filter(entry ->
                rules.containsKey(new Restriction(Action.PULL, partKey(entry.profile(), entry.part().id()))))
                .map(entry -> BodyPullGuides.PartMask.of(entry.part())).toList();
    }

    public static void bindInvalidation(BiConsumer<ServerPlayer, BodyPullGuides.Reply> sender) {
        invalidation = sender;
    }

    private static void notifyClient(ServerPlayer player, Scope scope) {
        var request = new BodyPullGuides.Request(0, scope.target, scope.model);
        invalidation.accept(player, new BodyPullGuides.Reply(request, List.of(), deniedAlt(scope.player, scope.target, scope.model),
                deniedPull(scope.player, scope.target, scope.model)));
    }

    static void clear() { DENIED.clear(); }
}
