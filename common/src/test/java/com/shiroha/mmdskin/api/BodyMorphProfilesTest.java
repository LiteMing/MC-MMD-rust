package com.shiroha.mmdskin.api;

import com.google.gson.JsonParser;
import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.api.BodyInteractionApi.Sample;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BodyMorphProfilesTest {
    private static final ResourceLocation PROFILE = new ResourceLocation("test", "accessories");
    private static final String JSON = """
            {
              "models": ["Model A", "Model B"],
              "parts": {"clasp": {"material": "Metal", "material_index": 7,
                "rest_min": [-2, 0, 0], "rest_max": [0, 3, 2]}},
              "transitions": [
                {"id": "test:slide_clasp", "gesture": "ctrl", "part": "clasp",
                  "direction": [3, 0, -4], "threshold": 2, "requires_morphs": {"Latch": 0.75},
                  "set_morph": {"name": "Clasp", "from": 0.25, "to": 0}},
                {"id": "test:loosen", "gesture": "alt", "part": "clasp",
                  "input_morph": "Open", "threshold": 0.2, "at_most": true,
                  "set_morph": {"name": "Latch"}}
              ]
            }
            """;

    private static Sample pull(Point drag, Point rest, int material) {
        return new Sample(UUID.randomUUID(), "pull", "release", "Model A", "Metal", "Neck",
                "", 0, 0, null, null, rest, material, drag);
    }

    @Test void sharesOneProfileAcrossOptedInModelsAndMatchesAnyConfiguredDirection() {
        var rules = BodyMorphProfiles.load(Map.of(PROFILE, JsonParser.parseString(JSON)));
        assertEquals(rules.get("Model A"), rules.get("Model B"));
        assertFalse(rules.containsKey("Model C"));
        var slide = rules.get("Model A").get(0);
        var rest = new Point(-1, 2, 1);
        var matching = pull(new Point(3, 0, -4), rest, 7);
        assertTrue(slide.matches(matching));
        assertTrue(slide.crossed(matching));
        assertFalse(slide.crossed(pull(new Point(-3, 0, 4), rest, 7)));
        assertFalse(slide.crossed(pull(new Point(0, 10, 0), rest, 7)));
        assertFalse(slide.matches(pull(new Point(3, 0, -4), rest, 8)));
        assertFalse(slide.matches(pull(new Point(3, 0, -4), new Point(1, 2, 1), 7)));
        assertFalse(slide.prerequisites(Map.of("Latch", 0.5f)));
        assertTrue(slide.prerequisites(Map.of("Latch", 0.8f)));
        assertTrue(slide.change().applies(Map.of("Clasp", 0.25f)));
        assertFalse(slide.change().applies(Map.of("Clasp", 0f)));
    }

    @Test void rejectsZeroDirectionAndUnresolvedPoseReferences() {
        var zero = JSON.replace("[3, 0, -4]", "[0, 0, 0]");
        assertThrows(IllegalArgumentException.class,
                () -> BodyMorphProfiles.parse(PROFILE, JsonParser.parseString(zero).getAsJsonObject()));
        var unknown = JSON.replace("\"threshold\": 2,", "\"threshold\": 2, \"requires_any_pose\": [\"test:absent\"],");
        assertThrows(IllegalArgumentException.class,
                () -> BodyMorphProfiles.parse(PROFILE, JsonParser.parseString(unknown).getAsJsonObject()));
    }

    @Test void pullOutlineSharesReleaseDirectionAndPrerequisites() {
        var rules = BodyMorphProfiles.load(Map.of(PROFILE, JsonParser.parseString(JSON))).get("Model A");
        var slide = rules.get(0);
        var rest = new Point(-1, 2, 1);
        var near = pull(new Point(0.9f, 1, -1.2f), rest, 7);
        var ready = pull(new Point(1.2f, 1, -1.6f), rest, 7);
        var weights = Map.of("Clasp", 0.25f, "Latch", 0.75f);

        assertNull(BodyMorphProfiles.matchingRule(near, rules, weights, rule -> true, false));
        assertEquals(slide, BodyMorphProfiles.matchingRule(near, rules, weights, rule -> true, true));
        assertEquals(0.75f, slide.pullProgress(near), 0.00001f);
        assertEquals(slide, BodyMorphProfiles.matchingRule(ready, rules, weights, rule -> true, false));
        assertEquals(slide, BodyMorphProfiles.matchingRule(ready, rules, weights, rule -> true, true));
        assertEquals(1.0f, slide.pullProgress(ready));
        assertEquals(1.0f, slide.pullProgress(pull(new Point(3, 0, -4), rest, 7)));
        assertEquals(0.0f, slide.pullProgress(pull(new Point(-3, 0, 4), rest, 7)));
        assertEquals(0.0f, slide.pullProgress(pull(new Point(0, 3, 0), rest, 7)));
        assertNull(BodyMorphProfiles.matchingRule(ready, rules, Map.of("Clasp", 0.25f), rule -> true, true));
        assertNull(BodyMorphProfiles.matchingRule(ready, rules, Map.of("Latch", 0.75f), rule -> true, true));
        assertNull(BodyMorphProfiles.matchingRule(ready, rules, weights, rule -> false, true));
    }

    @Test void itemUseRequiresAReceiverAndCanRestoreAnExplicitZero() {
        var json = """
                {
                  "models": ["Model A"],
                  "parts": {"clasp": {"bone": "Neck"}},
                  "transitions": [{
                    "id": "test:restore_clasp", "gesture": "item_use", "part": "clasp",
                    "item": "test:clasp", "set_morph": {"name": "Clasp", "from": 1, "to": 0}
                  }]
                }
                """;
        var rule = BodyMorphProfiles.parse(PROFILE, JsonParser.parseString(json).getAsJsonObject()).rules().get(0);
        assertEquals(new ResourceLocation("test", "clasp"), rule.inputItem());
        assertTrue(rule.part().matches("", "Neck", 0, null));
        assertFalse(rule.part().matches("", "Hand", 0, null));
        assertFalse(rule.matches(pull(new Point(3, 0, 0), null, 0)));
        assertTrue(rule.change().applies(Map.of("Clasp", 1f)));
        assertFalse(rule.change().applies(Map.of("Clasp", 0f)));
        assertEquals(0f, rule.change().after());
        var missingPart = json.replace("\"part\": \"clasp\",", "");
        assertThrows(IllegalArgumentException.class,
                () -> BodyMorphProfiles.parse(PROFILE, JsonParser.parseString(missingPart).getAsJsonObject()));
    }

    @Test void itemUseCanSelectOneVariantOfASharedItemByStringNbt() {
        var json = """
                {
                  "models": ["Model A"],
                  "parts": {"skirt": {"material": "Skirt"}},
                  "transitions": [{
                    "id": "test:wear_red_skirt", "gesture": "item_use", "part": "skirt",
                    "item": "test:clothing", "input_item_nbt": {"rest_garment": "red_skirt"},
                    "set_morph": {"name": "Hide Red Skirt", "from": 1, "to": 0}
                  }]
                }
                """;
        var rule = BodyMorphProfiles.parse(PROFILE, JsonParser.parseString(json).getAsJsonObject()).rules().get(0);
        var matching = new CompoundTag();
        matching.putString("rest_garment", "red_skirt");
        var wrongVariant = new CompoundTag();
        wrongVariant.putString("rest_garment", "white_skirt");
        var wrongTagType = new CompoundTag();
        wrongTagType.putInt("rest_garment", 6);

        assertEquals(new ResourceLocation("test", "clothing"), rule.inputItem());
        assertEquals(Map.of("rest_garment", "red_skirt"), rule.inputItemNbt());
        assertTrue(rule.matchesInputItemNbt(matching));
        assertFalse(rule.matchesInputItemNbt(wrongVariant));
        assertFalse(rule.matchesInputItemNbt(wrongTagType));
        assertFalse(rule.matchesInputItemNbt(null));
    }

    @Test void rejectsMalformedItemNbtSelectors() {
        var base = """
                {"models":["Model A"],"parts":{"skirt":{"material":"Skirt"}},
                 "transitions":[{"id":"test:wear_skirt","gesture":"item_use","part":"skirt",
                   "item":"test:clothing","input_item_nbt":%s,"set_morph":{"name":"Hide Skirt"}}]}
                """;
        for (String selector : List.of("{}", "{\"rest_garment\":1}", "{\"rest_garment\":\"\"}")) {
            String json = base.formatted(selector);
            assertThrows(IllegalArgumentException.class,
                    () -> BodyMorphProfiles.parse(PROFILE, JsonParser.parseString(json).getAsJsonObject()));
        }
    }

    @Test void reimuArmProfileMatchesUpperArmForearmWristAndPalmSurfaces() {
        var json = """
                {
                  "models": ["Reimu"],
                  "parts": {
                    "left_arm": {
                      "material": "肌|身体",
                      "bone": "(?:\\\\+)?左(?:腕.*|ひじ.*|手首.*|手捩.*|親指.*|人指.*|中指.*|薬指.*|小指.*)"
                    }
                  },
                  "transitions": [{
                    "id": "test:reimu_arm",
                    "gesture": "ctrl",
                    "part": "left_arm",
                    "direction": [0, 1, 0],
                    "threshold": 4.5,
                    "hold_pose": {"root": "左腕", "middle": "左ひじ", "tip": "左手首", "ticks": 200}
                  }]
                }
                """;
        var rule = BodyMorphProfiles.parse(PROFILE, JsonParser.parseString(json).getAsJsonObject()).rules().get(0);
        var surfaces = List.of(
                pullSurface("身体", "左腕"),
                pullSurface("身体", "左腕捩"),
                pullSurface("身体", "左ひじ"),
                pullSurface("身体", "+左ひじ補助"),
                pullSurface("身体", "左手捩2"),
                pullSurface("身体", "左手首"),
                pullSurface("身体", "左親指２"),
                pullSurface("肌", "左人指３"));

        assertTrue(surfaces.stream().allMatch(rule::matches));
    }

    @Test void parsesMaterialChangesAndHiddenVisiblePrerequisites() {
        var json = JsonParser.parseString("""
                {"models":["Model A"],"parts":{"coat":{"material":"Coat"}},"transitions":[
                  {"id":"test:hide_coat","gesture":"ctrl","part":"coat","direction":[0,1,0],"threshold":2,
                   "guide_label":"Remove coat","set_materials":{"hide":["coat"],"show":["lining"]}},
                  {"id":"test:wear_lining","gesture":"ctrl","part":"coat","direction":[0,1,0],"threshold":2,
                   "requires_hidden_materials":["coat"],"requires_visible_materials":["lining"],
                   "set_materials":{"hide":["lining"]}}]}
                """).getAsJsonObject();
        var rules = BodyMorphProfiles.parse(PROFILE, json).rules();
        assertTrue(rules.get(0).isStateChange());
        assertEquals(Set.of("coat"), rules.get(0).materialChange().hide());
        assertEquals(Set.of("lining"), rules.get(0).materialChange().show());
        var dependent = rules.get(1);
        assertEquals(Set.of("coat"), dependent.requiredHiddenMaterials());
        assertEquals(Set.of("lining"), dependent.requiredVisibleMaterials());
        assertFalse(dependent.prerequisites(Map.of(), Set.of()));
        assertTrue(dependent.prerequisites(Map.of(), Set.of("coat")));
        assertFalse(dependent.prerequisites(Map.of(), Set.of("coat", "lining")));
    }

    private static Sample pullSurface(String material, String bone) {
        return new Sample(UUID.randomUUID(), "pull", "update", "Reimu", material, bone,
                "", 0, 0, null, null, null, -1, new Point(0, 0.5f, 0));
    }
}
