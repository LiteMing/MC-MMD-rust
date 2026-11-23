package com.shiroha.mmdskin.mixin.fabric;

import com.shiroha.mmdskin.player.render.InventoryRenderHelper;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(InventoryScreen.class)
abstract class InventoryScreenMixin {
    @ModifyArg(method = "renderEntityInInventory", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;runAsFancy(Ljava/lang/Runnable;)V", remap = false))
    private static Runnable mmdskin$previewContext(Runnable render) {
        return () -> InventoryRenderHelper.renderPreview(render);
    }
}
