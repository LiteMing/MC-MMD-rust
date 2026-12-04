package com.shiroha.mmdskin.mixin.fabric;

import com.shiroha.mmdskin.ui.CursorOnlyScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Gui.class)
public abstract class CursorOnlyHudMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void mmdskin$hideInteractionHud(GuiGraphics graphics, float tickDelta, CallbackInfo ci) {
        if (CursorOnlyScreen.active(Minecraft.getInstance().screen)) ci.cancel();
    }
}
