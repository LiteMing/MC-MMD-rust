package com.shiroha.mmdskin.api;

import com.google.common.collect.MapMaker;
import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.api.BodyInteractionApi.Sample;
import com.shiroha.mmdskin.api.BodyMorphProfiles.Rule;
import com.shiroha.mmdskin.player.sync.ServerModelRegistry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.LogManager;

/** Completed PMX manipulation events and committed entity state. */
public final class BodyMorphTransitionApi {
    private static final String NBT_KEY = "MmdSkinBodyMorphs";
    private static final Map<String, Consumer<Map<String, Object>>> LISTENERS = new LinkedHashMap<>();
    // Entity NBT can load on an asynchronous chunk-storage worker. Stored values are immutable.
    private static final Map<LivingEntity, Map<String, Map<String, Float>>> MORPHS =
            Collections.synchronizedMap(new MapMaker().weakKeys().makeMap());
    private static final Map<LivingEntity, ArmLease> ARMS = new HashMap<>();
    private static BiConsumer<LivingEntity, Snapshot> transport = (entity, snapshot) -> {};

    private BodyMorphTransitionApi() {}

    private record ArmLease(String model, UUID gesture, Arm pose, long expires, Rule rule) {}

    public record Arm(UUID actor, String upper, String elbow, String wrist, String grip, Point offset, boolean held) {
        void write(FriendlyByteBuf out) {
            out.writeUUID(actor).writeUtf(upper, 128).writeUtf(elbow, 128).writeUtf(wrist, 128).writeUtf(grip, 128);
            offset.write(out);
            out.writeBoolean(held);
        }

        static Arm read(FriendlyByteBuf in) {
            return new Arm(in.readUUID(), in.readUtf(128), in.readUtf(128), in.readUtf(128), in.readUtf(128),
                    Point.read(in), in.readBoolean());
        }
    }

    public record Snapshot(UUID entity, String model, Map<String, Float> weights, Arm arm) {
        public void write(FriendlyByteBuf out) {
            out.writeUUID(entity).writeUtf(model, 240);
            out.writeMap(weights, (buf, name) -> buf.writeUtf(name, 128), FriendlyByteBuf::writeFloat);
            out.writeNullable(arm, (buf, pose) -> pose.write(buf));
        }

        public static Snapshot read(FriendlyByteBuf in) {
            return new Snapshot(in.readUUID(), in.readUtf(240),
                    Map.copyOf(in.readMap(buf -> buf.readUtf(128), FriendlyByteBuf::readFloat)),
                    in.readNullable(Arm::read));
        }
    }

    /** Sets one persistent PMX morph on the logical server thread. Finite weights are clamped to 0..1. */
    public static boolean setMorphWeight(LivingEntity entity, String model, String morph, float weight) {
        return validMorphName(morph) && setMorphWeights(entity, model, Map.of(morph, weight));
    }

    /** Validates the entire batch before applying it and publishing one snapshot. */
    public static boolean setMorphWeights(LivingEntity entity, String model, Map<String, Float> updates) {
        if (!canAccess(entity, model) || updates == null) return false;
        var validated = new LinkedHashMap<String, Float>();
        // Rhino may supply Double or Integer values even when the Java signature specifies Float.
        for (var entry : ((Map<?, ?>) updates).entrySet()) {
            if (!(entry.getKey() instanceof String name) || !validMorphName(name)
                    || !(entry.getValue() instanceof Number number)) return false;
            double weight = number.doubleValue();
            if (!Double.isFinite(weight)) return false;
            validated.put(name, (float) Math.max(0, Math.min(1, weight)));
        }
        if (validated.isEmpty()) return true;
        updateWeights(entity, model, validated);
        publish(entity, model);
        return true;
    }

    /** Returns an immutable snapshot of the persistent overrides on the logical server thread. */
    public static Map<String, Float> getMorphWeights(LivingEntity entity, String model) {
        return canAccess(entity, model) ? weights(entity, model) : Map.of();
    }

    /** Releases an override so the underlying animation or preview can control the morph again. */
    public static boolean clearMorphWeight(LivingEntity entity, String model, String morph) {
        if (!canAccess(entity, model) || !validMorphName(morph)) return false;
        synchronized (MORPHS) {
            var current = weights(entity, model);
            if (!current.containsKey(morph)) return true;
            var remaining = new LinkedHashMap<>(current);
            remaining.remove(morph);
            storeWeights(entity, model, remaining);
        }
        publish(entity, model);
        return true;
    }

    private static void updateWeights(LivingEntity entity, String model, Map<String, Float> updates) {
        synchronized (MORPHS) {
            var next = new LinkedHashMap<>(weights(entity, model));
            next.putAll(updates);
            storeWeights(entity, model, next);
        }
    }

    private static void storeWeights(LivingEntity entity, String model, Map<String, Float> weights) {
        var models = new HashMap<>(MORPHS.getOrDefault(entity, Map.of()));
        if (weights.isEmpty()) models.remove(model);
        else models.put(model, Map.copyOf(weights));
        if (models.isEmpty()) MORPHS.remove(entity);
        else MORPHS.put(entity, Map.copyOf(models));
    }

    private static boolean canAccess(LivingEntity entity, String model) {
        return entity != null && !entity.isRemoved() && entity.level() instanceof ServerLevel level
                && level.getServer().isSameThread() && ModelStateApi.isValidId(model);
    }

    private static boolean validMorphName(String name) {
        return name != null && !name.isBlank() && name.length() <= 128
                && name.chars().noneMatch(Character::isISOControl);
    }

    public static synchronized void register(String id, Consumer<Map<String, Object>> listener) {
        LISTENERS.put(id, listener);
    }

    public static synchronized void unregister(String id) { LISTENERS.remove(id); }

    static void complete(UUID player, LivingEntity target, UUID gesture, Sample sample, int tick, List<Rule> rules) {
        complete(player, target, gesture, sample, tick, rules, rule -> true);
    }

    static void complete(UUID player, LivingEntity target, UUID gesture, Sample sample, int tick, List<Rule> rules,
                         java.util.function.Predicate<Rule> admitted) {
        String model = sample.model();
        if (rules != BodyMorphProfiles.rules(model) || !model.equals(effectiveModel(target))
                || !BodyManipulationApi.allowsPreview(player, target.getUUID(), sample)) return;
        Rule rule = BodyMorphProfiles.matchingRule(sample, rules, weights(target, model),
                candidate -> hasRequiredPose(player, target, model, tick, candidate),
                candidate -> admitted.test(candidate) && BodyManipulationApi.allowsRule(player, target.getUUID(), model, candidate),
                false);
        if (rule == null) return;
        if (rule.pose() != null) updateArm(player, target, gesture, sample, tick, rule, true);
        else commitMorph(player, target, gesture, model, sample.gesture(), sample.material(), sample.bone(),
                rule, ItemStack.EMPTY);
    }

    static BodyInteractionApi.PullFeedback pullFeedback(UUID player, LivingEntity target, Sample sample,
                                                        int tick, List<Rule> rules,
                                                        java.util.function.Predicate<Rule> admitted) {
        String model = sample.model();
        if (sample.pull() == null || rules.isEmpty() || rules != BodyMorphProfiles.rules(model)
                || !model.equals(effectiveModel(target))) return BodyInteractionApi.PullFeedback.clear(sample.attempt());
        Rule rule = BodyMorphProfiles.matchingRule(sample, rules, weights(target, model),
                candidate -> hasRequiredPose(player, target, model, tick, candidate),
                candidate -> admitted.test(candidate) && BodyManipulationApi.allowsRule(player, target.getUUID(), model, candidate),
                true);
        if (rule == null || rule.change() == null) return BodyInteractionApi.PullFeedback.clear(sample.attempt());
        return new BodyInteractionApi.PullFeedback(sample.attempt(), rule.change().morph(), rule.pullProgress(sample));
    }

    static List<Rule> pullRules(UUID player, LivingEntity target, String model, int tick) {
        if (BodyMorphProfiles.rules(model).isEmpty() || !model.equals(effectiveModel(target))) return List.of();
        var weights = weights(target, model);
        var arm = ARMS.get(target);
        return BodyMorphProfiles.rules(model).stream().filter(rule -> rule.direction() != null
                && BodyManipulationApi.allowsRule(player, target.getUUID(), model, rule)
                && rule.prerequisites(weights) && (rule.change() != null
                    ? rule.change().applies(weights) && hasRequiredPose(player, target, model, tick, rule)
                    : arm == null || arm.pose.actor.equals(player))).toList();
    }

    /** Apply a datapack item-use transition to a sampled part and consume one from the selected slot. Server thread. */
    public static boolean useItem(ServerPlayer player, UUID targetId, String model, int slot, String material,
                                  String bone, int materialIndex, Point rest, Vec3 world) {
        if (!player.serverLevel().getServer().isSameThread() || !ModelStateApi.isValidId(model)
                || player.getInventory().selected != slot || player.isUsingItem() || materialIndex < 0
                || rest != null && !rest.valid() || world == null
                || !Double.isFinite(world.x) || !Double.isFinite(world.y) || !Double.isFinite(world.z)
                || !(player.serverLevel().getEntity(targetId) instanceof LivingEntity target)
                || !BodyInteractionApi.canReach(player, target)
                || !BodyInteractionApi.allowsServerContact(player.getUUID(), targetId)
                || !model.equals(effectiveModel(target))) return false;
        double reach = BodyInteractionApi.entityReach(player);
        Vec3 eye = player.getEyePosition();
        if (!target.getBoundingBox().inflate(0.75).contains(world)
                || eye.distanceToSqr(world) > reach * reach
                || player.serverLevel().clip(new ClipContext(eye, world, ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE, player)).getType() != HitResult.Type.MISS) return false;

        ItemStack stack = player.getMainHandItem();
        if (stack.isEmpty()) return false;
        var item = BuiltInRegistries.ITEM.getKey(stack.getItem());
        var weights = weights(target, model);
        int tick = player.serverLevel().getServer().getTickCount();
        for (Rule rule : BodyMorphProfiles.rules(model)) {
            if (item.equals(rule.inputItem()) && rule.part().matches(material, bone, materialIndex, rest)
                    && rule.prerequisites(weights)
                    && rule.change().applies(weights)
                    && hasRequiredPose(player.getUUID(), target, model, tick, rule)) {
                commitMorph(player.getUUID(), target, UUID.randomUUID(), model, "item_use", material, bone, rule, stack);
                player.inventoryMenu.broadcastChanges();
                return true;
            }
        }
        return false;
    }

    private static boolean hasRequiredPose(UUID player, LivingEntity target, String model, int tick, Rule rule) {
        if (rule.requiredPoses().isEmpty()) return true;
        ArmLease arm = ARMS.get(target);
        return arm != null && arm.pose.held && tick < arm.expires
                && arm.pose.actor.equals(player) && arm.model.equals(model)
                && rule.requiredPoses().contains(arm.rule.id()) && BodyMorphProfiles.rules(model).contains(arm.rule);
    }

    private static void commitMorph(UUID player, LivingEntity target, UUID gesture, String model,
                                    String input, String material, String bone, Rule rule, ItemStack spent) {
        var change = rule.change();
        updateWeights(target, model, Map.of(change.morph(), change.after()));
        if (!rule.requiredPoses().isEmpty()) ARMS.remove(target);
        if (!spent.isEmpty()) spent.shrink(1);
        publish(target, model);

        var event = Map.<String, Object>ofEntries(
                Map.entry("player", player.toString()), Map.entry("target", target.getUUID().toString()),
                Map.entry("model", model), Map.entry("profileId", rule.profile().toString()),
                Map.entry("part", rule.part() == null ? "" : rule.part().id()),
                Map.entry("ruleId", rule.id().toString()), Map.entry("morph", change.morph()),
                Map.entry("fromWeight", change.before()), Map.entry("weight", change.after()),
                Map.entry("gestureId", gesture.toString()), Map.entry("transitionId", UUID.randomUUID().toString()),
                Map.entry("gesture", input), Map.entry("material", material), Map.entry("bone", bone),
                Map.entry("item", rule.inputItem() == null ? "" : rule.inputItem().toString()));
        List<Consumer<Map<String, Object>>> listeners;
        synchronized (BodyMorphTransitionApi.class) { listeners = List.copyOf(LISTENERS.values()); }
        for (var listener : listeners) {
            try { listener.accept(event); }
            catch (RuntimeException error) { LogManager.getLogger().warn("Body morph transition listener failed", error); }
        }
    }

    static void preview(UUID actor, LivingEntity target, UUID gesture, Sample sample, int tick, List<Rule> rules) {
        String model = sample.model();
        if (rules != BodyMorphProfiles.rules(model) || !"pull".equals(sample.gesture()) || sample.pull() == null
                || !model.equals(effectiveModel(target))) return;
        var weights = weights(target, model);
        for (Rule rule : rules) {
            if (rule.pose() != null && rule.matches(sample) && rule.prerequisites(weights)
                    && BodyManipulationApi.allowsRule(actor, target.getUUID(), model, rule)) {
                updateArm(actor, target, gesture, sample, tick, rule, false);
                return;
            }
        }
    }

    private static void updateArm(UUID actor, LivingEntity target, UUID gesture, Sample sample, int tick, Rule rule,
                                  boolean held) {
        ArmLease existing = ARMS.get(target);
        if (existing != null && !existing.pose.actor.equals(actor)) return;
        var chain = rule.pose();
        var pose = new Arm(actor, chain.root(), chain.middle(), chain.tip(), sample.bone(), sample.pull(), held);
        long expires = (long)tick + (held ? chain.holdTicks() : 21);
        String model = sample.model();
        ARMS.put(target, new ArmLease(model, gesture, pose, expires, rule));
        if (existing == null || !existing.model.equals(model) || !existing.pose.equals(pose)) publish(target, model);
    }

    static void endPreview(UUID actor, LivingEntity target, UUID gesture) {
        var arm = ARMS.get(target);
        if (arm != null && !arm.pose.held && arm.pose.actor.equals(actor) && arm.gesture.equals(gesture)) removeArm(target, arm);
    }

    static void recheckArm(UUID actor, LivingEntity target, String model) {
        var arm = ARMS.get(target);
        if (arm != null && arm.pose.actor.equals(actor) && arm.model.equals(model)
                && !BodyManipulationApi.allowsRule(actor, target.getUUID(), model, arm.rule)) removeArm(target, arm);
    }

    static void releaseArm(UUID actor, UUID target) {
        for (var entity : List.copyOf(ARMS.keySet())) {
            var arm = ARMS.get(entity);
            if (entity.getUUID().equals(target) && arm.pose.actor.equals(actor)) removeArm(entity, arm);
        }
    }

    static void tick(MinecraftServer server) {
        if (ARMS.isEmpty()) return;
        for (var target : List.copyOf(ARMS.keySet())) {
            var arm = ARMS.get(target);
            var actor = server.getPlayerList().getPlayer(arm.pose.actor);
            if (actor == null || target.isRemoved() || server.getTickCount() >= arm.expires
                    || !BodyMorphProfiles.rules(arm.model).contains(arm.rule)
                    || !arm.model.equals(effectiveModel(target)) || !BodyInteractionApi.canReach(actor, target)
                    || !BodyInteractionApi.allowsServerContact(arm.pose.actor, target.getUUID())) removeArm(target, arm);
        }
    }

    private static void removeArm(LivingEntity entity, ArmLease arm) {
        ARMS.remove(entity);
        if (!entity.isRemoved()) publish(entity, arm.model);
    }

    static String effectiveModel(LivingEntity entity) {
        var binding = ModelStateApi.getState(entity);
        if (binding != null && !binding.modelId().isBlank()) return binding.modelId();
        return entity instanceof Player ? ServerModelRegistry.modelName(entity.getUUID()) : "";
    }

    public static void bindTransport(BiConsumer<LivingEntity, Snapshot> sender) { transport = sender; }

    private static void publish(LivingEntity entity, String model) { transport.accept(entity, snapshot(entity, model)); }

    private static Snapshot snapshot(LivingEntity entity, String model) {
        var arm = ARMS.get(entity);
        return new Snapshot(entity.getUUID(), model, weights(entity, model),
                arm != null && arm.model.equals(model) ? arm.pose : null);
    }

    public static List<Snapshot> snapshots(LivingEntity entity) {
        var states = MORPHS.getOrDefault(entity, Map.of());
        var snapshots = new ArrayList<Snapshot>();
        for (String model : states.keySet()) snapshots.add(snapshot(entity, model));
        var arm = ARMS.get(entity);
        if (arm != null && !states.containsKey(arm.model)) snapshots.add(snapshot(entity, arm.model));
        return snapshots;
    }

    private static Map<String, Float> weights(LivingEntity entity, String model) {
        return MORPHS.getOrDefault(entity, Map.of()).getOrDefault(model, Map.of());
    }

    static void writeToTag(LivingEntity entity, CompoundTag tag) {
        var models = new CompoundTag();
        MORPHS.getOrDefault(entity, Map.of()).forEach((model, weights) -> {
            var morphs = new CompoundTag();
            weights.forEach(morphs::putFloat);
            models.put(model, morphs);
        });
        if (models.isEmpty()) tag.remove(NBT_KEY);
        else tag.put(NBT_KEY, models);
    }

    static void readFromTag(LivingEntity entity, CompoundTag tag) {
        var models = tag.getCompound(NBT_KEY);
        var state = new HashMap<String, Map<String, Float>>();
        for (String model : models.getAllKeys()) {
            if (!ModelStateApi.isValidId(model)) continue;
            var morphs = models.getCompound(model);
            var weights = new LinkedHashMap<String, Float>();
            for (String name : morphs.getAllKeys()) {
                float weight = morphs.getFloat(name);
                if (morphs.contains(name, Tag.TAG_ANY_NUMERIC) && name.length() <= 128
                        && weight >= 0 && weight <= 1) weights.put(name, weight);
            }
            if (!weights.isEmpty()) state.put(model, Map.copyOf(weights));
        }
        if (state.isEmpty()) MORPHS.remove(entity);
        else MORPHS.put(entity, Map.copyOf(state));
    }

    static void copyPersistentState(LivingEntity from, LivingEntity to) {
        var data = new CompoundTag();
        writeToTag(from, data);
        readFromTag(to, data);
    }

    static void clear() {
        ARMS.clear();
        MORPHS.clear();
    }
}
