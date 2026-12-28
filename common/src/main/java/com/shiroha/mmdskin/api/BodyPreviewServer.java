package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.api.BodyPreview.Frame;
import com.shiroha.mmdskin.api.BodyPreview.Request;
import com.shiroha.mmdskin.api.BodyPreview.Start;
import com.shiroha.mmdskin.api.BodyPreview.Update;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

/** Logical server thread. A preview never writes morphs, advances a rule or synthesizes a contact. */
public final class BodyPreviewServer {
    private static final Map<UUID, Session> active = new HashMap<>();
    private static final Map<ServerPlayer, Window> windows = new WeakHashMap<>();
    private static Function<LivingEntity, Collection<ServerPlayer>> observers = target -> List.of();
    private static BiConsumer<ServerPlayer, Update> send = (player, update) -> {};
    private static long revision;

    private BodyPreviewServer() {}

    public static void bind(Function<LivingEntity, Collection<ServerPlayer>> tracking,
                            BiConsumer<ServerPlayer, Update> transport) {
        observers = tracking;
        send = transport;
    }

    private static final class Window {
        final BodyInteractionApi.BeginWindow starts = new BodyInteractionApi.BeginWindow();
        long latest;
    }

    private static final class Session {
        final ServerPlayer player;
        final LivingEntity target;
        final ServerLevel level;
        final Start start;
        final long id;
        final UUID contact;
        Frame frame;
        int sequence;
        int received;
        int published;
        boolean pending;

        Session(ServerPlayer player, LivingEntity target, Request request, int tick) {
            this.player = player;
            this.target = target;
            level = player.serverLevel();
            start = request.start();
            id = request.id();
            frame = request.frame();
            received = tick;
            published = tick;
            contact = start.key() == null ? BodyInteractionApi.activeGesture(player.getUUID()) : null;
        }

        boolean permitted(int tick) {
            // Script guards can interrupt, move the target or change its model before returning.
            return tick - received <= 20 && liveTarget() && authorized(player.getUUID()) && liveTarget();
        }

        boolean stillActive(int tick) {
            return permitted(tick) && active.get(player.getUUID()) == this;
        }

        private boolean liveTarget() {
            return BodyInteractionApi.currentPlayer(player) && player.serverLevel() == level
                    && level.getEntity(start.entityId()) == target && BodyInteractionApi.watching(player, target)
                    && BodyInteractionApi.canReach(player, target)
                    && start.model().equals(BodyMorphTransitionApi.effectiveModel(target))
                    && !BodyMorphTransitionApi.sleepTurning(target, start.model());
        }

        private boolean authorized(UUID actor) {
            var key = start.key();
            if (key == null) {
                return contact != null && contact.equals(BodyInteractionApi.previewContact(actor, target, start.model(), frame));
            }
            if (BodyInteractionApi.activeGesture(actor) != null
                    || !BodyInteractionApi.allowsServerManipulation(actor, start.target())) return false;
            var weights = BodyMorphTransitionApi.getMorphWeights(target, start.model());
            if (weights.getOrDefault(key.name(), 0f) != key.before()) return false;
            var reserved = BodyMorphTransitionApi.reservedMorphs(BodyMorphProfiles.rules(start.model()));
            var denied = BodyManipulationApi.deniedAlt(actor, start.target(), start.model());
            return !reserved.contains(key.name()) && !denied.contains(key.name())
                    && key.inputs().stream().noneMatch(name -> reserved.contains(name) || denied.contains(name));
        }

        boolean conflicts(Session other) {
            if (target != other.target || !start.model().equals(other.start.model())) return false;
            if (start.key() != null) return other.owns(target, start.model(), start.key().name());
            // Grab slots are independent. Native pinch and stroke each have one slot per model.
            return !(frame instanceof BodyPreview.Grab) && frame.getClass() == other.frame.getClass();
        }

        boolean owns(LivingEntity entity, String model, String key) {
            return target == entity && start.model().equals(model) && start.key() != null && start.key().name().equals(key);
        }

        Update update(Frame value, boolean conflict) {
            var key = start.key();
            return new Update(++revision, player.getUUID(), id, start.target(), start.entityId(), start.model(),
                    key == null ? "" : key.name(), key == null ? 0 : key.before(), value, conflict);
        }

        void broadcast(Frame value, boolean notifyActor) {
            var packet = update(value, false);
            for (var observer : observers.apply(target)) {
                if (observer != player && observer != target && observer.level() == target.level()) send.accept(observer, packet);
            }
            if (target instanceof ServerPlayer owner && owner != player) send.accept(owner, packet);
            if (notifyActor) send.accept(player, packet);
        }
    }

    public static void receive(ServerPlayer player, Request request) {
        if (!BodyInteractionApi.currentPlayer(player) || !request.valid()) return;
        var server = player.serverLevel().getServer();
        UUID actor = player.getUUID();
        if (request.frame() instanceof BodyPreview.Stroke stroke && !BodyInteractionApi.matchesStroke(actor, stroke)) return;
        int now = server.getTickCount();
        var current = active.get(actor);
        var start = request.start();
        if (start != null) {
            var window = windows.computeIfAbsent(player, ignored -> new Window());
            if (request.id() <= window.latest || !window.starts.take(now)) return;
            window.latest = request.id();
            if (current != null) close(current);
            if (!(player.serverLevel().getEntity(start.entityId()) instanceof LivingEntity target)
                    || !target.getUUID().equals(start.target())) return;
            var next = new Session(player, target, request, now);
            boolean permitted = next.permitted(now);
            boolean conflict = permitted && active.values().stream().anyMatch(next::conflicts);
            if (!permitted || conflict) {
                send.accept(player, next.update(null, conflict));
                return;
            }
            active.put(actor, next);
            next.broadcast(next.frame, true);
            return;
        }
        if (current == null || current.player != player || current.id != request.id()
                || request.sequence() <= current.sequence) return;
        if (request.frame() == null || request.frame().getClass() != current.frame.getClass()
                || now - current.received > 20) {
            close(current);
            return;
        }
        // Coalesce the newest sample. Validate against the live entity again before forwarding.
        current.sequence = request.sequence();
        current.frame = request.frame();
        current.received = now;
        current.pending = true;
    }

    static void tick(MinecraftServer server) {
        int now = server.getTickCount();
        for (var session : List.copyOf(active.values())) {
            if (!session.stillActive(now)) {
                close(session);
            } else if (session.pending && now - session.published >= 2) {
                session.published = now;
                session.pending = false;
                session.broadcast(session.frame, false);
            }
        }
    }

    public static void tracking(ServerPlayer observer, LivingEntity target, boolean start) {
        for (var session : List.copyOf(active.values())) {
            if (session.target != target || observer == session.player || observer == target) continue;
            if (start && (observer.level() != target.level()
                    || !session.stillActive(observer.serverLevel().getServer().getTickCount()))) continue;
            send.accept(observer, session.update(start ? session.frame : null, false));
        }
    }

    static boolean canEdit(ServerPlayer actor, LivingEntity target, MorphEdit.Request request) {
        for (var session : active.values()) {
            var key = session.start.key();
            if (key == null || !session.start.target().equals(request.target()) || !session.start.model().equals(request.model())) continue;
            for (var change : request.changes()) {
                if (key.name().equals(change.name()) && (session.player != actor || session.target != target
                        || key.before() != change.before())) return false;
            }
        }
        return true;
    }

    static void finishEdit(ServerPlayer player, MorphEdit.Request request) {
        var session = active.get(player.getUUID());
        if (session == null || session.start.key() == null || !session.start.target().equals(request.target())
                || !session.start.model().equals(request.model())) return;
        var key = session.start.key();
        if (request.changes().stream().anyMatch(c -> key.name().equals(c.name()) && key.before() == c.before())) close(session);
    }

    static void reconcile(LivingEntity target, String model, Map<String, Float> weights) {
        if (active.isEmpty()) return;
        for (var session : List.copyOf(active.values())) {
            if (session.target != target || !model.equals(session.start.model())) continue;
            var key = session.start.key();
            if (key != null && weights.getOrDefault(key.name(), 0f) != key.before()) close(session);
        }
    }

    static void stop(UUID actor, UUID target) {
        var session = active.get(actor);
        if (session != null && session.start.target().equals(target)) close(session);
    }

    static void endContact(UUID actor, UUID gesture) {
        var session = active.get(actor);
        if (session != null && gesture.equals(session.contact)) close(session);
    }

    private static void close(Session session) {
        if (active.remove(session.player.getUUID(), session)) session.broadcast(null, true);
    }

    static void clear() {
        active.clear();
        windows.clear();
    }
}
