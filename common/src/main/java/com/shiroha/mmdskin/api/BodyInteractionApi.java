package com.shiroha.mmdskin.api;

import java.util.*;
import java.util.function.Consumer;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import org.apache.logging.log4j.LogManager;

/** Server-thread contact observations. Geometry and names are measured on the rendering client. */
public final class BodyInteractionApi {
    public static final double REACH = 4;
    private static final Map<String, Consumer<Map<String,Object>>> listeners = new LinkedHashMap<>();
    private static final Map<UUID, Active> active = new HashMap<>();
    private static final Map<UUID, Integer> lastBegin = new HashMap<>();
    private BodyInteractionApi() {}

    public record Point(float x, float y, float z) {
        boolean valid() { return Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z); }
        void write(FriendlyByteBuf out) { out.writeFloat(x).writeFloat(y).writeFloat(z); }
        static Point read(FriendlyByteBuf in) { return new Point(in.readFloat(), in.readFloat(), in.readFloat()); }
    }

    public record Sample(UUID npc, String gesture, String phase, String model, String material, String bone,
                         String morph, float fromWeight, float weight, Point from, Point to) {
        public void write(FriendlyByteBuf out) {
            out.writeUUID(npc).writeUtf(gesture, 12).writeUtf(phase, 8).writeUtf(model, 240)
                    .writeUtf(material, 128).writeUtf(bone, 128).writeUtf(morph, 128)
                    .writeFloat(fromWeight).writeFloat(weight);
            out.writeNullable(from, (buf, point) -> point.write(buf));
            out.writeNullable(to, (buf, point) -> point.write(buf));
        }
        public static Sample read(FriendlyByteBuf in) {
            return new Sample(in.readUUID(), in.readUtf(12), in.readUtf(8), in.readUtf(240), in.readUtf(128),
                    in.readUtf(128), in.readUtf(128), in.readFloat(), in.readFloat(),
                    in.readNullable(Point::read), in.readNullable(Point::read));
        }
        boolean valid() {
            boolean adjusting = "adjust".equals(gesture);
            return (adjusting || "stroke".equals(gesture) || "pull".equals(gesture))
                    && ("begin".equals(phase) || "update".equals(phase) || "end".equals(phase))
                    && !model.isBlank() && (!material.isBlank() || !bone.isBlank() || !morph.isBlank())
                    && (adjusting ? !morph.isBlank() && from == null : morph.isEmpty() && fromWeight == 0 && weight == 0)
                    && fromWeight >= 0 && fromWeight <= 1 && weight >= 0 && weight <= 1
                    && (from == null ? to == null : from.valid() && to != null && to.valid());
        }
    }

    static final class Active {
        final Mob target;
        final UUID gestureId = UUID.randomUUID();
        Sample sample, published;
        int tick;

        Active(Mob target, Sample begin, int tick) {
            this.target = target;
            this.sample = this.published = begin;
            this.tick = tick;
        }

        void measure(Sample latest, int now) {
            sample = latest;
            tick = now;
        }

        Map<String,Object> next(UUID player, String phase, boolean fresh) {
            var data = describe(player, phase, fresh);
            published = sample;
            return data;
        }

        Map<String,Object> describe(UUID player, String phase, boolean fresh) {
            var data = new LinkedHashMap<>(event(player, sample, phase));
            data.put("gestureId", gestureId.toString());
            data.put("fresh", fresh);
            data.put("sampleTick", tick);
            data.put("previousMaterial", published.material);
            data.put("previousBone", published.bone);
            data.put("partChanged", !sample.material.equals(published.material) || !sample.bone.equals(published.bone));
            return Collections.unmodifiableMap(data);
        }
    }

    public static synchronized void register(String id, Consumer<Map<String,Object>> listener) {
        listeners.put(Objects.requireNonNull(id), Objects.requireNonNull(listener));
    }
    public static synchronized void unregister(String id) { listeners.remove(id); }
    public static List<Map<String,Object>> contacts(String npcUuid) {
        return active.entrySet().stream().filter(e -> e.getValue().sample.npc.toString().equals(npcUuid))
                .map(e -> e.getValue().describe(e.getKey(), e.getValue().sample.phase, false)).toList();
    }

    public static void receive(ServerPlayer player, Sample sample) {
        if (player == null || !sample.valid()) return;
        UUID id = player.getUUID();
        Active previous = active.get(id);
        int tick = player.serverLevel().getServer().getTickCount();
        if (!(player.serverLevel().getEntity(sample.npc) instanceof Mob mob) || !canReach(player, mob)) {
            if (previous != null) end(id);
            return;
        }
        if ("begin".equals(sample.phase)) {
            if (tick == lastBegin.getOrDefault(id, Integer.MIN_VALUE)) return;
            end(id);
            lastBegin.put(id, tick);
            var contact = new Active(mob, sample, tick);
            active.put(id, contact);
            publish(contact.next(id, "begin", true));
        } else {
            if (previous == null || previous.target != mob || !sameContact(previous.sample, sample)) return;
            if ("end".equals(sample.phase)) {
                active.remove(id);
                previous.measure(sample, tick);
                publish(previous.next(id, "end", false));
                return;
            }
            previous.measure(sample, tick);
        }
    }

    private static boolean canReach(ServerPlayer player, Mob mob) {
        return player.isAlive() && !player.isSpectator() && mob.isAlive() && !mob.isRemoved()
                && player.level() == mob.level() && player.distanceToSqr(mob) <= REACH * REACH && player.hasLineOfSight(mob);
    }

    static boolean sameContact(Sample a, Sample b) {
        return a.npc.equals(b.npc) && a.model.equals(b.model) && a.gesture.equals(b.gesture)
                && ("stroke".equals(a.gesture) || a.material.equals(b.material) && a.bone.equals(b.bone))
                && a.morph.equals(b.morph)
                && Objects.equals(a.from, b.from) && a.fromWeight == b.fromWeight;
    }
    public static void tick(MinecraftServer server) {
        for (UUID id : List.copyOf(active.keySet())) {
            var contact = active.get(id);
            var player = server.getPlayerList().getPlayer(id);
            if (contact == null) continue;
            if (player == null || server.getTickCount() - contact.tick > 20 || !canReach(player, contact.target)) end(id);
            else publish(contact.next(id, "update", contact.sample != contact.published));
        }
        lastBegin.entrySet().removeIf(e -> server.getTickCount() - e.getValue() > 20);
    }
    public static void clear() {
        for (UUID id : List.copyOf(active.keySet())) end(id);
        lastBegin.clear();
    }
    private static void end(UUID id) {
        Active old = active.remove(id);
        if (old != null) publish(old.next(id, "end", false));
    }
    static Map<String,Object> event(UUID player, Sample s, String phase) {
        Map<String,Object> map = new LinkedHashMap<>();
        map.put("player",player.toString()); map.put("npc",s.npc.toString()); map.put("phase",phase);
        map.put("gesture",s.gesture); map.put("model",s.model); map.put("bone",s.bone);
        map.put("material",s.material); map.put("morph",s.morph);
        map.put("fromWeight",s.fromWeight); map.put("weight",s.weight);
        if (s.from != null && s.to != null) {
            map.put("fromX",s.from.x); map.put("fromY",s.from.y); map.put("fromZ",s.from.z);
            map.put("toX",s.to.x); map.put("toY",s.to.y); map.put("toZ",s.to.z);
        }
        return Collections.unmodifiableMap(map);
    }
    private static void publish(Map<String,Object> data) {
        List<Consumer<Map<String,Object>>> snapshot;
        synchronized (BodyInteractionApi.class) { snapshot = List.copyOf(listeners.values()); }
        for (var listener : snapshot) {
            try { listener.accept(data); }
            catch (RuntimeException error) { LogManager.getLogger().warn("Body interaction listener failed", error); }
        }
    }
}
