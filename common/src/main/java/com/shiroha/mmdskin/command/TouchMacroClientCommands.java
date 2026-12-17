package com.shiroha.mmdskin.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.shiroha.mmdskin.ui.selector.TouchMacroManager;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/** Shared Brigadier command tree for `/mmd touch <record|cancel|play|stop|list|delete>` on Forge & Fabric clients. */
public final class TouchMacroClientCommands {
    private TouchMacroClientCommands() {}

    public static <S> LiteralArgumentBuilder<S> buildTouchBranch(BiConsumer<S, Component> sendFeedback) {
        return LiteralArgumentBuilder.<S>literal("touch")
                .then(LiteralArgumentBuilder.<S>literal("record")
                        .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word())
                                .executes(ctx -> {
                                    sendFeedback.accept(ctx.getSource(),
                                            TouchMacroManager.armRecord(StringArgumentType.getString(ctx, "name")));
                                    return 1;
                                })))
                .then(LiteralArgumentBuilder.<S>literal("cancel")
                        .executes(ctx -> {
                            sendFeedback.accept(ctx.getSource(), TouchMacroManager.cancelRecord());
                            return 1;
                        }))
                .then(LiteralArgumentBuilder.<S>literal("list")
                        .executes(ctx -> {
                            sendFeedback.accept(ctx.getSource(), TouchMacroManager.listSummary());
                            return 1;
                        }))
                .then(LiteralArgumentBuilder.<S>literal("delete")
                        .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word())
                                .suggests((ctx, builder) -> suggestMacros(builder))
                                .executes(ctx -> {
                                    sendFeedback.accept(ctx.getSource(),
                                            TouchMacroManager.delete(StringArgumentType.getString(ctx, "name")));
                                    return 1;
                                })))
                .then(LiteralArgumentBuilder.<S>literal("stop")
                        .executes(ctx -> {
                            sendFeedback.accept(ctx.getSource(), TouchMacroManager.stop(null));
                            return 1;
                        })
                        .then(RequiredArgumentBuilder.<S, String>argument("target", StringArgumentType.word())
                                .suggests((ctx, builder) -> suggestTargets(builder, true))
                                .executes(ctx -> {
                                    sendFeedback.accept(ctx.getSource(),
                                            TouchMacroManager.stop(StringArgumentType.getString(ctx, "target")));
                                    return 1;
                                })))
                .then(LiteralArgumentBuilder.<S>literal("play")
                        .then(RequiredArgumentBuilder.<S, String>argument("name", StringArgumentType.word())
                                .suggests((ctx, builder) -> suggestMacros(builder))
                                .executes(ctx -> {
                                    sendFeedback.accept(ctx.getSource(),
                                            TouchMacroManager.play(StringArgumentType.getString(ctx, "name"), null, false));
                                    return 1;
                                })
                                .then(LiteralArgumentBuilder.<S>literal("loop")
                                        .executes(ctx -> {
                                            sendFeedback.accept(ctx.getSource(),
                                                    TouchMacroManager.play(StringArgumentType.getString(ctx, "name"), null, true));
                                            return 1;
                                        }))
                                .then(RequiredArgumentBuilder.<S, String>argument("target", StringArgumentType.word())
                                        .suggests((ctx, builder) -> suggestTargets(builder, false))
                                        .executes(ctx -> {
                                            sendFeedback.accept(ctx.getSource(),
                                                    TouchMacroManager.play(
                                                            StringArgumentType.getString(ctx, "name"),
                                                            StringArgumentType.getString(ctx, "target"),
                                                            false));
                                            return 1;
                                        })
                                        .then(LiteralArgumentBuilder.<S>literal("loop")
                                                .executes(ctx -> {
                                                    sendFeedback.accept(ctx.getSource(),
                                                            TouchMacroManager.play(
                                                                    StringArgumentType.getString(ctx, "name"),
                                                                    StringArgumentType.getString(ctx, "target"),
                                                                    true));
                                                    return 1;
                                                })))));
    }

    private static CompletableFuture<Suggestions> suggestMacros(SuggestionsBuilder builder) {
        String rem = builder.getRemainingLowerCase();
        for (String name : TouchMacroManager.listNames()) {
            if (name.toLowerCase(java.util.Locale.ROOT).startsWith(rem)) {
                builder.suggest(name);
            }
        }
        return builder.buildFuture();
    }

    private static CompletableFuture<Suggestions> suggestTargets(SuggestionsBuilder builder, boolean includeAll) {
        String rem = builder.getRemainingLowerCase();
        if (includeAll) {
            if ("all".startsWith(rem)) builder.suggest("all");
            for (String name : TouchMacroManager.listNames()) {
                if (name.toLowerCase(java.util.Locale.ROOT).startsWith(rem)) builder.suggest(name);
            }
        }
        if ("@s".startsWith(rem)) builder.suggest("@s");
        if ("crosshair".startsWith(rem)) builder.suggest("crosshair");
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null && mc.player != null) {
            for (Entity e : mc.level.entitiesForRendering()) {
                if (e instanceof LivingEntity living && !living.isRemoved()
                        && living.distanceToSqr(mc.player) <= 32.0 * 32.0) {
                    String uuid = living.getUUID().toString();
                    if (uuid.startsWith(rem)) {
                        builder.suggest(uuid, living.getDisplayName());
                    }
                }
            }
        }
        return builder.buildFuture();
    }
}
