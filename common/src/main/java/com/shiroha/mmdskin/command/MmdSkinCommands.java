package com.shiroha.mmdskin.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.entity.EntityTypeModelRuleService;
import com.shiroha.mmdskin.entity.EntityTypeModelRules;
import com.shiroha.mmdskin.render.entity.MobReplacementTargets;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;

/**
 * Unified /mmdskin command tree with full Brigadier tab-completion for entity models, animations, and type rules.
 */
public final class MmdSkinCommands {
    private MmdSkinCommands() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        MmdSkinCommandSuggestions.register();
        dispatcher.register(Commands.literal("mmdskin")
                .requires(source -> source.hasPermission(2))
                .then(buildSetBranch())
                .then(buildClearBranch())
                .then(buildStateBranch())
                .then(buildListBranch())
                .then(DigitalHumanCommands.build()));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildSetBranch() {
        return Commands.literal("set")
                .then(Commands.literal("model")
                        .then(Commands.argument("targets", EntityArgument.entities())
                                .suggests(MmdSkinCommandSuggestions.ENTITY_TARGETS)
                                .then(Commands.argument("model", StringArgumentType.string())
                                        .suggests(MmdSkinCommandSuggestions.MODEL_IDS)
                                        .executes(ctx -> setEntityModel(ctx, "", true, false))
                                        .then(Commands.argument("animation", StringArgumentType.string())
                                                .suggests(MmdSkinCommandSuggestions.ANIMATION_IDS)
                                                .executes(ctx -> setEntityModel(ctx, StringArgumentType.getString(ctx, "animation"), true))
                                                .then(Commands.argument("loop", BoolArgumentType.bool())
                                                        .executes(ctx -> setEntityModel(
                                                                ctx,
                                                                StringArgumentType.getString(ctx, "animation"),
                                                                BoolArgumentType.getBool(ctx, "loop"))))))))
                .then(Commands.literal("animation")
                        .then(Commands.argument("targets", EntityArgument.entities())
                                .suggests(MmdSkinCommandSuggestions.ENTITY_TARGETS)
                                .then(Commands.argument("animation", StringArgumentType.string())
                                        .suggests(MmdSkinCommandSuggestions.ANIMATION_IDS)
                                        .executes(ctx -> setEntityAnimation(ctx, true))
                                        .then(Commands.argument("loop", BoolArgumentType.bool())
                                                .executes(ctx -> setEntityAnimation(ctx, BoolArgumentType.getBool(ctx, "loop")))))))
                .then(Commands.literal("type")
                        .then(Commands.argument("entity_type", ResourceLocationArgument.id())
                                .suggests(MmdSkinCommandSuggestions.ENTITY_TYPE_IDS)
                                .then(Commands.literal("model")
                                        .then(Commands.argument("model", StringArgumentType.string())
                                                .suggests(MmdSkinCommandSuggestions.MODEL_IDS)
                                                .executes(ctx -> setTypeModel(ctx, "", true))
                                                .then(Commands.argument("animation", StringArgumentType.string())
                                                        .suggests(MmdSkinCommandSuggestions.ANIMATION_IDS)
                                                        .executes(ctx -> setTypeModel(ctx, StringArgumentType.getString(ctx, "animation"), true))
                                                        .then(Commands.argument("loop", BoolArgumentType.bool())
                                                                .executes(ctx -> setTypeModel(
                                                                        ctx,
                                                                        StringArgumentType.getString(ctx, "animation"),
                                                                        BoolArgumentType.getBool(ctx, "loop")))))))
                                .then(Commands.literal("animation")
                                        .then(Commands.argument("animation", StringArgumentType.string())
                                                .suggests(MmdSkinCommandSuggestions.ANIMATION_IDS)
                                                .executes(ctx -> setTypeAnimation(ctx, true))
                                                .then(Commands.argument("loop", BoolArgumentType.bool())
                                                        .executes(ctx -> setTypeAnimation(ctx, BoolArgumentType.getBool(ctx, "loop"))))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildClearBranch() {
        return Commands.literal("clear")
                .then(Commands.literal("model")
                        .then(Commands.argument("targets", EntityArgument.entities())
                                .suggests(MmdSkinCommandSuggestions.ENTITY_TARGETS)
                                .executes(MmdSkinCommands::clearEntityModel)))
                .then(Commands.literal("animation")
                        .then(Commands.argument("targets", EntityArgument.entities())
                                .suggests(MmdSkinCommandSuggestions.ENTITY_TARGETS)
                                .executes(MmdSkinCommands::clearEntityAnimation)))
                .then(Commands.literal("type")
                        .then(Commands.argument("entity_type", ResourceLocationArgument.id())
                                .suggests(MmdSkinCommandSuggestions.BOUND_ENTITY_TYPE_IDS)
                                .executes(ctx -> clearTypeRule(ctx, false))
                                .then(Commands.literal("all").executes(ctx -> clearTypeRule(ctx, false)))
                                .then(Commands.literal("model").executes(ctx -> clearTypeRule(ctx, false)))
                                .then(Commands.literal("animation").executes(ctx -> clearTypeRule(ctx, true)))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildStateBranch() {
        return Commands.literal("state")
                .then(Commands.literal("set")
                        .then(Commands.argument("targets", EntityArgument.entities())
                                .suggests(MmdSkinCommandSuggestions.ENTITY_TARGETS)
                                .then(Commands.argument("model", StringArgumentType.string())
                                        .suggests(MmdSkinCommandSuggestions.MODEL_IDS)
                                        .executes(ctx -> setEntityModel(ctx, "", true))
                                        .then(Commands.argument("animation", StringArgumentType.string())
                                                .suggests(MmdSkinCommandSuggestions.ANIMATION_IDS)
                                                .executes(ctx -> setEntityModel(ctx, StringArgumentType.getString(ctx, "animation"), true))
                                                .then(Commands.argument("loop", BoolArgumentType.bool())
                                                        .executes(ctx -> setEntityModel(
                                                                ctx,
                                                                StringArgumentType.getString(ctx, "animation"),
                                                                BoolArgumentType.getBool(ctx, "loop"))))))))
                .then(Commands.literal("clear")
                        .then(Commands.argument("targets", EntityArgument.entities())
                                .suggests(MmdSkinCommandSuggestions.ENTITY_TARGETS)
                                .executes(MmdSkinCommands::clearEntityModel)))
                .then(Commands.literal("type")
                        .executes(MmdSkinCommands::queryAllTypeRules)
                        .then(Commands.argument("entity_type", ResourceLocationArgument.id())
                                .suggests(MmdSkinCommandSuggestions.BOUND_ENTITY_TYPE_IDS)
                                .executes(MmdSkinCommands::queryTypeRule)))
                .then(Commands.argument("targets", EntityArgument.entities())
                        .suggests(MmdSkinCommandSuggestions.ENTITY_TARGETS)
                        .executes(MmdSkinCommands::queryEntityStates));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildListBranch() {
        return Commands.literal("list")
                .then(Commands.literal("models")
                        .executes(ctx -> listModels(ctx, ""))
                        .then(Commands.argument("filter", StringArgumentType.greedyString())
                                .executes(ctx -> listModels(ctx, StringArgumentType.getString(ctx, "filter")))));
    }

    private static int setEntityModel(CommandContext<CommandSourceStack> ctx, String animation, boolean loop)
            throws CommandSyntaxException {
        return setEntityModel(ctx, animation, loop, true);
    }

    private static int setEntityModel(CommandContext<CommandSourceStack> ctx, String animation, boolean loop, boolean forced)
            throws CommandSyntaxException {
        String model = StringArgumentType.getString(ctx, "model");
        if (!ModelStateApi.isValidId(model)) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.invalid_model",
                    "Invalid MMD model name: %s", model));
            return 0;
        }
        if (animation != null && !animation.isEmpty() && !ModelStateApi.isValidId(animation)) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.invalid_animation",
                    "Invalid MMD animation name: %s", animation));
            return 0;
        }
        int updated = 0;
        for (Entity entity : EntityArgument.getEntities(ctx, "targets")) {
            if (entity instanceof LivingEntity living && (forced
                    ? ModelStateApi.setState(living, model, animation, loop)
                    : ModelStateApi.assignModel(living, model))) {
                updated++;
            }
        }
        if (updated == 0) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.no_eligible_entity",
                    "No eligible living entity found"));
            return 0;
        }
        final int count = updated;
        if (animation == null || animation.isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                    "message.mmdskin.command.set_model.success",
                    "Bound MMD model \"%s\" to %s entity(s)", model, count), true);
        } else {
            ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                    "message.mmdskin.command.set_model_anim.success",
                    "Bound MMD model \"%s\" (animation: %s, loop=%s) to %s entity(s)",
                    model, animation, loop, count), true);
        }
        return count;
    }

    private static int setEntityAnimation(CommandContext<CommandSourceStack> ctx, boolean loop)
            throws CommandSyntaxException {
        String animation = StringArgumentType.getString(ctx, "animation");
        if (!ModelStateApi.isValidId(animation)) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.invalid_animation",
                    "Invalid MMD animation name: %s", animation));
            return 0;
        }
        int updated = 0;
        for (Entity entity : EntityArgument.getEntities(ctx, "targets")) {
            if (entity instanceof LivingEntity living && ModelStateApi.setAnimation(living, animation, loop)) {
                updated++;
            }
        }
        if (updated == 0) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.no_bound_entity_for_anim",
                    "No entity with a bound MMD model found; bind a model first using /mmdskin set model"));
            return 0;
        }
        final int count = updated;
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "message.mmdskin.command.set_animation.success",
                "Set MMD animation \"%s\" (loop=%s) on %s entity(s)", animation, loop, count), true);
        return count;
    }

    private static int clearEntityModel(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        int updated = 0;
        for (Entity entity : EntityArgument.getEntities(ctx, "targets")) {
            if (entity instanceof LivingEntity living && ModelStateApi.clearState(living)) {
                updated++;
            }
        }
        if (updated == 0) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.no_eligible_entity",
                    "No eligible living entity found"));
            return 0;
        }
        final int count = updated;
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "message.mmdskin.command.clear_model.success",
                "Cleared MMD model binding for %s entity(s)", count), true);
        return count;
    }

    private static int clearEntityAnimation(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        int updated = 0;
        for (Entity entity : EntityArgument.getEntities(ctx, "targets")) {
            if (entity instanceof LivingEntity living && ModelStateApi.clearAnimation(living)) {
                updated++;
            }
        }
        if (updated == 0) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.no_bound_entity_for_anim",
                    "No entity with a bound MMD model found; bind a model first using /mmdskin set model"));
            return 0;
        }
        final int count = updated;
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "message.mmdskin.command.clear_animation.success",
                "Cleared scripted animation for %s entity(s)", count), true);
        return count;
    }

    private static int setTypeModel(CommandContext<CommandSourceStack> ctx, String animation, boolean loop) {
        ResourceLocation typeId = ResourceLocationArgument.getId(ctx, "entity_type");
        if (!validateMutableEntityType(ctx.getSource(), typeId)) {
            return 0;
        }
        String model = StringArgumentType.getString(ctx, "model");
        if (!ModelStateApi.isValidId(model)) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.invalid_model",
                    "Invalid MMD model name: %s", model));
            return 0;
        }
        if (animation != null && !animation.isEmpty() && !ModelStateApi.isValidId(animation)) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.invalid_animation",
                    "Invalid MMD animation name: %s", animation));
            return 0;
        }

        EntityTypeModelRules.get(ctx.getSource().getServer())
                .setModel(typeId.toString(), model, animation, loop);
        var result = EntityTypeModelRuleService.refreshType(ctx.getSource().getServer(), typeId.toString());
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "message.mmdskin.command.set_type_model.success",
                "Saved type rule %s -> \"%s\"; applied to %s loaded entity(s) (%s explicit overrides preserved)",
                typeId.toString(), model, result.applied(), result.skippedExplicit()), true);
        return Math.max(1, result.applied());
    }

    private static int setTypeAnimation(CommandContext<CommandSourceStack> ctx, boolean loop) {
        ResourceLocation typeId = ResourceLocationArgument.getId(ctx, "entity_type");
        if (!validateMutableEntityType(ctx.getSource(), typeId)) {
            return 0;
        }
        String animation = StringArgumentType.getString(ctx, "animation");
        try {
            EntityTypeModelRules.get(ctx.getSource().getServer())
                    .setAnimation(typeId.toString(), animation, loop);
        } catch (IllegalArgumentException | IllegalStateException e) {
            ctx.getSource().sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
        var result = EntityTypeModelRuleService.refreshType(ctx.getSource().getServer(), typeId.toString());
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "message.mmdskin.command.set_type_anim.success",
                "Updated type rule %s animation -> \"%s\" (loop=%s); synced %s entity(s)",
                typeId.toString(), animation, loop, result.applied()), true);
        return Math.max(1, result.applied());
    }

    private static int clearTypeRule(CommandContext<CommandSourceStack> ctx, boolean animationOnly) {
        ResourceLocation typeId = ResourceLocationArgument.getId(ctx, "entity_type");
        var rules = EntityTypeModelRules.get(ctx.getSource().getServer());
        if (animationOnly) {
            if (rules.clearAnimation(typeId.toString()) == null) {
                ctx.getSource().sendFailure(Component.translatableWithFallback(
                        "message.mmdskin.command.type_rule.not_found",
                        "No MMD model rule configured for %s", typeId.toString()));
                return 0;
            }
            var result = EntityTypeModelRuleService.refreshType(ctx.getSource().getServer(), typeId.toString());
            ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                    "message.mmdskin.command.clear_type_anim.success",
                    "Cleared animation on type rule %s; synced %s entity(s)",
                    typeId.toString(), result.applied()), true);
            return 1;
        }
        if (!rules.clear(typeId.toString())) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.type_rule.not_found",
                    "No MMD model rule configured for %s", typeId.toString()));
            return 0;
        }
        var result = EntityTypeModelRuleService.refreshType(ctx.getSource().getServer(), typeId.toString());
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "message.mmdskin.command.clear_type.success",
                "Cleared type rule %s; reverted %s entity(s) (%s explicit overrides preserved)",
                typeId.toString(), result.applied(), result.skippedExplicit()), true);
        return 1;
    }

    private static int queryEntityStates(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Collection<? extends Entity> entities = EntityArgument.getEntities(ctx, "targets");
        int reported = 0;
        for (Entity entity : entities) {
            if (!(entity instanceof LivingEntity living)) {
                continue;
            }
            reported++;
            ModelStateApi.BindingInfo info = ModelStateApi.getBindingInfo(living);
            String label = living.getName().getString() + " (" + living.getUUID() + ")";
            if (info == null) {
                ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                        "message.mmdskin.command.state.none",
                        "%s: no MMD model bound", label), false);
            } else {
                String sourceLabel = info.source() == ModelStateApi.Source.ENTITY ? "entity" : "type";
                String animSummary = info.state().animationId().isEmpty()
                        ? "-"
                        : info.state().animationId() + " (loop=" + info.state().loop() + ")";
                ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                        "message.mmdskin.command.state.entry",
                        "%s: model=\"%s\", animation=%s, source=%s",
                        label, info.state().modelId(), animSummary, info.forced() ? "entity (forced)" : sourceLabel), false);
            }
        }
        if (reported == 0) {
            ctx.getSource().sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.no_eligible_entity",
                    "No eligible living entity found"));
        }
        return reported;
    }

    private static int queryAllTypeRules(CommandContext<CommandSourceStack> ctx) {
        var rules = EntityTypeModelRules.get(ctx.getSource().getServer()).allRules();
        if (rules.isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                    "message.mmdskin.command.state_type.empty",
                    "No entity type MMD model rules configured in this world"), false);
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "message.mmdskin.command.state_type.header",
                "Configured entity type MMD model rules (%s):", rules.size()), false);
        rules.forEach((typeId, rule) -> {
            String animPart = rule.animationId().isEmpty()
                    ? ""
                    : ", animation=" + rule.animationId() + " (loop=" + rule.loop() + ")";
            ctx.getSource().sendSuccess(() -> Component.literal("  " + typeId + " -> \"" + rule.modelId() + "\"" + animPart), false);
        });
        return rules.size();
    }

    private static int queryTypeRule(CommandContext<CommandSourceStack> ctx) {
        ResourceLocation typeId = ResourceLocationArgument.getId(ctx, "entity_type");
        var rule = EntityTypeModelRules.get(ctx.getSource().getServer()).getRule(typeId.toString());
        if (rule == null) {
            ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                    "message.mmdskin.command.type_rule.not_found",
                    "No MMD model rule configured for %s", typeId.toString()), false);
            return 0;
        }
        String animSummary = rule.animationId().isEmpty()
                ? "-"
                : rule.animationId() + " (loop=" + rule.loop() + ")";
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "message.mmdskin.command.state_type.entry",
                "%s -> model=\"%s\", animation=%s",
                typeId.toString(), rule.modelId(), animSummary), false);
        return 1;
    }

    private static int listModels(CommandContext<CommandSourceStack> ctx, String filter) {
        String query = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);
        List<ModelCatalogEntry> models = ModelCatalogEntry.scanModels().stream()
                .filter(entry -> query.isEmpty() || entry.getFolderName().toLowerCase(Locale.ROOT).contains(query)
                        || entry.getDisplayName().toLowerCase(Locale.ROOT).contains(query))
                .toList();
        if (models.isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                    "message.mmdskin.command.list_models.empty",
                    "No MMD models found matching \"%s\"", filter == null ? "" : filter), false);
            return 0;
        }
        int limit = Math.min(models.size(), 40);
        ctx.getSource().sendSuccess(() -> Component.translatableWithFallback(
                "message.mmdskin.command.list_models.header",
                "Available MMD models (%s):", models.size()), false);
        for (int i = 0; i < limit; i++) {
            ModelCatalogEntry entry = models.get(i);
            String line = "  " + MmdSkinCommandSuggestions.escapeIfRequired(entry.getFolderName())
                    + " [" + entry.getDisplayName() + "] (" + entry.getFormatDescription()
                    + ", " + entry.getFormattedSize() + ")";
            ctx.getSource().sendSuccess(() -> Component.literal(line), false);
        }
        if (models.size() > limit) {
            int remaining = models.size() - limit;
            ctx.getSource().sendSuccess(() -> Component.literal("  ... +" + remaining + " more"), false);
        }
        return models.size();
    }

    private static boolean validateMutableEntityType(CommandSourceStack source, ResourceLocation typeId) {
        if (!BuiltInRegistries.ENTITY_TYPE.containsKey(typeId)) {
            source.sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.unknown_entity_type",
                    "Unknown entity type: %s", typeId.toString()));
            return false;
        }
        EntityType<?> entityType = BuiltInRegistries.ENTITY_TYPE.get(typeId);
        if (entityType == EntityType.PLAYER) {
            source.sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.player_type_unsupported",
                    "Use /mmdskin set model <player> <model> for players instead of type rules"));
            return false;
        }
        if (MobReplacementTargets.isMaidType(typeId)) {
            source.sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.maid_type_unsupported",
                    "Touhou Little Maid entities use the dedicated Maid MMD integration"));
            return false;
        }
        if (!MobReplacementTargets.isSupported(entityType)) {
            source.sendFailure(Component.translatableWithFallback(
                    "message.mmdskin.command.non_living_type_unsupported",
                    "Entity type %s is not a supported living entity", typeId.toString()));
            return false;
        }
        return true;
    }
}
