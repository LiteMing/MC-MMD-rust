package com.shiroha.mmdskin.command;

import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MmdSkinCommandSuggestionsTest {
    @Test
    void escapesOnlyWhenRequiredByBrigadier() {
        assertEquals("miku_v2-0.1+a", MmdSkinCommandSuggestions.escapeIfRequired("miku_v2-0.1+a"));
        assertEquals("\"Hatsune Miku\"", MmdSkinCommandSuggestions.escapeIfRequired("Hatsune Miku"));
        assertEquals("\"宝改-幽々子\"", MmdSkinCommandSuggestions.escapeIfRequired("宝改-幽々子"));
        assertEquals("\"a\\\"b\\\\c\"", MmdSkinCommandSuggestions.escapeIfRequired("a\"b\\c"));
        assertEquals("\"\"", MmdSkinCommandSuggestions.escapeIfRequired(""));
    }

    @Test
    void suggestsQuotedUnicodeAndSubstringModelsCleanly() {
        var candidates = List.of(
                new MmdSkinCommandSuggestions.QuotedCandidate("Reimu", Component.literal("PMX · 5.0 MB")),
                new MmdSkinCommandSuggestions.QuotedCandidate("宝改-幽々子", Component.literal("PMX · 12.4 MB")),
                new MmdSkinCommandSuggestions.QuotedCandidate("Hatsune Miku", Component.literal("PMX · 8.1 MB")));

        // Unquoted CJK substring query
        Suggestions s1 = MmdSkinCommandSuggestions.suggestQuotedCandidates(
                candidates, new SuggestionsBuilder("/mmdskin set model @s 幽", 22)).join();
        assertEquals(List.of("\"宝改-幽々子\""), s1.getList().stream().map(Suggestion::getText).toList());

        // Quoted prefix query
        Suggestions s2 = MmdSkinCommandSuggestions.suggestQuotedCandidates(
                candidates, new SuggestionsBuilder("/mmdskin set model @s \"hatsune", 22)).join();
        assertEquals(List.of("\"Hatsune Miku\""), s2.getList().stream().map(Suggestion::getText).toList());

        // Empty query returns all properly formatted
        Suggestions s3 = MmdSkinCommandSuggestions.suggestQuotedCandidates(
                candidates, new SuggestionsBuilder("/mmdskin set model @s ", 22)).join();
        assertEquals(3, s3.getList().size());
    }

    @Test
    void ranksCrosshairTargetFirstThenDistanceThenOtherSelectors() {
        String farUuid = UUID.fromString("00000000-0000-0000-0000-000000000001").toString();
        String nearUuid = UUID.fromString("00000000-0000-0000-0000-000000000002").toString();
        String crosshairUuid = UUID.fromString("00000000-0000-0000-0000-000000000003").toString();
        StringRange range = StringRange.between(19, 19);

        var farTip = Component.translatableWithFallback(
                EntityTargetSuggestions.TOOLTIP, "%s · %s · %s m", "Zombie", "minecraft:zombie", "18.5", "18.5123");
        var nearTip = Component.translatableWithFallback(
                EntityTargetSuggestions.TOOLTIP_BOUND, "%1$s · %2$s · %3$s m [MMD: %5$s]",
                "Villager", "minecraft:villager", "3.2", "3.204", "宝改-幽々子");
        var crosshairTip = Component.translatableWithFallback(
                EntityTargetSuggestions.TOOLTIP, "%s · %s · %s m", "Rumia", "youkaishomecoming:rumia", "7.8", "7.812");

        var vanilla = List.of(
                new Suggestion(range, "@e"),
                new Suggestion(range, farUuid, farTip),
                new Suggestion(range, "Steve"),
                new Suggestion(range, crosshairUuid, crosshairTip),
                new Suggestion(range, nearUuid, nearTip));

        List<Suggestion> ranked = EntityTargetSuggestions.rank(vanilla, crosshairUuid);
        assertEquals(List.of(crosshairUuid, nearUuid, farUuid, "@e", "Steve"),
                ranked.stream().map(Suggestion::getText).toList());

        assertTrue(EntityTargetSuggestions.isUuid(crosshairUuid));
        assertFalse(EntityTargetSuggestions.isUuid("@e"));
        assertEquals("Villager · minecraft:villager · 3.2 m [MMD: 宝改-幽々子]", nearTip.getString());
    }

    @Test
    void ranksByDistanceAfterComponentJsonRoundTripAndComponentArgs() {
        String alphaFirstFarUuid = "00000000-0000-0000-0000-00000000000a";
        String alphaMidMidUuid = "77777777-0000-0000-0000-00000000000b";
        String alphaLastNearUuid = "ffffffff-0000-0000-0000-00000000000c";
        StringRange range = StringRange.between(19, 19);

        Component farTip = Component.Serializer.fromJson(Component.Serializer.toJson(
                Component.translatableWithFallback(
                        EntityTargetSuggestions.TOOLTIP, "%s · %s · %s m",
                        "Zombie", "minecraft:zombie", "22.4", "22.415")));
        Component midTip = Component.translatableWithFallback(
                EntityTargetSuggestions.TOOLTIP, "%s · %s · %s m",
                "Cow", "minecraft:cow", "9.1", Component.literal("9.102"));
        Component nearTip = Component.Serializer.fromJson(Component.Serializer.toJson(
                Component.translatableWithFallback(
                        EntityTargetSuggestions.TOOLTIP_BOUND, "%1$s · %2$s · %3$s m [MMD: %5$s]",
                        "Keqing", "cchat:npc", "2.3", "2.311", "刻晴")));

        var alphabetical = List.of(
                new Suggestion(range, alphaFirstFarUuid, farTip),
                new Suggestion(range, alphaMidMidUuid, midTip),
                new Suggestion(range, alphaLastNearUuid, nearTip),
                new Suggestion(range, "@e"));

        List<Suggestion> ranked = EntityTargetSuggestions.rank(alphabetical, "");
        assertEquals(List.of(alphaLastNearUuid, alphaMidMidUuid, alphaFirstFarUuid, "@e"),
                ranked.stream().map(Suggestion::getText).toList());
    }

    @Test
    void leavesNonMmdSuggestionsUntouched() {
        String uuidA = "00000000-0000-0000-0000-000000000001";
        String uuidB = "ffffffff-0000-0000-0000-000000000002";
        StringRange range = StringRange.between(10, 10);
        var ysmTip = Component.translatableWithFallback(
                "ysm.command.target.entity", "%s · %s · %s m", "Villager", "minecraft:villager", "1.5", "1.5");
        var foreign = List.of(
                new Suggestion(range, uuidB, ysmTip),
                new Suggestion(range, uuidA, ysmTip));

        assertSame(foreign, EntityTargetSuggestions.rank(foreign, uuidA));
    }

    @Test
    void mergesCrosshairWithoutDuplicates() {
        String uuid = UUID.randomUUID().toString();
        StringRange range = StringRange.between(19, 19);
        var remoteTip = Component.translatableWithFallback(
                EntityTargetSuggestions.TOOLTIP, "%s · %s · %s m", "Mob", "minecraft:cow", "5.0", "5.0");
        var localTip = Component.translatableWithFallback(
                EntityTargetSuggestions.TOOLTIP_BOUND, "%1$s · %2$s · %3$s m [MMD: %5$s]",
                "Mob", "minecraft:cow", "4.9", "4.9", "Reimu");

        var remote = new Suggestions(range, List.of(new Suggestion(range, uuid, remoteTip)));
        var crosshair = new Suggestions(range, List.of(new Suggestion(range, uuid, localTip)));

        Suggestions merged = EntityTargetSuggestions.mergeCrosshair("/mmdskin set model ", remote, crosshair);
        assertEquals(1, merged.getList().size());
        assertEquals(localTip, merged.getList().get(0).getTooltip());
    }
}