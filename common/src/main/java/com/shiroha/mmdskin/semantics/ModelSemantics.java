package com.shiroha.mmdskin.semantics;

import java.util.List;
import java.util.Map;

public record ModelSemantics(int schemaVersion, String pmxSha256, String modelId, String source, String updatedAt,
                             Map<HumanoidJoint, String> bones, Map<MorphChannel, String> morphs,
                             Map<String, MaterialSemantic> materials, Map<String, BonePartSemantic> boneParts,
                             List<String> garmentMorphs, Overrides overrides) {
    public ModelSemantics {
        bones = bones == null ? Map.of() : Map.copyOf(bones);
        morphs = morphs == null ? Map.of() : Map.copyOf(morphs);
        materials = materials == null ? Map.of() : Map.copyOf(materials);
        boneParts = boneParts == null ? Map.of() : Map.copyOf(boneParts);
        garmentMorphs = garmentMorphs == null ? List.of() : List.copyOf(garmentMorphs);
    }
    public record MaterialSemantic(String role, String part, String side, String layer, Boolean sensitive, Boolean hideSafe) {
        public MaterialSemantic(String role, String part, String side, String layer, Boolean sensitive) {
            this(role, part, side, layer, sensitive, null);
        }
    }
    public record BonePartSemantic(String part, String side, Boolean sensitive) {}
    public record Overrides(Map<HumanoidJoint, String> bones, Map<MorphChannel, String> morphs,
                            Map<String, MaterialSemantic> materials, Map<String, BonePartSemantic> boneParts) {
        public Overrides {
            bones = bones == null ? Map.of() : Map.copyOf(bones);
            morphs = morphs == null ? Map.of() : Map.copyOf(morphs);
            materials = materials == null ? Map.of() : Map.copyOf(materials);
            boneParts = boneParts == null ? Map.of() : Map.copyOf(boneParts);
        }
        public static Overrides empty() { return new Overrides(Map.of(), Map.of(), Map.of(), Map.of()); }
    }
    public Map<HumanoidJoint, String> mergedBones() { java.util.EnumMap<HumanoidJoint, String> m = new java.util.EnumMap<>(HumanoidJoint.class); m.putAll(bones); if (overrides != null) m.putAll(overrides.bones()); return Map.copyOf(m); }
    public Map<MorphChannel, String> mergedMorphs() { java.util.EnumMap<MorphChannel, String> m = new java.util.EnumMap<>(MorphChannel.class); m.putAll(morphs); if (overrides != null) m.putAll(overrides.morphs()); return Map.copyOf(m); }
}
