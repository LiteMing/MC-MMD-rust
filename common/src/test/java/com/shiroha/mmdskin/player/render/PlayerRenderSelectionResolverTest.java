package com.shiroha.mmdskin.player.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerRenderSelectionResolverTest {
    @Test
    void previewIgnoresWorldPlayerRenderSettings() {
        assertTrue(PlayerRenderSelectionResolver.shouldRenderMmdPlayer(true, true, false, false));
        assertTrue(PlayerRenderSelectionResolver.shouldRenderMmdPlayer(true, false, false, false));
    }

    @Test
    void selfAndOtherPlayerSettingsAreIndependent() {
        assertFalse(PlayerRenderSelectionResolver.shouldRenderMmdPlayer(false, true, false, true));
        assertTrue(PlayerRenderSelectionResolver.shouldRenderMmdPlayer(false, false, false, true));
        assertTrue(PlayerRenderSelectionResolver.shouldRenderMmdPlayer(false, true, true, false));
        assertFalse(PlayerRenderSelectionResolver.shouldRenderMmdPlayer(false, false, true, false));
    }
}
