package com.shiroha.mmdskin.player.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.ui.selector.BodyInteractionScreen;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;

/** 文件职责：作为平台玩家渲染 mixin 的统一入口。 */
public final class PlayerRenderEntrypoint {
    private PlayerRenderEntrypoint() {
    }

    public static PlayerRenderAction handleRender(
            AbstractClientPlayer player,
            float entityYaw,
            float tickDelta,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int packedLight,
            boolean isYsmActive) {
        var action = PlayerMixinDelegate.handleRender(player, entityYaw, tickDelta, poseStack, buffers, packedLight, isYsmActive);
        if (action != PlayerRenderAction.CANCEL && !isYsmActive && !InventoryRenderHelper.isRenderingPreview()
                && BodyInteractionScreen.hidesVanillaPlayer(player)) {
            return PlayerRenderAction.CANCEL;
        }
        return action;
    }

}
