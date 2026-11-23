package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.render.entity.MobReplacementService;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

/** Server-thread API for cosmetic state driven by scripts and other mods. */
public final class ModelStateApi {
    public static final int MAX_ID_LENGTH = 128;

    public record State(String modelId, String animationId, boolean loop) {
        public State {
            if (!validId(modelId) || (animationId == null || !animationId.isEmpty() && !validId(animationId))) {
                throw new IllegalArgumentException("Expected a model folder name and an optional animation ID");
            }
        }
    }

    private static final Map<LivingEntity, State> STATES = new WeakHashMap<>();
    private static volatile BiConsumer<LivingEntity, State> transport;

    private ModelStateApi() {}

    /** Sets the model and, optionally, a VMD/FBX animation ID. A non-looping clip holds its final pose. */
    public static boolean setState(LivingEntity entity, String modelId, String animationId, boolean loop) {
        var sender = transport;
        if (sender == null || !isSupportedTarget(entity) || !validId(modelId)
                || (animationId != null && !animationId.isEmpty() && !validId(animationId))) return false;
        var state = new State(modelId, animationId == null ? "" : animationId, loop);
        if (!state.equals(STATES.put(entity, state))) sender.accept(entity, state);
        return true;
    }

    public static boolean clearState(LivingEntity entity) {
        var sender = transport;
        if (sender == null || !isSupportedTarget(entity)) return false;
        if (STATES.remove(entity) != null) sender.accept(entity, null);
        return true;
    }

    public static State getState(LivingEntity entity) {
        return isSupportedTarget(entity) ? STATES.get(entity) : null;
    }

    /** Loader integration. Updates are invoked on the logical server thread. */
    public static void bindTransport(BiConsumer<LivingEntity, State> sender) {
        transport = sender;
    }

    private static boolean isSupportedTarget(LivingEntity entity) {
        return entity != null && entity.level() instanceof ServerLevel level && level.getServer().isSameThread()
                && (entity instanceof ServerPlayer || !MobReplacementService.isMaidEntity(entity));
    }

    private static boolean validId(String value) {
        if (value == null || value.isBlank() || value.length() > MAX_ID_LENGTH || !value.equals(value.strip())
                || value.equals(".") || value.equals("..")) return false;
        return value.chars().noneMatch(ch -> Character.isISOControl(ch) || "/\\:*?\"<>|#".indexOf(ch) >= 0);
    }
}
