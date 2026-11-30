package com.shiroha.mmdskin.command;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.shiroha.mmdskin.api.DigitalHumanApi;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanMood;
import java.util.Collection;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * Brigadier command bridge {@code /mmdskin dh <targets> ...} exposing the mod-agnostic
 * {@link DigitalHumanApi} directly for testing, datapacks, command blocks, and scripts.
 */
final class DigitalHumanCommands {
    private DigitalHumanCommands() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> build() {
        return Commands.literal("dh")
                .then(Commands.argument("targets", EntityArgument.entities())
                        .suggests(MmdSkinCommandSuggestions.ENTITY_TARGETS)
                        .then(buildMoodBranch())
                        .then(buildTimelineBranch())
                        .then(buildMorphBranch())
                        .then(buildGestureBranch())
                        .then(buildWinkBranch())
                        .then(buildThinkBranch())
                        .then(buildVisemeBranch())
                        .then(buildPoseBranch())
                        .then(buildGazeBranch())
                        .then(buildConfigBranch())
                        .then(Commands.literal("status").executes(DigitalHumanCommands::queryStatus))
                        .then(Commands.literal("clear").executes(DigitalHumanCommands::clearAll)));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildMoodBranch() {
        return Commands.literal("mood")
                .then(Commands.literal("clear").executes(DigitalHumanCommands::clearMood))
                .then(Commands.argument("mood", StringArgumentType.word())
                        .suggests(MmdSkinCommandSuggestions.MOOD_IDS)
                        .executes(ctx -> setMood(ctx, 0.90f, 0.0f))
                        .then(Commands.argument("intensity", FloatArgumentType.floatArg(0.05f, 1.0f))
                                .executes(ctx -> setMood(ctx, FloatArgumentType.getFloat(ctx, "intensity"), 0.0f))
                                .then(Commands.argument("seconds", FloatArgumentType.floatArg(0.0f, 3600.0f))
                                        .executes(ctx -> setMood(
                                                ctx,
                                                FloatArgumentType.getFloat(ctx, "intensity"),
                                                FloatArgumentType.getFloat(ctx, "seconds"))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildTimelineBranch() {
        return Commands.literal("timeline")
                .then(Commands.literal("demo").executes(ctx -> setTimeline(ctx, "demo", 0.0f)))
                .then(Commands.literal("clear").executes(DigitalHumanCommands::clearTimeline))
                .then(Commands.argument("spec", StringArgumentType.string())
                        .executes(ctx -> setTimeline(ctx, StringArgumentType.getString(ctx, "spec"), 0.0f))
                        .then(Commands.argument("seconds", FloatArgumentType.floatArg(0.0f, 3600.0f))
                                .executes(ctx -> setTimeline(
                                        ctx,
                                        StringArgumentType.getString(ctx, "spec"),
                                        FloatArgumentType.getFloat(ctx, "seconds")))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildMorphBranch() {
        return Commands.literal("morph")
                .then(Commands.argument("morphName", StringArgumentType.string())
                        .then(Commands.literal("clear").executes(DigitalHumanCommands::clearMorph))
                        .then(Commands.argument("weight", FloatArgumentType.floatArg(0.0f, 1.0f))
                                .executes(ctx -> setMorph(ctx, FloatArgumentType.getFloat(ctx, "weight"), 0.0f))
                                .then(Commands.argument("seconds", FloatArgumentType.floatArg(0.0f, 3600.0f))
                                        .executes(ctx -> setMorph(
                                                ctx,
                                                FloatArgumentType.getFloat(ctx, "weight"),
                                                FloatArgumentType.getFloat(ctx, "seconds"))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildGestureBranch() {
        return Commands.literal("gesture")
                .then(Commands.literal("stop")
                        .executes(ctx -> stopGesture(ctx, 0.25f))
                        .then(Commands.argument("fadeSeconds", FloatArgumentType.floatArg(0.02f, 2.0f))
                                .executes(ctx -> stopGesture(ctx, FloatArgumentType.getFloat(ctx, "fadeSeconds")))))
                .then(Commands.argument("animation", StringArgumentType.string())
                        .suggests(MmdSkinCommandSuggestions.ANIMATION_IDS)
                        .executes(ctx -> playGesture(ctx, 1.0f, false, 0.24f, 0.0f))
                        .then(Commands.argument("weight", FloatArgumentType.floatArg(0.05f, 1.0f))
                                .executes(ctx -> playGesture(ctx, FloatArgumentType.getFloat(ctx, "weight"), false, 0.24f, 0.0f))
                                .then(Commands.argument("loop", BoolArgumentType.bool())
                                        .executes(ctx -> playGesture(
                                                ctx,
                                                FloatArgumentType.getFloat(ctx, "weight"),
                                                BoolArgumentType.getBool(ctx, "loop"),
                                                0.24f, 0.0f))
                                        .then(Commands.argument("seconds", FloatArgumentType.floatArg(0.0f, 3600.0f))
                                                .executes(ctx -> playGesture(
                                                        ctx,
                                                        FloatArgumentType.getFloat(ctx, "weight"),
                                                        BoolArgumentType.getBool(ctx, "loop"),
                                                        0.24f,
                                                        FloatArgumentType.getFloat(ctx, "seconds")))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildWinkBranch() {
        return Commands.literal("wink")
                .executes(ctx -> triggerWink(ctx, false, 0.42f))
                .then(Commands.literal("left")
                        .executes(ctx -> triggerWink(ctx, false, 0.42f))
                        .then(Commands.argument("seconds", FloatArgumentType.floatArg(0.1f, 5.0f))
                                .executes(ctx -> triggerWink(ctx, false, FloatArgumentType.getFloat(ctx, "seconds")))))
                .then(Commands.literal("right")
                        .executes(ctx -> triggerWink(ctx, true, 0.42f))
                        .then(Commands.argument("seconds", FloatArgumentType.floatArg(0.1f, 5.0f))
                                .executes(ctx -> triggerWink(ctx, true, FloatArgumentType.getFloat(ctx, "seconds")))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildThinkBranch() {
        return Commands.literal("think")
                .then(Commands.argument("enabled", BoolArgumentType.bool())
                        .executes(ctx -> setThinking(ctx, BoolArgumentType.getBool(ctx, "enabled"), 0.0f))
                        .then(Commands.argument("seconds", FloatArgumentType.floatArg(0.0f, 120.0f))
                                .executes(ctx -> setThinking(
                                        ctx,
                                        BoolArgumentType.getBool(ctx, "enabled"),
                                        FloatArgumentType.getFloat(ctx, "seconds")))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildVisemeBranch() {
        return Commands.literal("viseme")
                .then(Commands.literal("stop").executes(DigitalHumanCommands::stopSpeech))
                .then(Commands.argument("a", FloatArgumentType.floatArg(0f, 1f))
                        .then(Commands.argument("i", FloatArgumentType.floatArg(0f, 1f))
                                .then(Commands.argument("u", FloatArgumentType.floatArg(0f, 1f))
                                        .then(Commands.argument("e", FloatArgumentType.floatArg(0f, 1f))
                                                .then(Commands.argument("o", FloatArgumentType.floatArg(0f, 1f))
                                                        .executes(ctx -> setViseme(ctx, 0.45f))
                                                        .then(Commands.argument("seconds", FloatArgumentType.floatArg(0.05f, 30.0f))
                                                                .executes(ctx -> setViseme(ctx, FloatArgumentType.getFloat(ctx, "seconds")))))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildPoseBranch() {
        return Commands.literal("head")
                .then(Commands.argument("pitchDeg", FloatArgumentType.floatArg(-25f, 25f))
                        .then(Commands.argument("yawDeg", FloatArgumentType.floatArg(-35f, 35f))
                                .then(Commands.argument("rollDeg", FloatArgumentType.floatArg(-25f, 25f))
                                        .executes(ctx -> setHeadPose(ctx, 0.0f))
                                        .then(Commands.argument("seconds", FloatArgumentType.floatArg(0.0f, 3600.0f))
                                                .executes(ctx -> setHeadPose(ctx, FloatArgumentType.getFloat(ctx, "seconds")))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildGazeBranch() {
        return Commands.literal("gaze")
                .then(Commands.argument("yawDeg", FloatArgumentType.floatArg(-25f, 25f))
                        .then(Commands.argument("pitchDeg", FloatArgumentType.floatArg(-20f, 20f))
                                .executes(ctx -> setGaze(ctx, 0.0f))
                                .then(Commands.argument("seconds", FloatArgumentType.floatArg(0.0f, 3600.0f))
                                        .executes(ctx -> setGaze(ctx, FloatArgumentType.getFloat(ctx, "seconds"))))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildConfigBranch() {
        return Commands.literal("config")
                .then(Commands.literal("auto_mood")
                        .then(Commands.argument("enabled", BoolArgumentType.bool())
                                .executes(ctx -> applyToLiving(ctx,
                                        e -> DigitalHumanApi.setAutoMoodEnabled(e, BoolArgumentType.getBool(ctx, "enabled")),
                                        "Updated auto_mood=" + BoolArgumentType.getBool(ctx, "enabled")))))
                .then(Commands.literal("auto_gesture")
                        .then(Commands.argument("enabled", BoolArgumentType.bool())
                                .executes(ctx -> applyToLiving(ctx,
                                        e -> DigitalHumanApi.setAutoGestureEnabled(e, BoolArgumentType.getBool(ctx, "enabled")),
                                        "Updated auto_gesture=" + BoolArgumentType.getBool(ctx, "enabled")))))
                .then(Commands.literal("gesture_weight_cap")
                        .then(Commands.argument("weight", FloatArgumentType.floatArg(0.0f, 1.0f))
                                .executes(ctx -> applyToLiving(ctx,
                                        e -> DigitalHumanApi.setGestureWeightCap(e, FloatArgumentType.getFloat(ctx, "weight")),
                                        "Updated gesture_weight_cap=" + FloatArgumentType.getFloat(ctx, "weight")))))
                .then(Commands.literal("expression_scale")
                        .then(Commands.argument("scale", FloatArgumentType.floatArg(0.0f, 2.0f))
                                .executes(ctx -> applyToLiving(ctx,
                                        e -> DigitalHumanApi.setExpressionScale(e, FloatArgumentType.getFloat(ctx, "scale")),
                                        "Updated expression_scale=" + FloatArgumentType.getFloat(ctx, "scale")))));
    }

    private static int setMood(CommandContext<CommandSourceStack> ctx, float intensity, float seconds) throws CommandSyntaxException {
        String moodRaw = StringArgumentType.getString(ctx, "mood");
        DigitalHumanMood parsed = DigitalHumanMood.parse(moodRaw);
        if (parsed == null) {
            ctx.getSource().sendFailure(Component.literal("Unknown mood: " + moodRaw));
            return 0;
        }
        return applyToLiving(ctx,
                e -> DigitalHumanApi.setMood(e, parsed.id(), intensity, seconds),
                "Set mood=" + parsed.id() + " (intensity=" + intensity + ", duration=" + seconds + "s)");
    }

    private static int clearMood(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        return applyToLiving(ctx, DigitalHumanApi::clearMood, "Cleared explicit mood");
    }

    private static int setTimeline(CommandContext<CommandSourceStack> ctx, String spec, float seconds) throws CommandSyntaxException {
        return applyToLiving(ctx,
                e -> DigitalHumanApi.setMoodTimeline(e, spec, seconds),
                "Started mood timeline: " + spec);
    }

    private static int clearTimeline(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        return applyToLiving(ctx, DigitalHumanApi::clearTimeline, "Cleared active mood timeline");
    }

    private static int setMorph(CommandContext<CommandSourceStack> ctx, float weight, float seconds) throws CommandSyntaxException {
        String morphName = StringArgumentType.getString(ctx, "morphName");
        return applyToLiving(ctx,
                e -> DigitalHumanApi.setMorph(e, morphName, weight, seconds),
                "Set morph \"" + morphName + "\"=" + weight);
    }

    private static int clearMorph(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        String morphName = StringArgumentType.getString(ctx, "morphName");
        return applyToLiving(ctx,
                e -> DigitalHumanApi.clearMorph(e, morphName),
                "Cleared morph \"" + morphName + "\"");
    }

    private static int playGesture(CommandContext<CommandSourceStack> ctx, float weight, boolean loop,
                                   float fadeSec, float seconds) throws CommandSyntaxException {
        String clip = StringArgumentType.getString(ctx, "animation");
        return applyToLiving(ctx,
                e -> DigitalHumanApi.playGesture(e, clip, weight, loop, fadeSec, seconds),
                "Playing gesture \"" + clip + "\" (weight=" + weight + ", loop=" + loop + ")");
    }

    private static int stopGesture(CommandContext<CommandSourceStack> ctx, float fadeSec) throws CommandSyntaxException {
        return applyToLiving(ctx, e -> DigitalHumanApi.stopGesture(e, fadeSec), "Stopped upper-body gesture");
    }

    private static int triggerWink(CommandContext<CommandSourceStack> ctx, boolean rightEye, float seconds) throws CommandSyntaxException {
        return applyToLiving(ctx,
                e -> DigitalHumanApi.triggerWink(e, rightEye, seconds),
                "Triggered " + (rightEye ? "right" : "left") + " wink (" + seconds + "s)");
    }

    private static int setThinking(CommandContext<CommandSourceStack> ctx, boolean enabled, float seconds) throws CommandSyntaxException {
        return applyToLiving(ctx,
                e -> DigitalHumanApi.setThinking(e, enabled, seconds),
                "Set thinking=" + enabled);
    }

    private static int setViseme(CommandContext<CommandSourceStack> ctx, float seconds) throws CommandSyntaxException {
        float a = FloatArgumentType.getFloat(ctx, "a");
        float i = FloatArgumentType.getFloat(ctx, "i");
        float u = FloatArgumentType.getFloat(ctx, "u");
        float e = FloatArgumentType.getFloat(ctx, "e");
        float o = FloatArgumentType.getFloat(ctx, "o");
        return applyToLiving(ctx,
                ent -> DigitalHumanApi.setViseme(ent, a, i, u, e, o, seconds),
                "Applied viseme (" + a + "," + i + "," + u + "," + e + "," + o + ")");
    }

    private static int stopSpeech(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        return applyToLiving(ctx, DigitalHumanApi::stopSpeech, "Stopped explicit speech/viseme");
    }

    private static int setHeadPose(CommandContext<CommandSourceStack> ctx, float seconds) throws CommandSyntaxException {
        float p = FloatArgumentType.getFloat(ctx, "pitchDeg");
        float y = FloatArgumentType.getFloat(ctx, "yawDeg");
        float r = FloatArgumentType.getFloat(ctx, "rollDeg");
        return applyToLiving(ctx,
                ent -> DigitalHumanApi.setHeadPoseOffset(ent, p, y, r, seconds),
                "Set head offset (" + p + "," + y + "," + r + " deg)");
    }

    private static int setGaze(CommandContext<CommandSourceStack> ctx, float seconds) throws CommandSyntaxException {
        float y = FloatArgumentType.getFloat(ctx, "yawDeg");
        float p = FloatArgumentType.getFloat(ctx, "pitchDeg");
        return applyToLiving(ctx,
                ent -> DigitalHumanApi.setGazeOffset(ent, y, p, seconds),
                "Set gaze offset (yaw=" + y + ", pitch=" + p + " deg)");
    }

    private static int queryStatus(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Collection<? extends Entity> entities = EntityArgument.getEntities(ctx, "targets");
        int count = 0;
        for (Entity entity : entities) {
            if (entity instanceof LivingEntity living) {
                count++;
                String summary = living.getName().getString() + ": " + DigitalHumanApi.statusJson(living);
                ctx.getSource().sendSuccess(() -> Component.literal(summary), false);
            }
        }
        return count;
    }

    private static int clearAll(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        return applyToLiving(ctx, DigitalHumanApi::clearAll, "Reset all digital-human overrides");
    }

    @FunctionalInterface
    private interface EntityAction {
        boolean apply(LivingEntity entity);
    }

    private static int applyToLiving(CommandContext<CommandSourceStack> ctx, EntityAction action, String summary)
            throws CommandSyntaxException {
        Collection<? extends Entity> entities = EntityArgument.getEntities(ctx, "targets");
        int applied = 0;
        for (Entity entity : entities) {
            if (entity instanceof LivingEntity living && action.apply(living)) {
                applied++;
            }
        }
        if (applied == 0) {
            ctx.getSource().sendFailure(Component.literal("No eligible living entity found"));
            return 0;
        }
        int finalApplied = applied;
        ctx.getSource().sendSuccess(() -> Component.literal(summary + " on " + finalApplied + " entity(s)"), true);
        return applied;
    }
}
