package com.shiroha.mmdskin.player.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.model.runtime.ModelSubjectKind;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;

/**
 * 玩家渲染 Mixin 委托。
 */
public final class PlayerMixinDelegate {

    private PlayerMixinDelegate() {}

    public static PlayerRenderAction handleRender(
            AbstractClientPlayer player, float entityYaw, float tickDelta,
            PoseStack matrixStack, MultiBufferSource vertexConsumers, int packedLight,
            boolean isYsmActive) {
        PlayerRenderSelection selection = PlayerRenderSelectionResolver.resolve(player, isYsmActive);
        if (selection.hasTerminalAction()) {
            return selection.terminalAction();
        }

        ModelRequestKey requestKey = InventoryRenderHelper.isRenderingPreview()
                ? InventoryRenderHelper.requestKey(selection.playerCacheKey(), selection.selectedModel())
                : new ModelRequestKey(ModelSubjectKind.PLAYER, selection.playerCacheKey(), selection.selectedModel());
        ManagedModel modelData = ClientRenderRuntime.get().modelRepository().acquire(requestKey);

        if (modelData == null) {
            if (InventoryRenderHelper.isRenderingPreview()) return PlayerRenderAction.FALLTHROUGH;
            if (selection.selectedModel().startsWith("@relay:")) return PlayerRenderAction.SUPER_RENDER;
            if (ClientRenderRuntime.get().modelRepository().isPending(requestKey)) {
                return PlayerRenderAction.CANCEL;
            }
            return PlayerRenderAction.SUPER_RENDER;
        }

        return PlayerModelRenderCoordinator.render(
                selection,
                player,
                entityYaw,
                tickDelta,
                matrixStack,
                vertexConsumers,
                packedLight,
                modelData);
    }

}
