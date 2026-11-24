package com.shiroha.mmdskin.api;

import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.entity.player.Player;

/** Client-thread cosmetic stance API. AUTO uses the player's replicated combat activity. */
public final class BattlePoseApi {
    public enum Mode { AUTO, BATTLE, PEACE }

    private static final int TIMEOUT_TICKS = 100;
    private static final Map<Player, State> STATES = new WeakHashMap<>();

    private BattlePoseApi() {}

    public static Mode getMode(Player player) {
        State state = STATES.get(player);
        return state == null ? Mode.AUTO : state.mode;
    }

    public static void setMode(Player player, Mode mode) {
        if (player == null || !player.level().isClientSide || mode == null) return;
        STATES.computeIfAbsent(player, key -> new State()).mode = mode;
    }

    public static boolean isInBattle(Player player) {
        if (player == null || !player.level().isClientSide || !player.isAlive()) return false;
        State state = STATES.computeIfAbsent(player, key -> new State());
        int tick = player.tickCount;
        if (state.lastTick != tick) {
            state.lastTick = tick;
            if (player.swinging || player.isUsingItem() || player.hurtTime > 0) state.lastActivity = tick;
        }
        return switch (state.mode) {
            case AUTO -> tick - state.lastActivity <= TIMEOUT_TICKS;
            case BATTLE -> true;
            case PEACE -> false;
        };
    }

    private static final class State {
        Mode mode = Mode.AUTO;
        int lastActivity = -TIMEOUT_TICKS - 1;
        int lastTick = -1;
    }
}
