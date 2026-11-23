package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.ui.network.NetworkOpCode;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Limits relay fan-out per connection. Accessed on the server thread. */
public final class PlayerRelayBudget {
    private final Map<UUID, Window> players = new HashMap<>();

    public boolean allow(UUID player, int op, int tick) {
        int limit = switch (op) {
            case NetworkOpCode.REQUEST_ALL_MODELS -> 1;
            case NetworkOpCode.MODEL_SELECT, NetworkOpCode.MAID_MODEL -> 4;
            case NetworkOpCode.CUSTOM_ANIM, NetworkOpCode.RESET_PHYSICS,
                    NetworkOpCode.MAID_ACTION, NetworkOpCode.MORPH_SYNC -> 12;
            case NetworkOpCode.STAGE_MULTI, NetworkOpCode.BONE_SYNC -> 40;
            default -> 0;
        };
        if (limit == 0) return false;
        Window window = players.computeIfAbsent(player, key -> new Window(tick));
        if (tick - window.start >= 20 || tick < window.start) {
            window = new Window(tick);
            players.put(player, window);
        }
        if (window.counts[op] >= limit) return false;
        window.counts[op]++;
        return true;
    }

    public void remove(UUID player) {
        players.remove(player);
    }

    private static final class Window {
        private final int start;
        private final byte[] counts = new byte[NetworkOpCode.BONE_SYNC + 1];

        private Window(int start) {
            this.start = start;
        }
    }
}
