package com.shiroha.mmdskin.entity;

import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.api.ModelStateApi.State;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

/** Save-local server defaults mapping entity types (vanilla and modded) to MMD models, shared across dimensions. */
public final class EntityTypeModelRules extends SavedData {
    public static final String FILE = "mmdskin_entity_type_models";
    private static final int FORMAT_VERSION = 1;

    public record Rule(String revision, String modelId, String animationId, boolean loop) {
        public Rule {
            if (revision == null || revision.isBlank()) {
                throw new IllegalArgumentException("Rule revision must not be blank");
            }
            // Validate modelId & animationId using State's canonical validation rules.
            new State(modelId, animationId == null ? "" : animationId, loop);
            animationId = animationId == null ? "" : animationId;
        }

        public static Rule create(String modelId, String animationId, boolean loop) {
            return new Rule(UUID.randomUUID().toString(), modelId, animationId == null ? "" : animationId, loop);
        }

        public State toState() {
            return new State(modelId, animationId, loop);
        }

        public CompoundTag toTag() {
            CompoundTag tag = new CompoundTag();
            tag.putString("revision", revision);
            tag.putString("model", modelId);
            if (!animationId.isEmpty()) {
                tag.putString("animation", animationId);
            }
            tag.putBoolean("loop", loop);
            return tag;
        }

        public static Rule fromTag(CompoundTag tag) {
            if (tag == null || !tag.contains("model", Tag.TAG_STRING)) {
                return null;
            }
            String rev = tag.contains("revision", Tag.TAG_STRING) && !tag.getString("revision").isBlank()
                    ? tag.getString("revision") : UUID.randomUUID().toString();
            String model = tag.getString("model");
            String anim = tag.contains("animation", Tag.TAG_STRING) ? tag.getString("animation") : "";
            boolean loop = !tag.contains("loop", Tag.TAG_BYTE) || tag.getBoolean("loop");
            try {
                return new Rule(rev, model, anim, loop);
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
    }

    private final Map<String, Rule> rules = new TreeMap<>();

    public static EntityTypeModelRules get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(EntityTypeModelRules::load, EntityTypeModelRules::new, FILE);
    }

    public Rule getRule(String entityTypeId) {
        return entityTypeId == null ? null : rules.get(entityTypeId);
    }

    public Map<String, Rule> allRules() {
        return Collections.unmodifiableMap(rules);
    }

    public Set<String> typeIds() {
        return Collections.unmodifiableSet(rules.keySet());
    }

    public Rule setModel(String entityTypeId, String modelId, String animationId, boolean loop) {
        if (entityTypeId == null || entityTypeId.isBlank()) {
            throw new IllegalArgumentException("Entity type ID must not be blank");
        }
        Rule rule = Rule.create(modelId, animationId, loop);
        rules.put(entityTypeId, rule);
        setDirty();
        return rule;
    }

    public Rule setAnimation(String entityTypeId, String animationId, boolean loop) {
        Rule existing = getRule(entityTypeId);
        if (existing == null) {
            throw new IllegalStateException("No model rule is configured for entity type: " + entityTypeId);
        }
        if (!ModelStateApi.isValidId(animationId)) {
            throw new IllegalArgumentException("Invalid animation ID: " + animationId);
        }
        Rule updated = Rule.create(existing.modelId(), animationId, loop);
        rules.put(entityTypeId, updated);
        setDirty();
        return updated;
    }

    public Rule clearAnimation(String entityTypeId) {
        Rule existing = getRule(entityTypeId);
        if (existing == null) {
            return null;
        }
        Rule updated = Rule.create(existing.modelId(), "", true);
        rules.put(entityTypeId, updated);
        setDirty();
        return updated;
    }

    public boolean clear(String entityTypeId) {
        boolean removed = rules.remove(entityTypeId) != null;
        if (removed) {
            setDirty();
        }
        return removed;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        tag.putInt("version", FORMAT_VERSION);
        CompoundTag entries = new CompoundTag();
        rules.forEach((typeId, rule) -> entries.put(typeId, rule.toTag()));
        tag.put("types", entries);
        return tag;
    }

    public static EntityTypeModelRules load(CompoundTag tag) {
        EntityTypeModelRules result = new EntityTypeModelRules();
        if (tag == null) {
            return result;
        }
        int version = tag.getInt("version");
        if (version != 0 && version != FORMAT_VERSION) {
            throw new IllegalArgumentException("Unsupported MMDSkin entity type model rules version: " + version);
        }
        CompoundTag entries = tag.getCompound("types");
        for (String typeId : entries.getAllKeys()) {
            if (!entries.contains(typeId, Tag.TAG_COMPOUND)) {
                continue;
            }
            Rule rule = Rule.fromTag(entries.getCompound(typeId));
            if (rule != null) {
                result.rules.put(typeId, rule);
            }
        }
        return result;
    }
}
