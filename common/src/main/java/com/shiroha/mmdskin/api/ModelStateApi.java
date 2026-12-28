package com.shiroha.mmdskin.api;

import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/** Server-thread API for persistent and rule-driven MMD model state on players and living entities. */
public final class ModelStateApi {
    public static final int MAX_ID_LENGTH = 128;
    public static final String NBT_KEY = "mmdskin_model_state";
    public static final String NBT_SUPPRESSED_TYPE_REV_KEY = "mmdskin_suppressed_type_rev";

    public enum Source {
        ENTITY,
        TYPE_RULE
    }

    public record State(String modelId, String animationId, boolean loop) {
        public State {
            if (!validId(modelId) || (animationId == null || !animationId.isEmpty() && !validId(animationId))) {
                throw new IllegalArgumentException("Expected a model folder name and an optional animation ID");
            }
        }
    }

    public record BindingInfo(State state, Source source, String ruleRevision, boolean forced) {
        public BindingInfo(State state, Source source, String ruleRevision) {
            this(state, source, ruleRevision, false);
        }

        public BindingInfo {
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(source, "source");
            ruleRevision = ruleRevision == null ? "" : ruleRevision;
        }
    }

    private static final Map<LivingEntity, BindingInfo> STATES = new WeakHashMap<>();
    private static final Map<LivingEntity, String> SUPPRESSED_TYPE_REVISIONS = new WeakHashMap<>();
    private static volatile BiConsumer<LivingEntity, State> transport;

    private ModelStateApi() {}

    /** Sets an explicit per-entity model and optional VMD/FBX animation ID (persisted to entity NBT). */
    public static boolean setState(LivingEntity entity, String modelId, String animationId, boolean loop) {
        return bind(entity, modelId, animationId, loop, entity instanceof ServerPlayer);
    }

    /** Ordinary selector / admin assignment. Scripted player bindings take precedence. */
    public static boolean assignModel(LivingEntity entity, String modelId) {
        return !isForced(entity) && bind(entity, modelId, "", true, false);
    }

    public static boolean isForced(LivingEntity entity) {
        BindingInfo info = getBindingInfo(entity);
        return info != null && info.forced();
    }

    private static boolean bind(LivingEntity entity, String modelId, String animationId, boolean loop, boolean forced) {
        var sender = transport;
        if (sender == null || !isSupportedTarget(entity) || !validId(modelId)
                || (animationId != null && !animationId.isEmpty() && !validId(animationId))) {
            return false;
        }
        var state = new State(modelId, animationId == null ? "" : animationId, loop);
        var next = new BindingInfo(state, Source.ENTITY, "", forced);
        State previousState;
        synchronized (STATES) {
            BindingInfo prev = STATES.put(entity, next);
            SUPPRESSED_TYPE_REVISIONS.remove(entity);
            previousState = prev == null ? null : prev.state();
        }
        if (!state.equals(previousState)) {
            sender.accept(entity, state);
        }
        return true;
    }

    /** Updates only the animation on an entity that currently has a bound model, promoting it to an explicit entity override. */
    public static boolean setAnimation(LivingEntity entity, String animationId, boolean loop) {
        if (!isSupportedTarget(entity) || !validId(animationId)) {
            return false;
        }
        State current = getState(entity);
        if (current == null) {
            return false;
        }
        return bind(entity, current.modelId(), animationId, loop, isForced(entity));
    }

    /** Clears only the scripted animation while keeping the currently bound model. */
    public static boolean clearAnimation(LivingEntity entity) {
        if (!isSupportedTarget(entity)) {
            return false;
        }
        State current = getState(entity);
        if (current == null) {
            return false;
        }
        if (current.animationId().isEmpty()) {
            return true;
        }
        return bind(entity, current.modelId(), "", true, isForced(entity));
    }

    /** Clears any active model binding (explicit or type-rule). If cleared from a type rule, suppresses that rule revision until changed. */
    public static boolean clearState(LivingEntity entity) {
        var sender = transport;
        if (sender == null || !isSupportedTarget(entity)) {
            return false;
        }
        BindingInfo prev;
        synchronized (STATES) {
            prev = STATES.remove(entity);
            if (prev != null && prev.source() == Source.TYPE_RULE && !prev.ruleRevision().isEmpty()) {
                SUPPRESSED_TYPE_REVISIONS.put(entity, prev.ruleRevision());
            } else {
                SUPPRESSED_TYPE_REVISIONS.remove(entity);
            }
        }
        if (prev != null) {
            sender.accept(entity, null);
        }
        return true;
    }

    /** Clears explicit entity override and any type-rule suppression, allowing type rules to reapply immediately. */
    public static boolean resetToDefault(LivingEntity entity) {
        var sender = transport;
        if (sender == null || !isSupportedTarget(entity)) {
            return false;
        }
        BindingInfo prev;
        synchronized (STATES) {
            prev = STATES.remove(entity);
            SUPPRESSED_TYPE_REVISIONS.remove(entity);
        }
        if (prev != null) {
            sender.accept(entity, null);
        }
        return true;
    }

    /** Applies a type-rule state unless the entity has an explicit per-entity override or suppressed this exact revision. */
    public static boolean applyTypeRuleState(LivingEntity entity, State state, String revision) {
        if (!isSupportedTarget(entity) || state == null || revision == null || revision.isBlank()) {
            return false;
        }
        var sender = transport;
        State previousState;
        synchronized (STATES) {
            BindingInfo current = STATES.get(entity);
            if (current != null && current.source() == Source.ENTITY) {
                return false;
            }
            String suppressed = SUPPRESSED_TYPE_REVISIONS.get(entity);
            if (revision.equals(suppressed)) {
                return false;
            }
            SUPPRESSED_TYPE_REVISIONS.remove(entity);
            previousState = current == null ? null : current.state();
            STATES.put(entity, new BindingInfo(state, Source.TYPE_RULE, revision));
        }
        if (sender != null && !state.equals(previousState)) {
            sender.accept(entity, state);
        }
        return true;
    }

    /** Removes a type-rule state (and clears any revision suppression) without touching explicit per-entity overrides. */
    public static boolean clearTypeRuleState(LivingEntity entity) {
        if (!isSupportedTarget(entity)) {
            return false;
        }
        var sender = transport;
        BindingInfo removed = null;
        synchronized (STATES) {
            SUPPRESSED_TYPE_REVISIONS.remove(entity);
            BindingInfo current = STATES.get(entity);
            if (current != null && current.source() == Source.TYPE_RULE) {
                removed = STATES.remove(entity);
            }
        }
        if (sender != null && removed != null) {
            sender.accept(entity, null);
        }
        return removed != null;
    }

    public static State getState(LivingEntity entity) {
        BindingInfo info = getBindingInfo(entity);
        return info == null ? null : info.state();
    }

    public static BindingInfo getBindingInfo(LivingEntity entity) {
        if (!isSupportedTarget(entity)) {
            return null;
        }
        synchronized (STATES) {
            return STATES.get(entity);
        }
    }

    public static boolean hasExplicitState(LivingEntity entity) {
        BindingInfo info = getBindingInfo(entity);
        return info != null && info.source() == Source.ENTITY;
    }

    public static boolean isBound(Entity entity) {
        return entity instanceof LivingEntity living && getState(living) != null;
    }

    /** Copies explicit per-entity model state across player respawn / dimension clone. */
    public static void copyPersistentState(LivingEntity from, LivingEntity to) {
        if (!isSupportedTarget(from) || !isSupportedTarget(to)) {
            return;
        }
        BodyMorphTransitionApi.copyPersistentState(from, to);
        BindingInfo info;
        String suppressed;
        synchronized (STATES) {
            info = STATES.get(from);
            suppressed = SUPPRESSED_TYPE_REVISIONS.get(from);
        }
        if (info != null && info.source() == Source.ENTITY) {
            bind(to, info.state().modelId(), info.state().animationId(), info.state().loop(), info.forced());
        } else if (suppressed != null && !suppressed.isEmpty()) {
            synchronized (STATES) {
                SUPPRESSED_TYPE_REVISIONS.put(to, suppressed);
            }
        }
    }

    /** Serializes explicit per-entity state (or type-rule suppression) into the entity's root NBT tag. */
    public static void writeToTag(Entity entity, CompoundTag root) {
        if (!(entity instanceof LivingEntity living) || !(entity.level() instanceof ServerLevel)) {
            return;
        }
        BodyMorphTransitionApi.writeToTag(living, root);
        BindingInfo info;
        String suppressed;
        synchronized (STATES) {
            info = STATES.get(living);
            suppressed = SUPPRESSED_TYPE_REVISIONS.get(living);
        }
        if (info != null && info.source() == Source.ENTITY) {
            CompoundTag saved = encodeState(info.state());
            if (living instanceof ServerPlayer) saved.putBoolean("forced", info.forced());
            root.put(NBT_KEY, saved);
            root.remove(NBT_SUPPRESSED_TYPE_REV_KEY);
        } else {
            root.remove(NBT_KEY);
            if (suppressed != null && !suppressed.isEmpty()) {
                root.putString(NBT_SUPPRESSED_TYPE_REV_KEY, suppressed);
            } else {
                root.remove(NBT_SUPPRESSED_TYPE_REV_KEY);
            }
        }
    }

    /** Restores explicit per-entity state (or type-rule suppression) from the entity's root NBT tag. */
    public static void readFromTag(Entity entity, CompoundTag root) {
        if (!(entity instanceof LivingEntity living) || !(entity.level() instanceof ServerLevel)) {
            return;
        }
        BodyMorphTransitionApi.readFromTag(living, root);
        State loaded = null;
        if (root.contains(NBT_KEY, Tag.TAG_COMPOUND)) {
            loaded = decodeState(root.getCompound(NBT_KEY));
        }
        String suppressed = root.contains(NBT_SUPPRESSED_TYPE_REV_KEY, Tag.TAG_STRING)
                ? root.getString(NBT_SUPPRESSED_TYPE_REV_KEY) : "";

        State previousState;
        synchronized (STATES) {
            BindingInfo prev = STATES.get(living);
            previousState = prev == null ? null : prev.state();
            if (loaded != null) {
                // Legacy selectors never assigned an animation. Protect animated legacy scenes.
                CompoundTag saved = root.getCompound(NBT_KEY);
                boolean forced = living instanceof ServerPlayer && (saved.contains("forced", Tag.TAG_BYTE)
                        ? saved.getBoolean("forced") : !loaded.animationId().isEmpty());
                STATES.put(living, new BindingInfo(loaded, Source.ENTITY, "", forced));
                SUPPRESSED_TYPE_REVISIONS.remove(living);
            } else {
                if (prev != null && prev.source() == Source.ENTITY) {
                    STATES.remove(living);
                }
                if (!suppressed.isBlank()) {
                    SUPPRESSED_TYPE_REVISIONS.put(living, suppressed);
                } else {
                    SUPPRESSED_TYPE_REVISIONS.remove(living);
                }
            }
        }
        var sender = transport;
        if (sender != null && living.level() instanceof ServerLevel level && level.getServer().isSameThread()) {
            State nextState = getState(living);
            if (!Objects.equals(previousState, nextState)) {
                sender.accept(living, nextState);
            }
        }
    }

    public static CompoundTag encodeState(State state) {
        CompoundTag tag = new CompoundTag();
        tag.putString("model", state.modelId());
        if (!state.animationId().isEmpty()) {
            tag.putString("animation", state.animationId());
        }
        tag.putBoolean("loop", state.loop());
        return tag;
    }

    public static State decodeState(CompoundTag tag) {
        if (tag == null || !tag.contains("model", Tag.TAG_STRING)) {
            return null;
        }
        String model = tag.getString("model");
        String animation = tag.contains("animation", Tag.TAG_STRING) ? tag.getString("animation") : "";
        boolean loop = !tag.contains("loop", Tag.TAG_BYTE) || tag.getBoolean("loop");
        try {
            return new State(model, animation, loop);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    /** Loader integration. Updates are invoked on the logical server thread. */
    public static void bindTransport(BiConsumer<LivingEntity, State> sender) {
        transport = sender;
    }

    public static boolean isValidId(String value) {
        return validId(value);
    }

    private static boolean isSupportedTarget(LivingEntity entity) {
        return entity != null && entity.level() instanceof ServerLevel level && level.getServer().isSameThread();
    }

    private static boolean validId(String value) {
        if (value == null || value.isBlank() || value.length() > MAX_ID_LENGTH || !value.equals(value.strip())
                || value.equals(".") || value.equals("..")) {
            return false;
        }
        return value.chars().noneMatch(ch -> Character.isISOControl(ch) || "/\\:*?\"<>|#".indexOf(ch) >= 0);
    }
}
