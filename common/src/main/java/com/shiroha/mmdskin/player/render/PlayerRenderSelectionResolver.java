package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.player.model.PlayerModelResolver;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;

final class PlayerRenderSelectionResolver {

    private PlayerRenderSelectionResolver() {
    }

    static PlayerRenderSelection resolve(AbstractClientPlayer player, boolean isYsmActive) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean isLocalPlayer = minecraft.player != null && minecraft.player.getUUID().equals(player.getUUID());
        if (!shouldRenderMmdPlayer(InventoryRenderHelper.isRenderingPreview(), isLocalPlayer,
                ConfigManager.isOwnPlayerMmdRenderingEnabled(), ConfigManager.isOtherPlayersMmdRenderingEnabled())) {
            return PlayerRenderSelection.terminal(PlayerRenderAction.FALLTHROUGH);
        }

        String playerName = player.getName().getString();
        String selectedModel = PlayerModelSyncService.getPlayerModel(player.getUUID(), playerName, isLocalPlayer);
        PlayerRenderRequest request = new PlayerRenderRequest(
                player,
                selectedModel,
                PlayerModelResolver.getCacheKey(player),
                isLocalPlayer,
                isYsmActive);

        PlayerRenderAction terminalAction = PlayerVanillaRenderPolicy.resolveTerminalAction(request);
        if (terminalAction != null) {
            return PlayerRenderSelection.terminal(terminalAction);
        }

        if (!InventoryRenderHelper.isRenderingPreview() && !PlayerPerformanceGate.allowsMmd(request.player())) {
            return PlayerRenderSelection.terminal(PlayerRenderAction.FALLTHROUGH);
        }

        return PlayerRenderSelection.render(request.selectedModel(), request.playerCacheKey(), request.localPlayer());
    }

    static boolean shouldRenderMmdPlayer(boolean preview, boolean localPlayer,
                                         boolean renderOwnPlayer, boolean renderOtherPlayers) {
        return preview || (localPlayer ? renderOwnPlayer : renderOtherPlayers);
    }
}
