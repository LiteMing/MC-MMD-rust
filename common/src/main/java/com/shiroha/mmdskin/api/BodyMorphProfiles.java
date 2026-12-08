package com.shiroha.mmdskin.api;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.api.BodyInteractionApi.Sample;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.GsonHelper;
import net.minecraft.util.profiling.ProfilerFiller;
import org.apache.logging.log4j.LogManager;

/** Server datapack definitions for named PMX parts and their transitions. */
public class BodyMorphProfiles extends SimpleJsonResourceReloadListener {
    private record Catalog(Map<String, List<Rule>> rules, Map<String, List<ProfilePart>> parts, Set<String> phasedSleep) {}
    private static volatile Catalog catalog = new Catalog(Map.of(), Map.of(), Set.of());

    public BodyMorphProfiles() {
        super(new Gson(), "mmd_body_profiles");
    }

    @Override
    protected void apply(Map<ResourceLocation, JsonElement> data, ResourceManager manager, ProfilerFiller profiler) {
        catalog = compile(data);
        LogManager.getLogger().info("Loaded body morph profiles for {} models", catalog.rules.size());
    }

    static List<Rule> rules(String model) {
        return catalog.rules.getOrDefault(model, List.of());
    }

    static List<ProfilePart> parts(String model) {
        return catalog.parts.getOrDefault(model, List.of());
    }

    static boolean phasedSleep(String model) { return catalog.phasedSleep.contains(model); }

    static Set<String> phasedSleepModels() { return catalog.phasedSleep; }

    static Rule matchingRule(Sample sample, List<Rule> rules, Map<String, Float> weights,
                             Predicate<Rule> hasRequiredPose, boolean includeBelowThreshold) {
        return matchingRule(sample, rules, weights, hasRequiredPose, rule -> true, includeBelowThreshold);
    }

    static Rule matchingRule(Sample sample, List<Rule> rules, Map<String, Float> weights,
                             Predicate<Rule> hasRequiredPose, Predicate<Rule> permitted, boolean includeBelowThreshold) {
        return matchingRule(sample, rules, weights, Set.of(), hasRequiredPose, permitted, includeBelowThreshold);
    }
    static Rule matchingRule(Sample sample, List<Rule> rules, Map<String, Float> weights, Set<String> hiddenMaterials,
                             Predicate<Rule> hasRequiredPose, Predicate<Rule> permitted, boolean includeBelowThreshold) {
        Rule nearest = null;
        float progress = 0;
        for (Rule rule : rules) {
            if (!rule.matches(sample) || !permitted.test(rule) || !rule.prerequisites(weights, hiddenMaterials)
                    || rule.change() != null && (!rule.change().applies(weights) || !hasRequiredPose.test(rule))
                    || rule.materialChange() != null && !rule.applies(weights, hiddenMaterials)) continue;
            if (rule.crossed(sample)) return rule;
            if (includeBelowThreshold && rule.isStateChange()) {
                float candidate = rule.pullProgress(sample);
                if (candidate > progress) {
                    progress = candidate;
                    nearest = rule;
                }
            }
        }
        return nearest;
    }

    static Map<String, List<Rule>> load(Map<ResourceLocation, JsonElement> data) {
        return compile(data).rules;
    }

    private static Catalog compile(Map<ResourceLocation, JsonElement> data) {
        var byModel = new HashMap<String, List<Rule>>();
        var partsByModel = new HashMap<String, List<ProfilePart>>();
        var phasedSleep = new HashSet<String>();
        var registered = new HashSet<ResourceLocation>();
        data.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            try {
                var profile = parse(entry.getKey(), entry.getValue().getAsJsonObject());
                for (Rule rule : profile.rules) {
                    if (registered.contains(rule.id)) throw invalid("Duplicate transition " + rule.id);
                }
                profile.rules.forEach(rule -> registered.add(rule.id));
                if (profile.phasedSleep) phasedSleep.addAll(profile.models);
                for (String model : profile.models) {
                    byModel.computeIfAbsent(model, key -> new ArrayList<>()).addAll(profile.rules);
                    var parts = partsByModel.computeIfAbsent(model, key -> new ArrayList<>());
                    profile.parts.values().forEach(part -> parts.add(new ProfilePart(entry.getKey(), part)));
                }
            } catch (RuntimeException e) {
                LogManager.getLogger().error("Invalid body morph profile {}: {}", entry.getKey(), e.getMessage());
            }
        });
        byModel.replaceAll((model, definitions) -> List.copyOf(definitions));
        partsByModel.replaceAll((model, parts) -> List.copyOf(parts));
        return new Catalog(Map.copyOf(byModel), Map.copyOf(partsByModel), Set.copyOf(phasedSleep));
    }

    record Profile(Set<String> models, List<Rule> rules, Map<String, Part> parts, boolean phasedSleep) {}
    record ProfilePart(ResourceLocation profile, Part part) {}
    record Part(String id, Pattern material, Pattern bone, int materialIndex, Point min, Point max) {
        boolean matches(Sample sample) {
            return matches(sample.material(), sample.bone(), sample.materialIndex(), sample.rest());
        }

        boolean matches(String materialName, String boneName, int index, Point rest) {
            return (material == null || material.matcher(materialName).matches())
                    && (bone == null || bone.matcher(boneName).matches())
                    && (materialIndex < 0 || materialIndex == index)
                    && (min == null || rest != null && min.x() <= rest.x() && rest.x() <= max.x()
                            && min.y() <= rest.y() && rest.y() <= max.y() && min.z() <= rest.z() && rest.z() <= max.z());
        }
    }
    record Change(String morph, float before, float after) {
        boolean applies(Map<String, Float> weights) {
            return weights.getOrDefault(morph, 0f) == before;
        }
    }
    record MaterialChange(Set<String> hide, Set<String> show) {}
    record Pose(String root, String middle, String tip, int holdTicks) {}
    record Rule(ResourceLocation profile, ResourceLocation id, Part part, Point direction, String inputMorph,
                ResourceLocation inputItem, Map<String, String> inputItemNbt, float threshold, boolean atMost,
                Change change, MaterialChange materialChange, Map<String, Float> requiredMorphs,
                Map<String, Float> maxMorphs, Set<ResourceLocation> requiredPoses, boolean requireAllPoses,
                Pose pose, Set<String> requiredHiddenMaterials, Set<String> requiredVisibleMaterials,
                String guideLabel, int refitTicks) {
        boolean isStateChange() { return change != null || materialChange != null; }
        boolean matches(Sample sample) {
            if (inputItem != null || part != null && !part.matches(sample)) return false;
            return direction == null ? "adjust".equals(sample.gesture()) && inputMorph.equals(sample.morph())
                    : "pull".equals(sample.gesture()) && sample.pull() != null;
        }

        boolean matchesInputItemNbt(CompoundTag tag) {
            return inputItemNbt.entrySet().stream().allMatch(entry -> tag != null
                    && tag.contains(entry.getKey(), Tag.TAG_STRING)
                    && entry.getValue().equals(tag.getString(entry.getKey())));
        }

        boolean crossed(Sample sample) {
            if (direction == null) return atMost ? sample.weight() <= threshold : sample.weight() >= threshold;
            return pullDistance(sample.pull()) >= threshold;
        }

        private float pullDistance(Point pull) {
            return direction.x() * pull.x() + direction.y() * pull.y() + direction.z() * pull.z();
        }

        float pullProgress(Sample sample) {
            float distance = pullDistance(sample.pull());
            if (distance >= threshold) return 1.0f;
            return Math.max(0, Math.min(Math.nextDown(1.0f), distance / threshold));
        }

        boolean prerequisites(Map<String, Float> weights) { return prerequisites(weights, Set.of()); }
        boolean prerequisites(Map<String, Float> weights, Set<String> hiddenMaterials) {
            return requiredMorphs.entrySet().stream()
                    .allMatch(entry -> weights.getOrDefault(entry.getKey(), 0f) >= entry.getValue())
                    && maxMorphs.entrySet().stream()
                    .allMatch(entry -> weights.getOrDefault(entry.getKey(), 0f) <= entry.getValue())
                    && hiddenMaterials.containsAll(requiredHiddenMaterials)
                    && requiredVisibleMaterials.stream().noneMatch(hiddenMaterials::contains);
        }
        boolean applies(Map<String, Float> weights, Set<String> hiddenMaterials) {
            return change != null ? change.applies(weights)
                    : materialChange == null || materialChange.hide().stream().noneMatch(hiddenMaterials::contains)
                        && materialChange.show().stream().allMatch(hiddenMaterials::contains);
        }
    }

    static Profile parse(ResourceLocation id, JsonObject json) {
        var models = new HashSet<String>();
        for (JsonElement model : GsonHelper.getAsJsonArray(json, "models")) {
            String name = GsonHelper.convertToString(model, "model");
            if (!ModelStateApi.isValidId(name) || !models.add(name)) throw invalid("Invalid or duplicate model " + name);
        }
        if (models.isEmpty()) throw invalid("Expected at least one model");

        var parts = new LinkedHashMap<String, Part>();
        GsonHelper.getAsJsonObject(json, "parts", new JsonObject()).entrySet().forEach(entry -> {
            var selectors = entry.getValue().getAsJsonObject();
            var material = pattern(selectors, "material");
            var bone = pattern(selectors, "bone");
            int index = GsonHelper.getAsInt(selectors, "material_index", -1);
            Point min = selectors.has("rest_min") ? vector(selectors, "rest_min") : null;
            Point max = selectors.has("rest_max") ? vector(selectors, "rest_max") : null;
            if (entry.getKey().isBlank() || index < -1 || (min == null) != (max == null)
                    || min != null && (min.x() > max.x() || min.y() > max.y() || min.z() > max.z())
                    || material == null && bone == null && min == null && index < 0)
                throw invalid("Invalid part " + entry.getKey());
            parts.put(entry.getKey(), new Part(entry.getKey(), material, bone, index, min, max));
        });

        var transitions = new LinkedHashMap<ResourceLocation, Rule>();
        for (JsonElement element : GsonHelper.getAsJsonArray(json, "transitions")) {
            Rule rule = parseRule(id, parts, element.getAsJsonObject());
            if (transitions.putIfAbsent(rule.id, rule) != null) throw invalid("Duplicate transition " + rule.id);
        }
        for (Rule rule : transitions.values()) {
            var roots = new HashSet<String>();
            for (var poseId : rule.requiredPoses) {
                Rule source = transitions.get(poseId);
                if (source == null || source.pose == null) throw invalid("Unknown pose " + poseId + " for " + rule.id);
                if (rule.requireAllPoses && !roots.add(source.pose.root())) {
                    throw invalid("Required poses share an arm root for " + rule.id);
                }
            }
        }
        return new Profile(Set.copyOf(models), List.copyOf(transitions.values()), Map.copyOf(parts),
                GsonHelper.getAsBoolean(json, "phased_default_sleep", false));
    }

    private static Rule parseRule(ResourceLocation profile, Map<String, Part> parts, JsonObject json) {
        var id = new ResourceLocation(GsonHelper.getAsString(json, "id"));
        String partId = GsonHelper.getAsString(json, "part", "");
        Part part = parts.get(partId);
        if (!partId.isEmpty() && part == null) throw invalid("Unknown part " + partId + " for " + id);
        String gesture = GsonHelper.getAsString(json, "gesture");
        Point direction = null;
        String inputMorph = "";
        ResourceLocation inputItem = null;
        Map<String, String> inputItemNbt = Map.of();
        boolean atMost = false;
        float threshold = 0;
        if ("ctrl".equals(gesture)) {
            if (part == null) throw invalid("Ctrl requires a part for " + id);
            direction = direction(json);
            threshold = GsonHelper.getAsFloat(json, "threshold");
            if (!(threshold > 0 && threshold <= 256)) throw invalid("Invalid drag threshold for " + id);
        } else if ("alt".equals(gesture)) {
            inputMorph = name(GsonHelper.getAsString(json, "input_morph"));
            atMost = GsonHelper.getAsBoolean(json, "at_most", false);
            threshold = weight(GsonHelper.getAsFloat(json, "threshold"));
        } else if ("item_use".equals(gesture)) {
            if (part == null) throw invalid("Item use requires a part for " + id);
            inputItem = new ResourceLocation(GsonHelper.getAsString(json, "item"));
            inputItemNbt = stringMap(json, "input_item_nbt");
        } else if (json.has("input_item_nbt")) {
            throw invalid("Item NBT selector requires item use for " + id);
        } else {
            throw invalid("Unknown gesture " + gesture + " for " + id);
        }

        var requiredMorphs = morphLimits(json, "requires_morphs");
        var maxMorphs = morphLimits(json, "max_morphs");
        var requiredPoses = new HashSet<ResourceLocation>();
        boolean requireAllPoses = json.has("requires_all_poses");
        if (requireAllPoses && json.has("requires_any_pose")) throw invalid("Choose one pose requirement for " + id);
        String poseField = requireAllPoses ? "requires_all_poses" : "requires_any_pose";
        if (json.has(poseField)) {
            for (var value : GsonHelper.getAsJsonArray(json, poseField)) {
                requiredPoses.add(new ResourceLocation(GsonHelper.convertToString(value, "pose ID")));
            }
            if (requiredPoses.isEmpty()) throw invalid("Expected a pose prerequisite for " + id);
        }

        Change change = null;
        MaterialChange materialChange = null;
        Pose pose = null;
        int outcomes = (json.has("set_morph") ? 1 : 0) + (json.has("hold_pose") ? 1 : 0) + (json.has("set_materials") ? 1 : 0);
        if (outcomes != 1) throw invalid("Expected one outcome for " + id);
        if (json.has("set_morph")) {
            var spec = GsonHelper.getAsJsonObject(json, "set_morph");
            change = new Change(name(GsonHelper.getAsString(spec, "name")),
                    weight(GsonHelper.getAsFloat(spec, "from", 0)), weight(GsonHelper.getAsFloat(spec, "to", 1)));
            if (change.before == change.after) throw invalid("Unchanged weight for " + id);
        } else if (json.has("set_materials")) {
            var spec = GsonHelper.getAsJsonObject(json, "set_materials");
            Set<String> hide = materialNames(spec, "hide"), show = materialNames(spec, "show");
            if (hide.isEmpty() && show.isEmpty() || hide.stream().anyMatch(show::contains)) throw invalid("Invalid material change for " + id);
            materialChange = new MaterialChange(hide, show);
        } else {
            if (direction == null || !requiredPoses.isEmpty()) throw invalid("Invalid pose outcome for " + id);
            var spec = GsonHelper.getAsJsonObject(json, "hold_pose");
            int ticks = GsonHelper.getAsInt(spec, "ticks", 200);
            if (ticks <= 0) throw invalid("Invalid hold duration for " + id);
            pose = new Pose(name(GsonHelper.getAsString(spec, "root")), name(GsonHelper.getAsString(spec, "middle")),
                    name(GsonHelper.getAsString(spec, "tip")), ticks);
        }
        Set<String> requiresHidden = materialNames(json, "requires_hidden_materials");
        Set<String> requiresVisible = materialNames(json, "requires_visible_materials");
        String defaultLabel = change != null ? change.morph() : materialChange != null
                ? java.util.stream.Stream.concat(materialChange.hide().stream(), materialChange.show().stream()).findFirst().orElse(id.getPath())
                : pose.root();
        String guideLabel = name(GsonHelper.getAsString(json, "guide_label", defaultLabel));
        int refitTicks = GsonHelper.getAsInt(json, "refit_ticks", 0);
        if (refitTicks < 0 || refitTicks > 40 || refitTicks > 0 && inputItem == null) {
            throw invalid("Refit requires item use and 1–40 ticks for " + id);
        }
        return new Rule(profile, id, part, direction, inputMorph, inputItem, inputItemNbt, threshold, atMost, change,
                materialChange, requiredMorphs, maxMorphs, Set.copyOf(requiredPoses), requireAllPoses, pose,
                requiresHidden, requiresVisible, guideLabel, refitTicks);
    }

    private static Set<String> materialNames(JsonObject json, String field) {
        if (!json.has(field)) return Set.of();
        var result = new LinkedHashSet<String>();
        for (JsonElement value : GsonHelper.getAsJsonArray(json, field)) {
            String material = GsonHelper.convertToString(value, field);
            if (!validMaterialName(material)) throw invalid("Invalid material name in " + field);
            result.add(material);
        }
        return Set.copyOf(result);
    }
    private static boolean validMaterialName(String value) {
        return value != null && !value.isBlank() && value.length() <= 128 && value.chars().noneMatch(Character::isISOControl);
    }

    private static Map<String, String> stringMap(JsonObject json, String field) {
        if (!json.has(field)) return Map.of();
        var values = new LinkedHashMap<String, String>();
        GsonHelper.getAsJsonObject(json, field).entrySet().forEach(entry -> {
            String key = entry.getKey();
            JsonElement value = entry.getValue();
            if (key.isBlank() || key.length() > 128 || key.chars().anyMatch(Character::isISOControl)
                    || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                throw invalid("Expected string item NBT selector for " + field);
            }
            String expected = value.getAsString();
            if (expected.isEmpty() || expected.length() > 128 || expected.chars().anyMatch(Character::isISOControl)) {
                throw invalid("Invalid item NBT selector value for " + field);
            }
            values.put(key, expected);
        });
        if (values.isEmpty()) throw invalid("Expected at least one item NBT selector for " + field);
        return Map.copyOf(values);
    }

    private static Map<String, Float> morphLimits(JsonObject json, String field) {
        var limits = new LinkedHashMap<String, Float>();
        GsonHelper.getAsJsonObject(json, field, new JsonObject()).entrySet().forEach(entry ->
                limits.put(name(entry.getKey()), weight(GsonHelper.convertToFloat(entry.getValue(), "weight"))));
        return Map.copyOf(limits);
    }

    private static Point direction(JsonObject json) {
        Point vector = vector(json, "direction");
        double length = Math.hypot(Math.hypot(vector.x(), vector.y()), vector.z());
        if (!(length > 0)) throw invalid("Direction must be nonzero");
        return new Point((float)(vector.x() / length), (float)(vector.y() / length), (float)(vector.z() / length));
    }

    private static Point vector(JsonObject json, String key) {
        var xyz = GsonHelper.getAsJsonArray(json, key);
        if (xyz.size() != 3) throw invalid(key + " needs three components");
        var vector = new Point(GsonHelper.convertToFloat(xyz.get(0), key),
                GsonHelper.convertToFloat(xyz.get(1), key), GsonHelper.convertToFloat(xyz.get(2), key));
        if (!vector.valid()) throw invalid(key + " must be finite");
        return vector;
    }

    private static Pattern pattern(JsonObject json, String key) {
        return json.has(key) ? Pattern.compile(GsonHelper.getAsString(json, key)) : null;
    }

    private static float weight(float value) {
        if (!(value >= 0 && value <= 1)) throw invalid("Morph weight must be between 0 and 1");
        return value;
    }

    private static String name(String value) {
        if (value.isBlank() || value.length() > 128) throw invalid("Invalid PMX name");
        return value;
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }
}
