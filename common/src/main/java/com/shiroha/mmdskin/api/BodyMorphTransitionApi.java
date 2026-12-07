package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.api.BodyInteractionApi.Sample;
import com.shiroha.mmdskin.player.sync.ServerModelRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.apache.logging.log4j.LogManager;

/** Server-side rules for completed PMX manipulation and the state they commit. */
public final class BodyMorphTransitionApi {
    private static final String NBT_KEY = "MmdSkinBodyMorphs";
    private static final int ARM_HOLD_TICKS = 200;
    private static final Map<String, Rule> RULES = new LinkedHashMap<>();
    private static final Map<String, Consumer<Map<String, Object>>> LISTENERS = new LinkedHashMap<>();
    private static final Map<LivingEntity, Map<String, Map<String, Float>>> MORPHS = new WeakHashMap<>();
    private static final Map<LivingEntity, ArmLease> ARMS = new HashMap<>();
    private static BiConsumer<LivingEntity, Snapshot> transport = (entity, snapshot) -> {};

    private BodyMorphTransitionApi() {}

    private record Rule(String id, String model, Pattern materials, Pattern bones, String morph,
                        float threshold, int direction, String requiresMorph, boolean requiresArm,
                        String upper, String elbow, String wrist) {
        boolean isArm() { return !upper.isEmpty(); }
        boolean matches(Sample sample) {
            if (!model.equals(sample.model())) return false;
            if (materials == null) return "adjust".equals(sample.gesture()) && morph.equals(sample.morph());
            return "pull".equals(sample.gesture()) && sample.pull() != null
                    && materials.matcher(sample.material()).matches() && bones.matcher(sample.bone()).matches();
        }
        boolean crossed(Sample sample) {
            return materials == null ? sample.weight() >= threshold
                    : direction * sample.pull().y() >= threshold;
        }
    }

    private record ArmLease(String model, UUID gesture, Arm pose, int expires) {}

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

    /** Commit an Alt adjustment to weight 1 when released above the given threshold. */
    public static synchronized void registerAdjust(String id, String model, String morph, float threshold) {
        RULES.put(id, new Rule(id, model, null, null, morph, positive(threshold, 1), 0, "", false, "", "", ""));
    }

    /** Register a Ctrl pull rule. Direction is 1 for up or -1 for down, in PMX model units. */
    public static synchronized void registerPull(String id, String model, String materialPattern, String bonePattern,
                                                 int direction, float distance, String morph, String requiresMorph,
                                                 boolean requiresRaisedArm) {
        if (direction != 1 && direction != -1) throw new IllegalArgumentException("Expected a vertical pull direction");
        RULES.put(id, new Rule(id, model, Pattern.compile(materialPattern), Pattern.compile(bonePattern), morph,
                positive(distance, 256), direction, requiresMorph, requiresRaisedArm, "", "", ""));
    }

    /** Hold the pulled arm briefly after release above the lift threshold. */
    public static synchronized void registerArm(String id, String model, String materialPattern, String bonePattern,
                                                float distance, String upper, String elbow, String wrist) {
        RULES.put(id, new Rule(id, model, Pattern.compile(materialPattern), Pattern.compile(bonePattern), "",
                positive(distance, 256), 1, "", false, upper, elbow, wrist));
    }

    public static synchronized void unregisterRule(String id) { RULES.remove(id); }

    public static synchronized void register(String id, Consumer<Map<String, Object>> listener) {
        LISTENERS.put(id, listener);
    }

    public static synchronized void unregister(String id) { LISTENERS.remove(id); }

    private static float positive(float value, float limit) {
        if (!(value > 0 && value <= limit)) throw new IllegalArgumentException("Invalid morph threshold");
        return value;
    }

    private static synchronized List<Rule> rules() { return List.copyOf(RULES.values()); }

    static void complete(UUID player, LivingEntity target, UUID gesture, Sample sample, int tick) {
        if (!sample.model().equals(effectiveModel(target))) return;
        for (Rule rule : rules()) {
            if (!rule.matches(sample) || !rule.crossed(sample)) continue;
            if (rule.isArm()) {
                updateArm(player, target, gesture, sample, tick, rule, true);
                return;
            }
            if (commitMorph(player, target, gesture, sample, tick, rule)) return;
        }
    }

    private static boolean commitMorph(UUID player, LivingEntity target, UUID gesture, Sample sample, int tick, Rule rule) {
        var weights = weights(target, rule.model);
        ArmLease arm = ARMS.get(target);
        if (rule.requiresArm && (arm == null || !arm.pose.held || tick >= arm.expires
                || !arm.pose.actor.equals(player) || !arm.model.equals(rule.model))) return false;
        if (!rule.requiresMorph.isEmpty() && weights.getOrDefault(rule.requiresMorph, 0f) < 1f) return false;
        float previous = weights.getOrDefault(rule.morph, 0f);
        if (previous == 1) return false;

        MORPHS.computeIfAbsent(target, entity -> new HashMap<>())
                .computeIfAbsent(rule.model, model -> new LinkedHashMap<>()).put(rule.morph, 1f);
        if (rule.requiresArm) ARMS.remove(target);
        publish(target, rule.model);

        var event = Map.<String, Object>ofEntries(
                Map.entry("player", player.toString()), Map.entry("target", target.getUUID().toString()),
                Map.entry("model", rule.model), Map.entry("ruleId", rule.id), Map.entry("morph", rule.morph),
                Map.entry("fromWeight", previous), Map.entry("weight", 1f), Map.entry("gestureId", gesture.toString()),
                Map.entry("transitionId", UUID.randomUUID().toString()), Map.entry("gesture", sample.gesture()),
                Map.entry("material", sample.material()), Map.entry("bone", sample.bone()));
        List<Consumer<Map<String, Object>>> listeners;
        synchronized (BodyMorphTransitionApi.class) { listeners = List.copyOf(LISTENERS.values()); }
        for (var listener : listeners) {
            try { listener.accept(event); }
            catch (RuntimeException error) { LogManager.getLogger().warn("Body morph transition listener failed", error); }
        }
        return true;
    }

    static void preview(UUID actor, LivingEntity target, UUID gesture, Sample sample, int tick) {
        if (!"pull".equals(sample.gesture()) || sample.pull() == null
                || !sample.model().equals(effectiveModel(target))) return;
        for (Rule rule : rules()) {
            if (rule.isArm() && rule.matches(sample)) {
                updateArm(actor, target, gesture, sample, tick, rule, false);
                return;
            }
        }
    }

    private static void updateArm(UUID actor, LivingEntity target, UUID gesture, Sample sample, int tick, Rule rule,
                                  boolean held) {
        ArmLease existing = ARMS.get(target);
        if (existing != null && !existing.pose.actor.equals(actor)) return;
        var pose = new Arm(actor, rule.upper, rule.elbow, rule.wrist, sample.bone(), sample.pull(), held);
        int expires = tick + (held ? ARM_HOLD_TICKS : 21);
        ARMS.put(target, new ArmLease(rule.model, gesture, pose, expires));
        if (existing == null || !existing.pose.equals(pose)) publish(target, rule.model);
    }

    static void endPreview(UUID actor, LivingEntity target, UUID gesture) {
        var arm = ARMS.get(target);
        if (arm != null && !arm.pose.held && arm.pose.actor.equals(actor) && arm.gesture.equals(gesture)) removeArm(target, arm);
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
                    || !arm.model.equals(effectiveModel(target)) || !BodyInteractionApi.canReach(actor, target)
                    || !BodyInteractionApi.allowsServerContact(arm.pose.actor, target.getUUID())) removeArm(target, arm);
        }
    }

    private static void removeArm(LivingEntity entity, ArmLease arm) {
        ARMS.remove(entity);
        if (!entity.isRemoved()) publish(entity, arm.model);
    }

    private static String effectiveModel(LivingEntity entity) {
        var binding = ModelStateApi.getState(entity);
        if (binding != null && !binding.modelId().isBlank()) return binding.modelId();
        return entity instanceof Player ? ServerModelRegistry.modelName(entity.getUUID()) : "";
    }

    public static void bindTransport(BiConsumer<LivingEntity, Snapshot> sender) { transport = sender; }

    private static void publish(LivingEntity entity, String model) { transport.accept(entity, snapshot(entity, model)); }

    private static Snapshot snapshot(LivingEntity entity, String model) {
        var arm = ARMS.get(entity);
        return new Snapshot(entity.getUUID(), model, Map.copyOf(weights(entity, model)),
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
            if (!weights.isEmpty()) state.put(model, weights);
        }
        if (state.isEmpty()) MORPHS.remove(entity);
        else MORPHS.put(entity, state);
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
