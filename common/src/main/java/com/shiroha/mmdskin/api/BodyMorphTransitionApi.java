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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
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
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.LogManager;

/** Completed PMX manipulation events and committed entity state. */
public final class BodyMorphTransitionApi {
    private static final String NBT_KEY = "MmdSkinBodyMorphs";
    private static final String HIDDEN_MATERIALS_NBT_KEY = "MmdSkinHiddenMaterials";
    public static final int MAX_HIDDEN_MATERIALS = 64;
    private static final double PRONE_SURFACE_MARGIN = 1.5;
    private static final double ITEM_SURFACE_MARGIN = 0.75;
    private static final double PRONE_RAY_TOLERANCE = 0.05;
    private static final Map<String, Consumer<Map<String, Object>>> LISTENERS = new LinkedHashMap<>();
    // Entity NBT can load on an asynchronous chunk-storage worker. Stored values are immutable.
    private static final Map<LivingEntity, Map<String, Map<String, Float>>> MORPHS =
            Collections.synchronizedMap(new MapMaker().weakKeys().makeMap());
    private static final Map<LivingEntity, Map<String, Set<String>>> HIDDEN_MATERIALS =
            Collections.synchronizedMap(new MapMaker().weakKeys().makeMap());
    private static final Map<LivingEntity, Map<String, ArmSlot>> ARMS = new HashMap<>();
    private static final Map<LivingEntity, Long> SLEEP_STARTS = new WeakHashMap<>();
    private static final Map<LivingEntity, Refit> REFITS = new WeakHashMap<>();
    private static Set<String> phasedSleepModels = Set.of();
    private record Refit(String model, long until) {}
    private static BiConsumer<LivingEntity, Snapshot> transport = (entity, snapshot) -> {};

    private BodyMorphTransitionApi() {}

    private static final int ARM_RELEASE_TICKS = 8;
    private record ArmLease(String model, UUID gesture, Arm pose, long expires, Rule rule, int fadeStart) {
        float weightAt(int tick) {
            if (fadeStart < 0) return 1.0f;
            return Math.max(0.0f, 1.0f - (tick - fadeStart) / (float) ARM_RELEASE_TICKS);
        }
    }
    private record ArmSlot(ArmLease held, ArmLease preview) {
        ArmLease displayed() { return preview == null ? held : preview; }
    }

    public record Arm(UUID actor, String upper, String elbow, String wrist, String grip, Point offset,
                      boolean held, float weight) {
        public Arm(UUID actor, String upper, String elbow, String wrist, String grip, Point offset, boolean held) {
            this(actor, upper, elbow, wrist, grip, offset, held, 1.0f);
        }

        void write(FriendlyByteBuf out) {
            out.writeUUID(actor).writeUtf(upper, 128).writeUtf(elbow, 128).writeUtf(wrist, 128).writeUtf(grip, 128);
            offset.write(out);
            out.writeBoolean(held).writeFloat(weight);
        }

        static Arm read(FriendlyByteBuf in) {
            return new Arm(in.readUUID(), in.readUtf(128), in.readUtf(128), in.readUtf(128), in.readUtf(128),
                    Point.read(in), in.readBoolean(), in.readFloat());
        }
    }

    public record Snapshot(UUID entity, String model, Map<String, Float> weights, List<Arm> arms,
                           long sleepStart, boolean phasedSleep, long refitUntil, Set<String> hiddenMaterials) {
        public static final long NO_SLEEP_UPDATE = Long.MIN_VALUE;
        public Snapshot(UUID entity, String model, Map<String, Float> weights, List<Arm> arms,
                        long sleepStart, boolean phasedSleep, long refitUntil) {
            this(entity, model, weights, arms, sleepStart, phasedSleep, refitUntil, Set.of());
        }
        public Snapshot {
            hiddenMaterials = hiddenMaterials == null ? Set.of() : Set.copyOf(hiddenMaterials);
            if (hiddenMaterials.size() > MAX_HIDDEN_MATERIALS
                    || hiddenMaterials.stream().anyMatch(name -> !validMaterialName(name))) {
                throw new IllegalArgumentException("Invalid hidden material snapshot");
            }
        }

        public void write(FriendlyByteBuf out) {
            out.writeUUID(entity).writeUtf(model, 240);
            out.writeMap(weights, (buf, name) -> buf.writeUtf(name, 128), FriendlyByteBuf::writeFloat);
            out.writeCollection(arms, (buf, pose) -> pose.write(buf));
            out.writeVarLong(sleepStart);
            out.writeBoolean(phasedSleep);
            out.writeVarLong(refitUntil);
            out.writeCollection(hiddenMaterials, (buf, name) -> buf.writeUtf(name, 128));
        }

        public static Snapshot read(FriendlyByteBuf in) {
            UUID entity = in.readUUID();
            String model = in.readUtf(240);
            Map<String, Float> weights = Map.copyOf(in.readMap(buf -> buf.readUtf(128), FriendlyByteBuf::readFloat));
            List<Arm> arms = List.copyOf(in.readList(Arm::read));
            long sleepStart = in.readVarLong();
            boolean phasedSleep = in.readBoolean();
            long refitUntil = in.readVarLong();
            Set<String> hidden = Set.copyOf(in.readCollection(
                    FriendlyByteBuf.limitValue(size -> new LinkedHashSet<String>(size), MAX_HIDDEN_MATERIALS),
                    buf -> buf.readUtf(128)));
            if (hidden.stream().anyMatch(name -> !validMaterialName(name))) throw new IllegalArgumentException("Invalid hidden material name");
            return new Snapshot(entity, model, weights, arms, sleepStart, phasedSleep, refitUntil, hidden);
        }
    }

    public static boolean setMaterialHidden(LivingEntity entity, String model, String material, boolean hidden) {
        if (!validMaterialName(material)) return false;
        return setMaterialsHidden(entity, model, Map.of(material, hidden));
    }

    public static boolean setMaterialsHidden(LivingEntity entity, String model, Map<String, Boolean> updates) {
        if (!canAccess(entity, model) || updates == null) return false;
        var validated = new LinkedHashMap<String, Boolean>();
        for (var entry : ((Map<?, ?>) updates).entrySet()) {
            if (!(entry.getKey() instanceof String name) || !validMaterialName(name)
                    || !(entry.getValue() instanceof Boolean value)) return false;
            validated.put(name, value);
        }
        synchronized (HIDDEN_MATERIALS) {
            var next = new LinkedHashSet<>(getHiddenMaterials(entity, model));
            validated.forEach((name, hidden) -> { if (hidden) next.add(name); else next.remove(name); });
            if (next.size() > MAX_HIDDEN_MATERIALS) return false;
            if (next.equals(getHiddenMaterials(entity, model))) return true;
            storeHiddenMaterials(entity, model, next);
        }
        publish(entity, model);
        return true;
    }

    public static Set<String> getHiddenMaterials(LivingEntity entity, String model) {
        if (!canAccess(entity, model)) return Set.of();
        return HIDDEN_MATERIALS.getOrDefault(entity, Map.of()).getOrDefault(model, Set.of());
    }

    public static boolean clearHiddenMaterials(LivingEntity entity, String model) {
        if (!canAccess(entity, model)) return false;
        synchronized (HIDDEN_MATERIALS) {
            var states = new HashMap<>(HIDDEN_MATERIALS.getOrDefault(entity, Map.of()));
            if (states.remove(model) == null) return true;
            if (states.isEmpty()) HIDDEN_MATERIALS.remove(entity); else HIDDEN_MATERIALS.put(entity, Map.copyOf(states));
        }
        publish(entity, model);
        return true;
    }

    private static boolean validMaterialName(String name) {
        return name != null && !name.isBlank() && name.length() <= 128
                && name.chars().noneMatch(Character::isISOControl);
    }

    private static void storeHiddenMaterials(LivingEntity entity, String model, Set<String> materials) {
        var states = new HashMap<>(HIDDEN_MATERIALS.getOrDefault(entity, Map.of()));
        if (materials.isEmpty()) states.remove(model); else states.put(model, Set.copyOf(materials));
        if (states.isEmpty()) HIDDEN_MATERIALS.remove(entity); else HIDDEN_MATERIALS.put(entity, Map.copyOf(states));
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

    static boolean validMorphName(String name) {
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

    static Set<String> reservedMorphs(List<Rule> rules) {
        var reserved = new java.util.HashSet<String>();
        for (Rule rule : rules) {
            if (!rule.inputMorph().isEmpty()) reserved.add(rule.inputMorph());
            if (rule.change() != null) reserved.add(rule.change().morph());
        }
        return reserved;
    }

    static boolean previewingArm(LivingEntity target, UUID actor, String grip) {
        for (var slot : ARMS.getOrDefault(target, Map.of()).values()) {
            var arm = slot.preview;
            if (arm != null && arm.pose.actor().equals(actor) && arm.pose.grip().equals(grip)) return true;
        }
        return false;
    }

    /** Compare against committed values, never the current blink, expression or drag preview. */
    static boolean applyManual(UUID actor, LivingEntity target, UUID gesture, MorphEdit.Request request,
                               int tick, List<Rule> rules) {
        String model = request.model();
        if (!canAccess(target, model) || !target.getUUID().equals(request.target()) || !request.valid()
                || !model.equals(effectiveModel(target)) || sleepTurning(target, model)
                || rules != BodyMorphProfiles.rules(model)) return false;
        var current = weights(target, model);
        var denied = BodyManipulationApi.deniedAlt(actor, request.target(), model);
        var reserved = reservedMorphs(rules);
        var next = new LinkedHashMap<>(current);
        for (var change : request.changes()) {
            if (current.getOrDefault(change.name(), 0f) != change.before() || denied.contains(change.name())
                    || change.inputs().stream().anyMatch(denied::contains)) return false;
            // A reset or a group must not bypass a part, pose, threshold or item requirement.
            if (reserved.contains(change.name()) || change.inputs().stream().anyMatch(reserved::contains)) {
                return request.changes().size() == 1 && complete(actor, target, gesture, request.sample("release"),
                        tick, rules, rule -> true);
            }
            if (change.weight() == 0) next.remove(change.name());
            else next.put(change.name(), change.weight());
        }
        if (next.size() > MorphEdit.MAX_KEYS && next.size() > current.size()) return false;
        synchronized (MORPHS) { storeWeights(target, model, next); }
        publish(target, model);
        return true;
    }

    static boolean complete(UUID player, LivingEntity target, UUID gesture, Sample sample, int tick, List<Rule> rules,
                         Predicate<Rule> admitted) {
        String model = sample.model();
        if (rules != BodyMorphProfiles.rules(model) || !model.equals(effectiveModel(target)) || sleepTurning(target, model)
                || !BodyManipulationApi.allowsPreview(player, target.getUUID(), sample)) return false;
        Rule rule = BodyMorphProfiles.matchingRule(sample, rules, weights(target, model), getHiddenMaterials(target, model),
                candidate -> hasRequiredPose(player, target, model, tick, candidate),
                candidate -> admitted.test(candidate) && BodyManipulationApi.allowsRule(player, target.getUUID(), model, candidate)
                        && (candidate.pose() == null || canUseArm(player, target, candidate)),
                false);
        if (rule == null) return false;
        if (rule.pose() != null) {
            if (BodyInteractionApi.allowsServerHeldPose(player, target.getUUID())) {
                updateArm(player, target, gesture, sample, tick, rule, true);
            } else return false;
        } else commitMorph(player, target, gesture, model, sample.gesture(), sample.material(), sample.bone(), tick, rule, ItemStack.EMPTY);
        return true;
    }

    static BodyInteractionApi.PullFeedback pullFeedback(UUID player, LivingEntity target, Sample sample,
                                                        int tick, List<Rule> rules,
                                                        Predicate<Rule> admitted) {
        String model = sample.model();
        if (sample.pull() == null || rules.isEmpty() || rules != BodyMorphProfiles.rules(model)
                || !model.equals(effectiveModel(target)) || sleepTurning(target, model))
            return BodyInteractionApi.PullFeedback.clear(sample.attempt());
        Rule rule = BodyMorphProfiles.matchingRule(sample, rules, weights(target, model), getHiddenMaterials(target, model),
                candidate -> hasRequiredPose(player, target, model, tick, candidate),
                candidate -> admitted.test(candidate) && BodyManipulationApi.allowsRule(player, target.getUUID(), model, candidate),
                true);
        if (rule == null || !rule.isStateChange()) return BodyInteractionApi.PullFeedback.clear(sample.attempt());
        return new BodyInteractionApi.PullFeedback(sample.attempt(), rule.change() == null ? "material:" + rule.id() : rule.change().morph(), rule.pullProgress(sample));
    }

    static List<BodyPullGuides.Candidate> pullRules(UUID player, LivingEntity target, String model, int tick) {
        var rules = BodyMorphProfiles.rules(model);
        if (rules.isEmpty() || !model.equals(effectiveModel(target)) || sleepTurning(target, model)) return List.of();
        var weights = weights(target, model);
        var hiddenMaterials = getHiddenMaterials(target, model);
        var available = rules.stream().filter(rule -> rule.direction() != null
                && BodyManipulationApi.allowsRule(player, target.getUUID(), model, rule)
                && (rule.isStateChange() ? rule.applies(weights, hiddenMaterials) : canUseArm(player, target, rule))).toList();
        var result = new ArrayList<BodyPullGuides.Candidate>();
        for (Rule rule : available) {
            var missingMorph = rule.requiredMorphs().entrySet().stream()
                    .filter(entry -> weights.getOrDefault(entry.getKey(), 0f) < entry.getValue())
                    .map(Map.Entry::getKey).min(String::compareTo).orElse("");
            if (missingMorph.isEmpty()) missingMorph = rule.maxMorphs().entrySet().stream()
                    .filter(entry -> weights.getOrDefault(entry.getKey(), 0f) > entry.getValue())
                    .map(Map.Entry::getKey).min(String::compareTo).orElse("");
            String missingMaterial = "";
            boolean requireHidden = false;
            if (missingMorph.isEmpty()) {
                missingMaterial = rule.requiredHiddenMaterials().stream().sorted()
                        .filter(name -> !hiddenMaterials.contains(name)).findFirst().orElse("");
                requireHidden = !missingMaterial.isEmpty();
                if (missingMaterial.isEmpty()) missingMaterial = rule.requiredVisibleMaterials().stream().sorted()
                        .filter(hiddenMaterials::contains).findFirst().orElse("");
                if (!missingMaterial.isEmpty()) missingMorph = "material:" + missingMaterial;
            }
            String prerequisite = missingMorph;
            final boolean materialHidden = requireHidden;
            final String prerequisiteMaterial = missingMaterial;
            var missingAction = missingMorph.isEmpty() ? "" : !prerequisiteMaterial.isEmpty() ? available.stream()
                    .filter(source -> source.profile().equals(rule.profile()) && source.materialChange() != null
                            && (materialHidden ? source.materialChange().hide() : source.materialChange().show()).contains(prerequisiteMaterial))
                    .map(Rule::guideLabel).findFirst().orElse("") : available.stream()
                    .filter(source -> source.profile().equals(rule.profile()) && source.change() != null
                            && source.change().morph().equals(prerequisite)
                            && source.change().after() >= rule.requiredMorphs().getOrDefault(prerequisite, 0f)
                            && source.change().after() <= rule.maxMorphs().getOrDefault(prerequisite, 1f))
                    .map(Rule::guideLabel).findFirst().orElse("");
            var held = heldPoses(player, target, model, tick, rule);
            boolean missingPose = !hasRequiredPose(rule, held);
            var poseGuides = missingPose && missingMorph.isEmpty() ? available.stream()
                    .filter(source -> source.profile().equals(rule.profile()) && rule.requiredPoses().contains(source.id())
                            && source.prerequisites(weights, hiddenMaterials) && held.stream().noneMatch(arm -> arm.rule.equals(source)))
                    .toList() : List.<Rule>of();
            result.add(new BodyPullGuides.Candidate(rule, missingMorph, missingAction, missingPose, poseGuides));
        }
        return result;
    }

    /** Apply a datapack item-use transition to a sampled part and consume one from the selected slot. Server thread. */
    public static boolean useItem(ServerPlayer player, UUID targetId, String model, int slot, String material,
                                  String bone, int materialIndex, Point rest, Vec3 world) {
        return useItem(player, targetId, model, slot, material, bone, materialIndex, rest, world, false);
    }

    /** The server script may indicate a prone scripted pose independently of the vanilla entity pose. */
    public static boolean useItem(ServerPlayer player, UUID targetId, String model, int slot, String material,
                                  String bone, int materialIndex, Point rest, Vec3 world, boolean scriptedProne) {
        if (!player.serverLevel().getServer().isSameThread() || !ModelStateApi.isValidId(model)
                || player.getInventory().selected != slot || player.isUsingItem() || materialIndex < 0
                || rest != null && !rest.valid() || world == null
                || !Double.isFinite(world.x) || !Double.isFinite(world.y) || !Double.isFinite(world.z)
                || !(player.serverLevel().getEntity(targetId) instanceof LivingEntity target)
                || !model.equals(effectiveModel(target)) || sleepTurning(target, model)) return false;
        boolean prone = scriptedProne || isProne(target);
        if (!canReachItemSurface(player, target, world, prone)
                || !BodyInteractionApi.allowsServerItemUse(player.getUUID(), targetId)) return false;

        ItemStack stack = player.getMainHandItem();
        if (stack.isEmpty()) return false;
        var item = BuiltInRegistries.ITEM.getKey(stack.getItem());
        var weights = weights(target, model);
        int tick = player.serverLevel().getServer().getTickCount();
        for (Rule rule : BodyMorphProfiles.rules(model)) {
            if (item.equals(rule.inputItem()) && rule.matchesInputItemNbt(stack.getTag())
                    && rule.part().matches(material, bone, materialIndex, rest)
                    && rule.prerequisites(weights, getHiddenMaterials(target, model))
                    && rule.applies(weights, getHiddenMaterials(target, model))
                    && hasRequiredPose(player.getUUID(), target, model, tick, rule)) {
                commitMorph(player.getUUID(), target, UUID.randomUUID(), model, "item_use", material, bone, tick, rule, stack);
                player.inventoryMenu.broadcastChanges();
                return true;
            }
        }
        return false;
    }

    static boolean canReachItemSurface(ServerPlayer player, LivingEntity target, Vec3 world, boolean prone) {
        if (prone ? !BodyInteractionApi.canContact(player, target) : !BodyInteractionApi.canReach(player, target)) {
            return false;
        }
        double reach = BodyInteractionApi.entityReach(player);
        Vec3 eye = player.getEyePosition();
        double horizontalMargin = prone ? PRONE_SURFACE_MARGIN : ITEM_SURFACE_MARGIN;
        AABB bounds = target.getBoundingBox().inflate(horizontalMargin, ITEM_SURFACE_MARGIN, horizontalMargin);
        double distance = eye.distanceTo(world);
        if (reach <= 0 || distance > reach || !bounds.contains(world)) return false;
        // Allow a posed vertex to touch a bed or floor collider at the end of an otherwise clear ray.
        Vec3 end = prone && distance > 0 ? world.lerp(eye, Math.min(1, PRONE_RAY_TOLERANCE / distance)) : world;
        return player.serverLevel().clip(new ClipContext(eye, end, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, player)).getType() == HitResult.Type.MISS;
    }

    private static boolean isProne(LivingEntity target) {
        if (target.isSleeping() || target.hasPose(net.minecraft.world.entity.Pose.SWIMMING)) return true;
        var binding = ModelStateApi.getState(target);
        return binding != null && ("sleep".equals(binding.animationId()) || "lieDown".equals(binding.animationId()));
    }

    private static boolean hasRequiredPose(UUID player, LivingEntity target, String model, int tick, Rule rule) {
        return hasRequiredPose(rule, heldPoses(player, target, model, tick, rule));
    }

    private static boolean hasRequiredPose(Rule rule, List<ArmLease> held) {
        return rule.requiredPoses().isEmpty()
                || (rule.requireAllPoses() ? held.size() == rule.requiredPoses().size() : !held.isEmpty());
    }

    private static List<ArmLease> heldPoses(UUID player, LivingEntity target, String model, int tick, Rule rule) {
        if (rule.requiredPoses().isEmpty() || sleepTurning(target, model)
                || !BodyInteractionApi.allowsServerHeldPose(player, target.getUUID())) return List.of();
        var rules = BodyMorphProfiles.rules(model);
        return ARMS.getOrDefault(target, Map.of()).values().stream().map(ArmSlot::held)
                .filter(arm -> arm != null && tick < arm.expires && arm.pose.actor.equals(player) && arm.model.equals(model)
                        && arm.rule.profile().equals(rule.profile()) && rule.requiredPoses().contains(arm.rule.id())
                        && rules.contains(arm.rule) && arm.rule.prerequisites(weights(target, model))
                        && BodyManipulationApi.allowsRule(player, target.getUUID(), model, arm.rule))
                .limit(rule.requireAllPoses() ? rule.requiredPoses().size() : 1)
                .toList();
    }

    private static void commitMorph(UUID player, LivingEntity target, UUID gesture, String model,
                                    String input, String material, String bone, int tick, Rule rule, ItemStack spent) {
        var change = rule.change();
        var consumed = heldPoses(player, target, model, tick, rule);
        var itemTag = spent.getTag() == null ? new CompoundTag() : spent.getTag().copy();
        if (change != null) updateWeights(target, model, Map.of(change.morph(), change.after()));
        var materialChange = rule.materialChange();
        if (materialChange != null) {
            var updates = new LinkedHashMap<String, Boolean>();
            materialChange.hide().forEach(name -> updates.put(name, true));
            materialChange.show().forEach(name -> updates.put(name, false));
            setMaterialsHidden(target, model, updates);
        }
        if (!consumed.isEmpty()) filterArms(target, arm -> !consumed.contains(arm));
        if (!spent.isEmpty()) spent.shrink(1);
        if (rule.refitTicks() > 0) {
            long until = target.level().getGameTime() + rule.refitTicks();
            REFITS.compute(target, (entity, current) -> new Refit(model, current != null && model.equals(current.model)
                    ? Math.max(current.until, until) : until));
        }
        publish(target, model);

        var event = new LinkedHashMap<String, Object>();
        event.putAll(Map.<String, Object>ofEntries(
                Map.entry("player", player.toString()), Map.entry("target", target.getUUID().toString()),
                Map.entry("model", model), Map.entry("profileId", rule.profile().toString()),
                Map.entry("part", rule.part() == null ? "" : rule.part().id()),
                Map.entry("ruleId", rule.id().toString()),
                Map.entry("gestureId", gesture.toString()), Map.entry("transitionId", UUID.randomUUID().toString()),
                Map.entry("gesture", input), Map.entry("material", material), Map.entry("bone", bone),
                Map.entry("item", rule.inputItem() == null ? "" : rule.inputItem().toString()),
                Map.entry("itemTag", itemTag)));
        event.put("morph", change == null ? "" : change.morph());
        event.put("fromWeight", change == null ? 0f : change.before());
        event.put("weight", change == null ? 0f : change.after());
        event.put("hideMaterials", materialChange == null ? List.of() : List.copyOf(materialChange.hide()));
        event.put("showMaterials", materialChange == null ? List.of() : List.copyOf(materialChange.show()));
        event.put("materialAction", materialChange == null ? "" : materialChange.hide().isEmpty() ? "show"
                : materialChange.show().isEmpty() ? "hide" : "mixed");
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
                || !model.equals(effectiveModel(target)) || sleepTurning(target, model)) return;
        var weights = weights(target, model);
        for (Rule rule : rules) {
            if (rule.pose() != null && rule.matches(sample) && rule.prerequisites(weights) && canUseArm(actor, target, rule)
                    && BodyManipulationApi.allowsRule(actor, target.getUUID(), model, rule)) {
                updateArm(actor, target, gesture, sample, tick, rule, false);
                return;
            }
        }
    }

    private static void updateArm(UUID actor, LivingEntity target, UUID gesture, Sample sample, int tick, Rule rule,
                                  boolean held) {
        if (!canUseArm(actor, target, rule)) return;
        var chain = rule.pose();
        var pose = new Arm(actor, chain.root(), chain.middle(), chain.tip(), sample.bone(), sample.pull(), held);
        long expires = (long)tick + (held ? chain.holdTicks() : 21);
        String model = sample.model();
        var arms = ARMS.computeIfAbsent(target, unused -> new LinkedHashMap<>());
        ArmSlot slot = arms.get(chain.root());
        ArmLease existing = slot == null ? null : slot.displayed();
        var next = new ArmLease(model, gesture, pose, expires, rule, -1);
        arms.put(chain.root(), held ? new ArmSlot(next, null) : new ArmSlot(slot == null ? null : slot.held, next));
        if (existing == null || !existing.model.equals(model) || !existing.pose.equals(pose)) publish(target, model);
    }

    private static boolean canUseArm(UUID actor, LivingEntity target, Rule rule) {
        var arm = ARMS.getOrDefault(target, Map.of()).get(rule.pose().root());
        return arm == null || arm.displayed().pose.actor.equals(actor);
    }

    static void endPreview(UUID actor, LivingEntity target, UUID gesture) {
        if (!(target.level() instanceof ServerLevel level) || !level.getServer().isSameThread()) return;
        var arms = ARMS.get(target);
        if (arms == null) return;
        boolean changed = false;
        for (var entry : new LinkedHashMap<>(arms).entrySet()) {
            var slot = entry.getValue();
            var preview = slot.preview;
            if (preview == null || preview.pose.held || !preview.pose.actor.equals(actor)
                    || !preview.gesture.equals(gesture)) continue;
            if (slot.held != null) {
                arms.replace(entry.getKey(), slot, new ArmSlot(slot.held, null));
            } else {
                int now = level.getServer().getTickCount();
                arms.replace(entry.getKey(), slot,
                        new ArmSlot(null, new ArmLease(preview.model, preview.gesture, preview.pose,
                                now + ARM_RELEASE_TICKS, preview.rule, now)));
            }
            changed = true;
        }
        if (changed) publish(target, effectiveModel(target));
        if (arms.isEmpty()) ARMS.remove(target);
    }

    static void recheckArm(UUID actor, LivingEntity target, String model) {
        removeArms(target, arm -> arm.pose.actor.equals(actor) && arm.model.equals(model)
                && !BodyManipulationApi.allowsRule(actor, target.getUUID(), model, arm.rule));
    }

    static void releaseArm(UUID actor, UUID target) {
        for (var entity : List.copyOf(ARMS.keySet())) {
            if (entity.getUUID().equals(target)) removeArms(entity, arm -> arm.pose.actor.equals(actor));
        }
    }

    static void tick(MinecraftServer server) {
        var sleepModels = BodyMorphProfiles.phasedSleepModels();
        if (!phasedSleepModels.equals(sleepModels)) {
            var previous = phasedSleepModels;
            phasedSleepModels = sleepModels;
            for (var entity : List.copyOf(SLEEP_STARTS.keySet())) {
                String model = effectiveModel(entity);
                if (!entity.isRemoved() && entity.isSleeping() && previous.contains(model) != sleepModels.contains(model)) {
                    publish(entity, model);
                }
            }
        }
        if (ARMS.isEmpty()) return;
        for (var target : List.copyOf(ARMS.keySet())) {
            int now = server.getTickCount();
            if (ARMS.getOrDefault(target, Map.of()).values().stream()
                    .map(ArmSlot::displayed).anyMatch(arm -> arm.fadeStart >= 0 && now < arm.expires)) {
                publish(target, effectiveModel(target));
            }
            removeArms(target, arm -> {
                var actor = server.getPlayerList().getPlayer(arm.pose.actor);
                return actor == null || target.isRemoved() || now >= arm.expires
                        || !BodyMorphProfiles.rules(arm.model).contains(arm.rule)
                        || !arm.rule.prerequisites(weights(target, arm.model))
                        || !arm.model.equals(effectiveModel(target)) || !BodyInteractionApi.canReach(actor, target)
                        || sleepTurning(target, arm.model)
                        || arm.fadeStart < 0 && !(arm.pose.held
                                ? BodyInteractionApi.allowsServerHeldPose(arm.pose.actor, target.getUUID())
                                : BodyInteractionApi.allowsServerManipulation(arm.pose.actor, target.getUUID()));
            });
        }
    }

    private static void removeArms(LivingEntity target, Predicate<ArmLease> remove) {
        var models = new LinkedHashSet<String>();
        filterArms(target, arm -> {
            if (!remove.test(arm)) return true;
            models.add(arm.model);
            return false;
        });
        if (!target.isRemoved()) models.forEach(model -> publish(target, model));
    }

    private static void filterArms(LivingEntity target, Predicate<ArmLease> keep) {
        var arms = ARMS.get(target);
        if (arms == null) return;
        // Contact policies may interrupt this interaction while being evaluated.
        for (var entry : new LinkedHashMap<>(arms).entrySet()) {
            var slot = entry.getValue();
            ArmLease held = slot.held != null && keep.test(slot.held) ? slot.held : null;
            ArmLease preview = slot.preview != null && keep.test(slot.preview) ? slot.preview : null;
            if (held == null && preview == null) arms.remove(entry.getKey(), slot);
            else if (held != slot.held || preview != slot.preview) arms.replace(entry.getKey(), slot, new ArmSlot(held, preview));
        }
        if (arms.isEmpty() && ARMS.get(target) == arms) ARMS.remove(target);
    }

    static String effectiveModel(LivingEntity entity) {
        var binding = ModelStateApi.getState(entity);
        if (binding != null && !binding.modelId().isBlank()) return binding.modelId();
        return entity instanceof Player ? ServerModelRegistry.modelName(entity.getUUID()) : "";
    }

    /** Loader hook for vanilla sleeping pose transitions. */
    public static void sleepChanged(LivingEntity entity) {
        if (!(entity.level() instanceof ServerLevel level) || !level.getServer().isSameThread() || entity instanceof Player) return;
        if (entity.isSleeping()) SLEEP_STARTS.putIfAbsent(entity, level.getGameTime());
        else if (SLEEP_STARTS.remove(entity) == null) return;
        String model = effectiveModel(entity);
        if (BodyMorphProfiles.phasedSleep(model)) {
            BodyInteractionApi.cancelManipulations(entity);
            filterArms(entity, arm -> !model.equals(arm.model));
        }
        publish(entity, model);
    }

    private static long sleepStart(LivingEntity entity) {
        if (!(entity.level() instanceof ServerLevel level) || entity instanceof Player || !entity.isSleeping()
                || entity.isRemoved()) return -1;
        return SLEEP_STARTS.computeIfAbsent(entity, unused -> level.getGameTime());
    }

    static boolean sleepTurning(LivingEntity entity, String model) {
        if (!BodyMorphProfiles.phasedSleep(model)) return false;
        long start = sleepStart(entity);
        return start >= 0 && SleepPoseTimeline.turning(SleepPoseTimeline.frame(start, entity.level().getGameTime(), 0));
    }

    public static void bindTransport(BiConsumer<LivingEntity, Snapshot> sender) { transport = sender; }

    /** Loader hook after a living entity's server model binding changes. */
    public static void syncSleepBinding(LivingEntity entity) {
        if (sleepStart(entity) >= 0) publish(entity, effectiveModel(entity));
    }

    private static void publish(LivingEntity entity, String model) {
        var state = snapshot(entity, model);
        transport.accept(entity, state);
        BodyPreviewServer.reconcile(entity, model, state.weights());
    }

    static Snapshot snapshot(LivingEntity entity, String model) {
        int tick = entity.level() instanceof ServerLevel level ? level.getServer().getTickCount() : 0;
        var arms = ARMS.getOrDefault(entity, Map.of()).values().stream().map(ArmSlot::displayed)
                .filter(arm -> arm.model.equals(model))
                .map(arm -> new Arm(arm.pose.actor(), arm.pose.upper(), arm.pose.elbow(), arm.pose.wrist(),
                        arm.pose.grip(), arm.pose.offset(), arm.pose.held(), arm.weightAt(tick))).toList();
        boolean carriesClock = !(entity instanceof Player) && model.equals(effectiveModel(entity));
        long start = carriesClock ? sleepStart(entity) : Snapshot.NO_SLEEP_UPDATE;
        var refit = REFITS.get(entity);
        long refitUntil = refit != null && model.equals(refit.model) && refit.until > entity.level().getGameTime() ? refit.until : -1;
        return new Snapshot(entity.getUUID(), model, weights(entity, model), arms, start,
                start >= 0 && BodyMorphProfiles.phasedSleep(model), refitUntil, getHiddenMaterials(entity, model));
    }

    public static List<Snapshot> snapshots(LivingEntity entity) {
        var states = MORPHS.getOrDefault(entity, Map.of());
        var snapshots = new ArrayList<Snapshot>();
        for (String model : states.keySet()) snapshots.add(snapshot(entity, model));
        HIDDEN_MATERIALS.getOrDefault(entity, Map.of()).keySet().stream()
                .filter(model -> !states.containsKey(model)).forEach(model -> snapshots.add(snapshot(entity, model)));
        ARMS.getOrDefault(entity, Map.of()).values().stream().map(ArmSlot::displayed).map(ArmLease::model).distinct()
                .filter(model -> !states.containsKey(model)).forEach(model -> snapshots.add(snapshot(entity, model)));
        String model = effectiveModel(entity);
        if (sleepStart(entity) >= 0 && snapshots.stream().noneMatch(value -> value.model.equals(model))) {
            snapshots.add(snapshot(entity, model));
        }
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
        var hiddenModels = new CompoundTag();
        HIDDEN_MATERIALS.getOrDefault(entity, Map.of()).forEach((model, names) -> {
            var list = new net.minecraft.nbt.ListTag();
            names.forEach(name -> list.add(net.minecraft.nbt.StringTag.valueOf(name)));
            hiddenModels.put(model, list);
        });
        if (hiddenModels.isEmpty()) tag.remove(HIDDEN_MATERIALS_NBT_KEY);
        else tag.put(HIDDEN_MATERIALS_NBT_KEY, hiddenModels);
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
        var hiddenState = new HashMap<String, Set<String>>();
        var hiddenModels = tag.getCompound(HIDDEN_MATERIALS_NBT_KEY);
        for (String model : hiddenModels.getAllKeys()) {
            if (!ModelStateApi.isValidId(model)) continue;
            var names = new LinkedHashSet<String>();
            var list = hiddenModels.getList(model, Tag.TAG_STRING);
            for (int i = 0; i < Math.min(list.size(), MAX_HIDDEN_MATERIALS); i++) {
                String name = list.getString(i);
                if (validMaterialName(name)) names.add(name);
            }
            if (!names.isEmpty()) hiddenState.put(model, Set.copyOf(names));
        }
        if (hiddenState.isEmpty()) HIDDEN_MATERIALS.remove(entity);
        else HIDDEN_MATERIALS.put(entity, Map.copyOf(hiddenState));
    }

    static void copyPersistentState(LivingEntity from, LivingEntity to) {
        var data = new CompoundTag();
        writeToTag(from, data);
        readFromTag(to, data);
    }

    static void clear() {
        ARMS.clear();
        SLEEP_STARTS.clear();
        REFITS.clear();
        phasedSleepModels = Set.of();
        MORPHS.clear();
        HIDDEN_MATERIALS.clear();
    }
}
