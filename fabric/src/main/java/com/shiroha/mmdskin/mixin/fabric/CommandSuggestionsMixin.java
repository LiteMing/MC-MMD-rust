package com.shiroha.mmdskin.mixin.fabric;

import com.mojang.brigadier.suggestion.Suggestion;
import com.shiroha.mmdskin.command.ClientEntityTargetSuggestions;
import com.shiroha.mmdskin.command.EntityTargetSuggestions;
import java.util.List;
import net.minecraft.client.gui.components.CommandSuggestions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Ranks crosshair and distance-sorted MMD entity target suggestions at the top of command autocomplete.
 * Hooks {@code SuggestionsList.<init>} via {@code @ModifyArg} rather than {@code sortSuggestions} {@code @Inject}
 * so other mods that unconditionally call {@code cir.setReturnValue(...)} on {@code sortSuggestions} (e.g. OpenYSM)
 * cannot short-circuit MMDSkin's ranking, and MMDSkin never cancels or disturbs other mods' suggestions.
 */
@Mixin(CommandSuggestions.class)
public abstract class CommandSuggestionsMixin {
    @ModifyArg(
            method = "showSuggestions",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/components/CommandSuggestions$SuggestionsList;<init>(Lnet/minecraft/client/gui/components/CommandSuggestions;IIILjava/util/List;Z)V"
            )
    )
    private List<Suggestion> mmdskin$rankEntityTargets(List<Suggestion> suggestions) {
        return EntityTargetSuggestions.rank(suggestions, ClientEntityTargetSuggestions.crosshairUuid());
    }
}