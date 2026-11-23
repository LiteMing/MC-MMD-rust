package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.ui.network.NetworkOpCode;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerRelayBudgetTest {
    @Test
    void limitsOnePlayerWithoutSuppressingOtherPlayersOrStageTraffic() {
        var budget = new PlayerRelayBudget();
        UUID first = new UUID(0L, 1L);
        UUID second = new UUID(0L, 2L);
        for (int i = 0; i < 12; i++) {
            assertTrue(budget.allow(first, NetworkOpCode.CUSTOM_ANIM, 100));
        }
        assertFalse(budget.allow(first, NetworkOpCode.CUSTOM_ANIM, 119));
        assertTrue(budget.allow(second, NetworkOpCode.CUSTOM_ANIM, 119));
        assertTrue(budget.allow(first, NetworkOpCode.STAGE_MULTI, 119));
        assertTrue(budget.allow(first, NetworkOpCode.CUSTOM_ANIM, 120));
    }

    @Test
    void modelSnapshotBudgetIsReleasedOnDisconnect() {
        var budget = new PlayerRelayBudget();
        UUID player = new UUID(0L, 1L);
        assertTrue(budget.allow(player, NetworkOpCode.REQUEST_ALL_MODELS, 100));
        assertFalse(budget.allow(player, NetworkOpCode.REQUEST_ALL_MODELS, 100));
        assertFalse(budget.allow(player, Integer.MAX_VALUE, 100));
        budget.remove(player);
        assertTrue(budget.allow(player, NetworkOpCode.REQUEST_ALL_MODELS, 101));
    }
}
