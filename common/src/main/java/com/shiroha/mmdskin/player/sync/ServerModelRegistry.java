package com.shiroha.mmdskin.player.sync;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Shared server-thread state for Forge and Fabric, with loader events supplying the tracking edges. */
public final class ServerModelRegistry {
    private static final Map<UUID, PlayerPresentationState> STATES = new HashMap<>();
    private static final Map<UUID, HashSet<UUID>> WATCHERS = new HashMap<>();
    private static final Map<UUID, Integer> LAST_DECLARE = new HashMap<>();
    private static final HashSet<UUID> PRESENTATION_CLIENTS = new HashSet<>();

    public static boolean hasPresentation(UUID player) { return PRESENTATION_CLIENTS.contains(player); }

    private ServerModelRegistry() {}

    static PlayerPresentationState state(UUID owner) {
        return STATES.get(owner);
    }

    public static String modelName(UUID owner) {
        var state = state(owner);
        return state == null ? "" : state.modelName();
    }

    static boolean tracking(UUID observer, UUID owner) {
        var watchers = WATCHERS.get(owner);
        return observer.equals(owner) || watchers != null && watchers.contains(observer);
    }

    public static void tracking(ServerPlayer observer, ServerPlayer owner, boolean start,
                                BiConsumer<ServerPlayer, PresentationPacket> send) {
        if (start) {
            WATCHERS.computeIfAbsent(owner.getUUID(), id -> new HashSet<>()).add(observer.getUUID());
            var state = STATES.get(owner.getUUID());
            if (state != null) send.accept(observer,
                    PresentationPacket.snapshot(owner.getUUID(), observer.getServer().getTickCount(), state));
        } else {
            var watchers = WATCHERS.get(owner.getUUID());
            if (watchers != null) {
                watchers.remove(observer.getUUID());
                if (watchers.isEmpty()) WATCHERS.remove(owner.getUUID());
            }
            send.accept(observer, PresentationPacket.forget(owner.getUUID()));
            PresentationAssetServer.stopTracking(observer, owner);
        }
    }

    public static void declare(ServerPlayer owner, PresentationPacket packet,
                               BiConsumer<ServerPlayer, PresentationPacket> send) {
        if (packet.type() != PresentationPacket.Type.DECLARE || owner == null || owner.getServer() == null
                || owner.getServer().getPlayerList().getPlayer(owner.getUUID()) != owner) return;
        int tick = owner.getServer().getTickCount();
        UUID id = owner.getUUID();
        Integer previousTick = LAST_DECLARE.get(id);
        if (previousTick != null && tick == previousTick) return;
        LAST_DECLARE.put(id, tick);
        PRESENTATION_CLIENTS.add(id);
        var previous = STATES.getOrDefault(id, PlayerPresentationState.EMPTY);
        var incoming = packet.state();
        if (!owner.hasPermissions(2)) {
            // Keep actions, but discard all client-selected model and relay identities.
            incoming = new PlayerPresentationState("", "", "", incoming.activeCustomAnim(),
                    incoming.animStartServerTick(), incoming.animLoop(), incoming.activeMorph(),
                    incoming.combatStance(), incoming.height(), incoming.animationHash(), incoming.fallback(), "");
        } else if (!PresentationAssetServer.relayEnabled() && !incoming.relayHash().isEmpty()) {
            incoming = new PlayerPresentationState(incoming.modelName(), incoming.contentHash(), incoming.sidecarHash(),
                    incoming.activeCustomAnim(), incoming.animStartServerTick(), incoming.animLoop(), incoming.activeMorph(),
                    incoming.combatStance(), incoming.height(), incoming.animationHash(), incoming.fallback(), "");
        }
        boolean sameAction = previous.activeCustomAnim().equals(incoming.activeCustomAnim())
                && previous.animationHash().equals(incoming.animationHash())
                && previous.animStartServerTick() > 0
                && incoming.animStartServerTick() != Long.MIN_VALUE;
        var next = incoming.atTick(sameAction ? previous.animStartServerTick() : tick);
        if (next.equals(previous)) return;
        STATES.put(id, next);
        send.accept(owner, PresentationPacket.snapshot(id, tick, next));
        PresentationAssetServer.selectionChanged(owner, next);
        broadcast(owner, send, next);
    }

    private static void broadcast(ServerPlayer owner, BiConsumer<ServerPlayer, PresentationPacket> send,
                                  PlayerPresentationState next) {
        MinecraftServer server = owner.getServer();
        if (server == null) return;
        var packet = PresentationPacket.snapshot(owner.getUUID(), server.getTickCount(), next);
        var watchers = WATCHERS.get(owner.getUUID());
        if (watchers == null) return;
        for (UUID id : watchers) {
            var observer = server.getPlayerList().getPlayer(id);
            if (observer != null && observer.level() == owner.level()) send.accept(observer, packet);
        }
    }

    /** Legacy MODEL_SELECT is also sent during login. It must never clear a binding. */
    public static boolean acceptLegacySelection(ServerPlayer sender, String modelName) {
        if (!sender.hasPermissions(2)) return false;
        updateModel(sender.getUUID(), modelName);
        return true;
    }

    public static void updateModel(UUID id, String modelName) {
        if (PRESENTATION_CLIENTS.contains(id)) return;
        var previous = STATES.get(id);
        if (previous != null && previous.modelName().equals(modelName)) return;
        STATES.put(id, new PlayerPresentationState(modelName, "", "", "", 0, false, "",
                PlayerPresentationState.Stance.AUTO, PlayerPresentationState.Height.NORMAL, "", "", ""));
    }

    public static void onPlayerLeave(UUID player) {
        STATES.remove(player);
        WATCHERS.remove(player);
        WATCHERS.values().forEach(watchers -> watchers.remove(player));
        LAST_DECLARE.remove(player);
        PRESENTATION_CLIENTS.remove(player);
        PresentationAssetServer.disconnect(player);
    }

    public static void sendAllTo(BiConsumer<UUID, String> sender) {
        STATES.forEach((id, state) -> sender.accept(id, state.modelName()));
    }

    public static void clear() {
        STATES.clear();
        WATCHERS.clear();
        LAST_DECLARE.clear();
        PRESENTATION_CLIENTS.clear();
        PresentationAssetServer.clear();
    }
}
