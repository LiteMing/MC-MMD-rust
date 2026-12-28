package com.shiroha.mmdskin.api;

import java.util.*;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.apache.logging.log4j.LogManager;

/** Contact admission and server-thread observations. Geometry and names are measured on the rendering client. */
public final class BodyInteractionApi {
    private static final Map<String, Consumer<Map<String,Object>>> listeners = new LinkedHashMap<>();
    private static final Map<String, BiPredicate<UUID, UUID>> serverGuards = new LinkedHashMap<>();
    private static final Map<String, BiPredicate<UUID, UUID>> serverManipulationGuards = new LinkedHashMap<>();
    private static final Map<String, BiPredicate<UUID, UUID>> serverItemUseGuards = new LinkedHashMap<>();
    private static final Map<String, BiPredicate<UUID, UUID>> serverHeldPoseGuards = new LinkedHashMap<>();
    private static final Map<String, Predicate<UUID>> clientGuards = new LinkedHashMap<>();
    private static final Map<UUID, Active> active = new HashMap<>();
    private static final Map<UUID, BeginWindow> starts = new HashMap<>();
    private static final Map<UUID, EligibilityWatch> watches = new HashMap<>();
    private static ToDoubleFunction<Player> reachProvider = player -> player.isCreative() ? 6.0 : 3.0;
    private static java.util.function.BooleanSupplier clientOnly = () -> false;
    private BodyInteractionApi() {}

    /** Client hook for integrations that otherwise wait for an interaction server to open the screen. */
    public static boolean isClientOnly() { return clientOnly.getAsBoolean(); }

    public static void bindClientOnly(java.util.function.BooleanSupplier check) {
        clientOnly = Objects.requireNonNull(check);
    }

    private record EligibilityWatch(ServerPlayer player, long attempt, LivingEntity target,
                                    Consumer<BodyContactWatch.Decision> send) {
        void reply(boolean allowed) {
            send.accept(new BodyContactWatch.Decision(attempt, target.getUUID(), allowed));
        }
    }

    public static void configureEntityReach(ToDoubleFunction<Player> reach) {
        reachProvider = Objects.requireNonNull(reach);
    }

    public static double entityReach(Player player) {
        double reach = reachProvider.applyAsDouble(player);
        return Double.isFinite(reach) && reach > 0.0 ? reach : 0.0;
    }

    static boolean currentPlayer(ServerPlayer player) {
        return player != null && player.serverLevel().getServer().getPlayerList().getPlayer(player.getUUID()) == player;
    }

    public static void watch(ServerPlayer player, BodyContactWatch.Request request,
                             Consumer<BodyContactWatch.Decision> send) {
        if (!currentPlayer(player) || request.attempt() <= 0) return;
        UUID id = player.getUUID();
        if (request.target() == null) {
            var watch = watches.get(id);
            if (watch != null && watch.player == player && watch.attempt == request.attempt()) {
                watches.remove(id);
                interrupt(id, watch.target.getUUID());
            }
            return;
        }
        if (!(player.serverLevel().getEntity(request.target()) instanceof LivingEntity target)
                || !canReach(player, target)) {
            watches.remove(id);
            send.accept(new BodyContactWatch.Decision(request.attempt(), request.target(), false));
            return;
        }
        var previous = watches.get(id);
        if (previous != null && (previous.player != player || previous.target != target)) {
            watches.remove(id);
            interrupt(id, previous.target.getUUID());
        }
        var watch = new EligibilityWatch(player, request.attempt(), target, send);
        watches.put(id, watch);
        watch.reply(true);
    }

    /** Server thread. Close this player's watch on the target and end its active gesture. */
    public static void interrupt(UUID player, UUID target) {
        var watch = watches.get(player);
        if (watch != null && watch.target.getUUID().equals(target)) {
            watches.remove(player);
            watch.reply(false);
        }
        var contact = active.get(player);
        if (contact != null && contact.targetId.equals(target)) end(player);
        BodyPreviewServer.stop(player, target);
        BodyMorphTransitionApi.releaseArm(player, target);
    }

    /** Allow a short burst when consecutive client ticks arrive in one server tick. */
    static final class BeginWindow {
        private int tick;
        private int credit = 4;

        boolean take(int now) {
            if (now != tick) {
                credit = (int) Math.min(4L, credit + Math.max(0L, (long) now - tick));
                tick = now;
            }
            if (credit == 0) return false;
            credit--;
            return true;
        }
    }

    public record Point(float x, float y, float z) {
        boolean valid() { return Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z); }
        void write(FriendlyByteBuf out) { out.writeFloat(x).writeFloat(y).writeFloat(z); }
        static Point read(FriendlyByteBuf in) { return new Point(in.readFloat(), in.readFloat(), in.readFloat()); }
    }

    public record Sample(UUID npc, String gesture, String phase, String model, String material, String bone,
                         String morph, float fromWeight, float weight, Point from, Point to, Point rest, int materialIndex,
                         Point pull, long attempt, List<String> morphInputs) {
        private static final int MAX_MORPH_INPUTS = 256;

        public Sample(UUID npc, String gesture, String phase, String model, String material, String bone,
                      String morph, float fromWeight, float weight, Point from, Point to, Point rest, int materialIndex,
                      Point pull, long attempt) {
            this(npc, gesture, phase, model, material, bone, morph, fromWeight, weight, from, to, rest,
                    materialIndex, pull, attempt, List.of());
        }
        public Sample(UUID npc, String gesture, String phase, String model, String material, String bone,
                      String morph, float fromWeight, float weight, Point from, Point to, Point rest, int materialIndex,
                      Point pull) {
            this(npc, gesture, phase, model, material, bone, morph, fromWeight, weight, from, to, rest,
                    materialIndex, pull, 0);
        }
        public Sample(UUID npc, String gesture, String phase, String model, String material, String bone,
                      String morph, float fromWeight, float weight, Point from, Point to, Point rest, int materialIndex) {
            this(npc, gesture, phase, model, material, bone, morph, fromWeight, weight, from, to, rest, materialIndex, null);
        }
        public Sample(UUID npc, String gesture, String phase, String model, String material, String bone,
                      String morph, float fromWeight, float weight, Point from, Point to) {
            this(npc, gesture, phase, model, material, bone, morph, fromWeight, weight, from, to, null, -1);
        }

        public void write(FriendlyByteBuf out) {
            out.writeUUID(npc).writeUtf(gesture, 12).writeUtf(phase, 8).writeUtf(model, 240)
                    .writeUtf(material, 128).writeUtf(bone, 128).writeUtf(morph, 128)
                    .writeFloat(fromWeight).writeFloat(weight);
            out.writeNullable(from, (buf, point) -> point.write(buf));
            out.writeNullable(to, (buf, point) -> point.write(buf));
            out.writeNullable(rest, (buf, point) -> point.write(buf));
            if (rest != null) out.writeVarInt(materialIndex);
            out.writeNullable(pull, (buf, point) -> point.write(buf));
            if (manipulating()) out.writeVarLong(attempt);
            if ("adjust".equals(gesture)) out.writeCollection(morphInputs, (buf, name) -> buf.writeUtf(name, 128));
        }
        public static Sample read(FriendlyByteBuf in) {
            UUID target = in.readUUID();
            String gesture = in.readUtf(12), phase = in.readUtf(8), model = in.readUtf(240);
            String material = in.readUtf(128), bone = in.readUtf(128), morph = in.readUtf(128);
            float fromWeight = in.readFloat(), weight = in.readFloat();
            Point from = in.readNullable(Point::read), to = in.readNullable(Point::read);
            Point rest = in.readNullable(Point::read);
            int materialIndex = rest == null ? -1 : in.readVarInt();
            Point pull = in.readNullable(Point::read);
            long attempt = "pull".equals(gesture) || "adjust".equals(gesture) ? in.readVarLong() : 0;
            List<String> morphInputs = "adjust".equals(gesture)
                    ? in.readCollection(FriendlyByteBuf.limitValue(ArrayList::new, MAX_MORPH_INPUTS), buf -> buf.readUtf(128))
                    : List.of();
            return new Sample(target, gesture, phase, model, material, bone, morph, fromWeight, weight,
                    from, to, rest, materialIndex, pull, attempt, morphInputs);
        }
        boolean valid() {
            boolean adjusting = "adjust".equals(gesture);
            boolean pinching = "pinch".equals(gesture);
            return (adjusting || pinching || "stroke".equals(gesture) || "pull".equals(gesture))
                    && ("begin".equals(phase) || "update".equals(phase) || "end".equals(phase) || "release".equals(phase))
                    && !model.isBlank() && (!material.isBlank() || !bone.isBlank() || !morph.isBlank())
                    && (adjusting ? !morph.isBlank() && from == null
                        : pinching ? morph.isEmpty()
                        : morph.isEmpty() && fromWeight == 0 && weight == 0)
                    && (rest == null || rest.valid() && materialIndex >= 0)
                    && (attempt == 0 || attempt > 0 && manipulating())
                    && (adjusting ? morphInputs.size() <= MAX_MORPH_INPUTS : morphInputs.isEmpty())
                    && (pull == null || "pull".equals(gesture) && pull.valid()
                        && Math.abs(pull.x) <= 256 && Math.abs(pull.y) <= 256 && Math.abs(pull.z) <= 256)
                    && fromWeight >= 0 && fromWeight <= 1 && weight >= 0 && weight <= 1
                    && (from == null ? to == null : from.valid() && to != null && to.valid());
        }

        boolean manipulating() { return "pull".equals(gesture) || "adjust".equals(gesture); }
    }

    public enum GestureStatus { ADMITTED, CANCELLED, RELEASED }
    public record GestureDecision(long attempt, GestureStatus status) {
        public void write(FriendlyByteBuf out) { out.writeVarLong(attempt).writeEnum(status); }
        public static GestureDecision read(FriendlyByteBuf in) {
            return new GestureDecision(in.readVarLong(), in.readEnum(GestureStatus.class));
        }
    }

    public record PullFeedback(long attempt, String morph, float progress) {
        static PullFeedback clear(long attempt) {
            return new PullFeedback(attempt, "", 0);
        }

        public void write(FriendlyByteBuf out) {
            out.writeVarLong(attempt).writeUtf(morph, 128).writeFloat(progress);
        }

        public static PullFeedback read(FriendlyByteBuf in) {
            return new PullFeedback(in.readVarLong(), in.readUtf(128), in.readFloat());
        }
    }

    static final class Active {
        final LivingEntity target;
        final UUID targetId;
        final UUID gestureId = UUID.randomUUID();
        final List<BodyMorphProfiles.Rule> rules;
        Sample sample, published;
        int tick;
        private Consumer<PullFeedback> sendFeedback;
        private Consumer<GestureDecision> sendDecision;
        private Set<ResourceLocation> initialRemovals = Set.of();
        private PullFeedback feedback;

        Active(LivingEntity target, UUID targetId, Sample begin, int tick) {
            this.target = target;
            this.targetId = targetId;
            this.rules = BodyMorphProfiles.rules(begin.model());
            this.sample = this.published = begin;
            this.tick = tick;
        }

        void measure(Sample latest, int now) {
            sample = latest;
            tick = now;
        }

        void reply(PullFeedback next) {
            if (sendFeedback == null || next.equals(feedback)) return;
            boolean visible = !next.morph.isEmpty() || feedback != null && !feedback.morph.isEmpty();
            feedback = next;
            if (visible) sendFeedback.accept(next);
        }

        void updateFeedback(UUID actor, int now) {
            if (sendFeedback != null) reply(BodyMorphTransitionApi.pullFeedback(actor, target, sample, now, rules,
                    rule -> !rule.isStateChange() || initialRemovals.contains(rule.id())));
        }

        void clearFeedback() {
            if (sendFeedback != null) reply(PullFeedback.clear(sample.attempt));
        }

        void decide(GestureStatus status) {
            if (sendDecision != null) sendDecision.accept(new GestureDecision(sample.attempt, status));
        }

        boolean stillPermitted(UUID actor) {
            return validManipulation(actor, target, targetId, sample)
                    && (initialRemovals.isEmpty() || BodyManipulationApi.allowedRemovals(actor, targetId, sample, rules)
                            .containsAll(initialRemovals));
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

    /** Runs on the server thread with the initiating player and resolved target entity UUIDs. */
    public static synchronized void registerServerContactGuard(String id, BiPredicate<UUID, UUID> guard) {
        serverGuards.put(Objects.requireNonNull(id), Objects.requireNonNull(guard));
    }

    public static synchronized void unregisterServerContactGuard(String id) { serverGuards.remove(id); }

    /** Overrides this owner's contact policy for pull and adjust samples only. */
    public static synchronized void registerServerManipulationGuard(String id, BiPredicate<UUID, UUID> guard) {
        serverManipulationGuards.put(Objects.requireNonNull(id), Objects.requireNonNull(guard));
    }

    public static synchronized void unregisterServerManipulationGuard(String id) {
        serverManipulationGuards.remove(id);
    }

    /**
     * Supplies this owner's policy for item-use transitions on the server thread.
     * Other owners' guards continue to apply. Owners without an item-use guard use their contact guard.
     */
    public static synchronized void registerServerItemUseGuard(String id, BiPredicate<UUID, UUID> guard) {
        serverItemUseGuards.put(Objects.requireNonNull(id), Objects.requireNonNull(guard));
    }

    public static synchronized void unregisterServerItemUseGuard(String id) { serverItemUseGuards.remove(id); }

    /** Overrides this owner's contact policy when committing or maintaining a released pose. */
    public static synchronized void registerServerHeldPoseGuard(String id, BiPredicate<UUID, UUID> guard) {
        serverHeldPoseGuards.put(Objects.requireNonNull(id), Objects.requireNonNull(guard));
    }

    public static synchronized void unregisterServerHeldPoseGuard(String id) { serverHeldPoseGuards.remove(id); }

    /**
     * Runs on the client thread with the target UUID from the visible mesh hit.
     * Return false while waiting for any external authorization. The client retries a held gesture;
     * a false result during an active gesture ends it. All registered guards must allow contact.
     */
    public static synchronized void registerClientContactGuard(String id, Predicate<UUID> guard) {
        clientGuards.put(Objects.requireNonNull(id), Objects.requireNonNull(guard));
    }

    public static synchronized void unregisterClientContactGuard(String id) { clientGuards.remove(id); }

    /** Called by the gesture controller before deformation and while maintaining contact. */
    public static boolean allowsClientContact(UUID target) {
        List<Predicate<UUID>> guards;
        synchronized (BodyInteractionApi.class) { guards = List.copyOf(clientGuards.values()); }
        return allAllow(guards, guard -> guard.test(target));
    }

    static boolean allowsServerContact(UUID player, UUID target) {
        List<BiPredicate<UUID, UUID>> guards;
        synchronized (BodyInteractionApi.class) { guards = List.copyOf(serverGuards.values()); }
        return allAllow(guards, guard -> guard.test(player, target));
    }

    static boolean allowsServerManipulation(UUID player, UUID target) {
        return allowsServerAction(player, target, serverManipulationGuards);
    }

    private static boolean allowsSample(UUID player, UUID target, Sample sample) {
        return sample.manipulating() ? allowsServerManipulation(player, target) : allowsServerContact(player, target);
    }

    static boolean allowsServerItemUse(UUID player, UUID target) {
        return allowsServerAction(player, target, serverItemUseGuards);
    }

    static boolean allowsServerHeldPose(UUID player, UUID target) {
        return allowsServerAction(player, target, serverHeldPoseGuards);
    }

    private static boolean allowsServerAction(UUID player, UUID target, Map<String, BiPredicate<UUID, UUID>> actionGuards) {
        Map<String, BiPredicate<UUID, UUID>> guards;
        synchronized (BodyInteractionApi.class) {
            guards = new LinkedHashMap<>(serverGuards);
            guards.putAll(actionGuards);
        }
        return allAllow(guards.values(), guard -> guard.test(player, target));
    }

    private static <T> boolean allAllow(Iterable<T> guards, Predicate<T> test) {
        boolean allowed = true;
        for (T guard : guards) {
            try {
                allowed &= test.test(guard);
            } catch (RuntimeException error) {
                LogManager.getLogger().warn("Body interaction contact guard failed", error);
                allowed = false;
            }
        }
        return allowed;
    }

    public static List<Map<String,Object>> contacts(String npcUuid) {
        return active.entrySet().stream().filter(e -> e.getValue().sample.npc.toString().equals(npcUuid))
                .map(e -> e.getValue().describe(e.getKey(), e.getValue().sample.phase, false)).toList();
    }

    /** One release message for both editors. Only actual surface hits emit contact observations. */
    static boolean applyMorphEdit(ServerPlayer player, LivingEntity target, MorphEdit.Request request) {
        UUID actor = player.getUUID();
        int tick = player.serverLevel().getServer().getTickCount();
        if (active.containsKey(actor)) return false;
        if (request.surface() == null) {
            return starts.computeIfAbsent(actor, unused -> new BeginWindow()).take(tick)
                    && allowsServerManipulation(actor, target.getUUID())
                    && BodyMorphTransitionApi.applyManual(actor, target, UUID.randomUUID(), request, tick,
                            BodyMorphProfiles.rules(request.model()));
        }

        var begin = request.sample("begin");
        receiveReachable(actor, target, target.getUUID(), begin, tick);
        var contact = active.get(actor);
        if (contact == null || contact.sample != begin) return false;
        // A begin listener can revoke access, change the binding, or move the target.
        try {
            if (!canReach(player, target) || !allowsSample(actor, target.getUUID(), begin)
                    || active.get(actor) != contact || !contact.stillPermitted(actor)) return false;
            return BodyMorphTransitionApi.applyManual(actor, target, contact.gestureId, request, tick, contact.rules);
        } finally {
            if (active.get(actor) == contact) end(actor);
        }
    }

    public static void receive(ServerPlayer player, Sample sample) {
        receive(player, sample, null);
    }

    public static void receive(ServerPlayer player, Sample sample, Consumer<PullFeedback> sendFeedback) {
        receive(player, sample, sendFeedback, null);
    }

    public static void receive(ServerPlayer player, Sample sample, Consumer<PullFeedback> sendFeedback,
                               Consumer<GestureDecision> sendDecision) {
        if (!currentPlayer(player) || !sample.valid() || sample.manipulating() && sample.attempt <= 0) return;
        UUID id = player.getUUID();
        int tick = player.serverLevel().getServer().getTickCount();
        if (!(player.serverLevel().getEntity(sample.npc) instanceof LivingEntity target) || !canReach(player, target)) {
            interrupt(id, sample.npc);
            denyBegin(sample, sendDecision);
            return;
        }
        receiveReachable(id, target, target.getUUID(), sample, tick, sendFeedback, sendDecision);
    }

    static void receiveReachable(UUID id, LivingEntity target, UUID targetId, Sample sample, int tick) {
        receiveReachable(id, target, targetId, sample, tick, null, null);
    }

    static void receiveReachable(UUID id, LivingEntity target, UUID targetId, Sample sample, int tick,
                                 Consumer<PullFeedback> sendFeedback, Consumer<GestureDecision> sendDecision) {
        Active previous = active.get(id);
        if ("begin".equals(sample.phase)) {
            var watch = watches.get(id);
            if (previous != null && previous.target == target && previous.targetId.equals(targetId)
                    && sameContact(previous.sample, sample)) {
                if (!allowsSample(id, targetId, previous.sample) || !previous.stillPermitted(id)) end(id);
                return;
            }
            if (!starts.computeIfAbsent(id, unused -> new BeginWindow()).take(tick)
                    || !validManipulation(id, target, targetId, sample) || !allowsSample(id, targetId, sample)
                    || watches.get(id) != watch) {
                denyBegin(sample, sendDecision);
                return;
            }
            end(id);
            var contact = new Active(target, targetId, sample, tick);
            if (sample.manipulating()) {
                if ("pull".equals(sample.gesture)) contact.sendFeedback = sendFeedback;
                contact.sendDecision = sendDecision;
                contact.initialRemovals = BodyManipulationApi.allowedRemovals(id, targetId, sample, contact.rules);
            }
            active.put(id, contact);
            publish(contact.next(id, "begin", true));
            if (active.get(id) == contact) {
                if (contact.stillPermitted(id)) contact.decide(GestureStatus.ADMITTED);
                else end(id);
            }
        } else {
            if (previous == null || previous.target != target || !previous.targetId.equals(targetId)
                    || !sameContact(previous.sample, sample)) return;
            if (tick - previous.tick > 20 || !allowsSample(id, targetId, previous.sample) || !previous.stillPermitted(id)) {
                end(id);
                return;
            }
            if (active.get(id) != previous) return; // The guard may have interrupted this gesture.
            if ("end".equals(sample.phase) || "release".equals(sample.phase)) {
                active.remove(id);
                BodyPreviewServer.endContact(id, previous.gestureId);
                previous.clearFeedback();
                if (target != null) {
                    if ("release".equals(sample.phase))
                        BodyMorphTransitionApi.complete(id, target, previous.gestureId, sample, tick, previous.rules,
                                rule -> !rule.isStateChange() || !"pull".equals(sample.gesture)
                                        || previous.initialRemovals.contains(rule.id()));
                    BodyMorphTransitionApi.endPreview(id, target, previous.gestureId);
                }
                previous.decide("release".equals(sample.phase) ? GestureStatus.RELEASED : GestureStatus.CANCELLED);
                previous.measure(sample, tick);
                publish(previous.next(id, "end", false));
                return;
            }
            previous.measure(sample, tick);
            if (target != null) BodyMorphTransitionApi.preview(id, target, previous.gestureId, sample, tick, previous.rules);
        }
    }

    private static void denyBegin(Sample sample, Consumer<GestureDecision> sendDecision) {
        if (sendDecision != null && sample.manipulating() && "begin".equals(sample.phase)) {
            sendDecision.accept(new GestureDecision(sample.attempt, GestureStatus.CANCELLED));
        }
    }

    private static boolean validManipulation(UUID actor, LivingEntity target, UUID targetId, Sample sample) {
        return !sample.manipulating() || ((target == null || sample.model.equals(BodyMorphTransitionApi.effectiveModel(target))
                && !BodyMorphTransitionApi.sleepTurning(target, sample.model))
                && BodyManipulationApi.allowsPreview(actor, targetId, sample));
    }

    static boolean watching(ServerPlayer player, LivingEntity target) {
        var watch = watches.get(player.getUUID());
        return watch != null && watch.player == player && watch.target == target;
    }

    static UUID activeGesture(UUID actor) {
        var current = active.get(actor);
        return current == null ? null : current.gestureId;
    }

    // Check each incoming stroke against the last contact sample. The finger can move to a new
    // bone between preview packets, so an already accepted frame need not match on a later tick.
    static boolean matchesStroke(UUID actor, BodyPreview.Stroke stroke) {
        var contact = active.get(actor);
        return contact != null && "stroke".equals(contact.sample.gesture) && contact.sample.bone.equals(stroke.bone());
    }

    static UUID previewContact(UUID actor, LivingEntity target, String model, BodyPreview.Frame frame) {
        var contact = active.get(actor);
        if (contact == null || contact.target != target || !contact.sample.model.equals(model)) return null;
        Sample sample = contact.sample;
        boolean matches = switch (sample.gesture) {
            case "pull" -> frame instanceof BodyPreview.Grab grab && sample.bone.equals(grab.bone())
                    && !BodyMorphTransitionApi.previewingArm(target, actor, sample.bone);
            case "pinch" -> frame instanceof BodyPreview.Pinch pinch && sample.bone.equals(pinch.bone());
            case "stroke" -> frame instanceof BodyPreview.Stroke;
            default -> false;
        };
        return matches && allowsSample(actor, contact.targetId, sample) && active.get(actor) == contact
                && contact.stillPermitted(actor)
                ? contact.gestureId : null;
    }

    static void cancelManipulations(LivingEntity target) {
        for (UUID actor : List.copyOf(active.keySet())) {
            var contact = active.get(actor);
            if (contact != null && contact.target == target && contact.sample.manipulating()) end(actor);
        }
    }

    static void recheckManipulation(UUID actor) {
        var contact = active.get(actor);
        if (contact != null && !contact.stillPermitted(actor)) end(actor);
    }

    public static boolean canReach(Player player, LivingEntity target) {
        double reach = entityReach(player);
        return reach > 0 && canContact(player, target)
                && target.getBoundingBox().inflate(target.getPickRadius()).distanceToSqr(player.getEyePosition()) < reach * reach
                && (player == target || player.hasLineOfSight(target));
    }

    static boolean canContact(Player player, LivingEntity target) {
        return player.isAlive() && !player.isSpectator() && target.isAlive() && !target.isRemoved()
                && player.level() == target.level();
    }

    /** @deprecated Use {@link #canReach} for physical eligibility. Scripts decide contact policy. */
    @Deprecated
    public static boolean canTouch(Player player, LivingEntity target) {
        return canReach(player, target);
    }

    static boolean sameContact(Sample a, Sample b) {
        return a.npc.equals(b.npc) && a.model.equals(b.model) && a.gesture.equals(b.gesture)
                && a.attempt == b.attempt
                && ("stroke".equals(a.gesture) || a.material.equals(b.material) && a.bone.equals(b.bone))
                && ("stroke".equals(a.gesture) || a.materialIndex == b.materialIndex && Objects.equals(a.rest, b.rest))
                && a.morph.equals(b.morph)
                && a.morphInputs.equals(b.morphInputs)
                && Objects.equals(a.from, b.from)
                && ("pinch".equals(a.gesture) || a.fromWeight == b.fromWeight);
    }
    public static void tick(MinecraftServer server) {
        BodyMorphTransitionApi.tick(server);
        for (UUID id : List.copyOf(watches.keySet())) {
            var watch = watches.get(id);
            if (watch == null) continue;
            var player = server.getPlayerList().getPlayer(id);
            if (player != watch.player || !canReach(player, watch.target)) {
                watches.remove(id);
                if (player == watch.player) watch.reply(false);
                else interrupt(id, watch.target.getUUID());
            }
        }
        for (UUID id : List.copyOf(active.keySet())) {
            var contact = active.get(id);
            if (contact == null) continue;
            var player = server.getPlayerList().getPlayer(id);
            maintain(id, server.getTickCount(), player != null && canReach(player, contact.target));
        }
        BodyPreviewServer.tick(server);
        starts.entrySet().removeIf(e -> server.getTickCount() - e.getValue().tick > 20);
    }

    static void maintain(UUID id, int tick, boolean reachable) {
        var contact = active.get(id);
        if (contact == null) return;
        if (!reachable || tick - contact.tick > 20 || !allowsSample(id, contact.targetId, contact.sample)
                || !contact.stillPermitted(id)) end(id);
        else if (active.get(id) == contact) {
            publish(contact.next(id, "update", contact.sample != contact.published));
            if (active.get(id) == contact) contact.updateFeedback(id, tick);
        }
    }
    public static void clear() {
        for (UUID id : List.copyOf(active.keySet())) end(id);
        BodyPreviewServer.clear();
        starts.clear();
        watches.clear();
        BodyManipulationApi.clear();
        BodyMorphTransitionApi.clear();
    }
    private static void end(UUID id) {
        Active old = active.remove(id);
        if (old != null) {
            BodyPreviewServer.endContact(id, old.gestureId);
            old.clearFeedback();
            old.decide(GestureStatus.CANCELLED);
            if (old.target != null) BodyMorphTransitionApi.endPreview(id, old.target, old.gestureId);
            publish(old.next(id, "end", false));
        }
    }
    static Map<String,Object> event(UUID player, Sample s, String phase) {
        Map<String,Object> map = new LinkedHashMap<>();
        map.put("player",player.toString()); map.put("npc",s.npc.toString()); map.put("phase",phase);
        map.put("target", s.npc.toString());
        map.put("gesture",s.gesture); map.put("model",s.model); map.put("bone",s.bone);
        map.put("material",s.material); map.put("morph",s.morph);
        map.put("fromWeight",s.fromWeight); map.put("weight",s.weight);
        if (s.rest != null) {
            map.put("materialIndex",s.materialIndex);
            map.put("restX",s.rest.x); map.put("restY",s.rest.y); map.put("restZ",s.rest.z);
        }
        if (s.from != null && s.to != null) {
            map.put("fromX",s.from.x); map.put("fromY",s.from.y); map.put("fromZ",s.from.z);
            map.put("toX",s.to.x); map.put("toY",s.to.y); map.put("toZ",s.to.z);
        }
        if (s.pull != null) {
            map.put("pullX", s.pull.x); map.put("pullY", s.pull.y); map.put("pullZ", s.pull.z);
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
