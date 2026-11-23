package com.shiroha.mmdskin.forge.register;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.shiroha.mmdskin.api.ModelStateApi;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.event.RegisterCommandsEvent;

final class ModelStateCommands {
    private ModelStateCommands() {}

    static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("mmdskin").requires(source -> source.hasPermission(2))
                .then(Commands.literal("state")
                        .then(Commands.literal("set").then(Commands.argument("targets", EntityArgument.entities())
                                .then(Commands.argument("model", StringArgumentType.string())
                                        .executes(ctx -> set(ctx, "", true))
                                        .then(Commands.argument("animation", StringArgumentType.string())
                                                .executes(ctx -> set(ctx, StringArgumentType.getString(ctx, "animation"), true))
                                                .then(Commands.argument("loop", BoolArgumentType.bool())
                                                        .executes(ctx -> set(ctx, StringArgumentType.getString(ctx, "animation"),
                                                                BoolArgumentType.getBool(ctx, "loop"))))))))
                        .then(Commands.literal("clear").then(Commands.argument("targets", EntityArgument.entities())
                                .executes(ModelStateCommands::clear)))));
    }

    private static int set(CommandContext<CommandSourceStack> ctx, String animation, boolean loop)
            throws CommandSyntaxException {
        String model = StringArgumentType.getString(ctx, "model");
        int updated = 0;
        for (var entity : EntityArgument.getEntities(ctx, "targets")) {
            if (entity instanceof LivingEntity living && ModelStateApi.setState(living, model, animation, loop)) updated++;
        }
        return report(ctx.getSource(), updated);
    }

    private static int clear(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        int updated = 0;
        for (var entity : EntityArgument.getEntities(ctx, "targets")) {
            if (entity instanceof LivingEntity living && ModelStateApi.clearState(living)) updated++;
        }
        return report(ctx.getSource(), updated);
    }

    private static int report(CommandSourceStack source, int count) {
        if (count == 0) source.sendFailure(Component.literal("No eligible entity or invalid model state"));
        else source.sendSuccess(() -> Component.literal("MMD model state accepted for " + count + " entity(s)"), false);
        return count;
    }
}
