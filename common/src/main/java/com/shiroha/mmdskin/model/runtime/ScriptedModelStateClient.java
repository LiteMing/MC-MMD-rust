package com.shiroha.mmdskin.model.runtime;

import com.shiroha.mmdskin.api.ModelStateApi.State;
import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.player.sync.ModelStateSnapshot;
import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import com.shiroha.mmdskin.ui.selector.ModelSelectorServices;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Client-thread state received before or after the model instance is available. */
public final class ScriptedModelStateClient {
    private static final Map<UUID, State> STATES = new HashMap<>();
    private static final Set<UUID> RECEIVED_STATES = new HashSet<>();
    private static final Logger LOGGER = LogManager.getLogger();

    private ScriptedModelStateClient() {}

    public static void receive(ModelStateSnapshot snapshot) {
        receive(snapshot.entity(), snapshot.state());
        if (snapshot.selection() == null) return;
        var player = Minecraft.getInstance().player;
        if (player != null && player.getUUID().equals(snapshot.entity())) {
            ModelSelectorServices.modelSelection().confirmSelection(snapshot.selection());
        }
    }

    public static void receive(UUID entity, State state) {
        if (entity == null) return;
        RECEIVED_STATES.add(entity);
        if (state == null) {
            STATES.remove(entity);
        } else if (!state.equals(STATES.get(entity))) {
            STATES.put(entity, state);
        }
    }

    public static void clear() {
        com.shiroha.mmdskin.render.pipeline.BodyMorphTransitionClient.clear();
        STATES.clear();
        RECEIVED_STATES.clear();
    }

    public static void clear(UUID entity) {
        if (entity == null) return;
        com.shiroha.mmdskin.render.pipeline.BodyMorphTransitionClient.clear(entity);
        STATES.remove(entity);
        RECEIVED_STATES.remove(entity);
    }

    public static State getState(UUID entityId) {
        return entityId == null ? null : STATES.get(entityId);
    }

    public static boolean hasState(UUID entityId) {
        return entityId != null && STATES.containsKey(entityId);
    }

    public static boolean hasReceivedState(UUID entityId) {
        return entityId != null && RECEIVED_STATES.contains(entityId);
    }

    public static String modelId(UUID entityId) {
        State state = STATES.get(entityId);
        if (state == null) return null;
        if (ModelCatalogEntry.findByFolderName(state.modelId()) == null) return null;
        var local = Minecraft.getInstance().player;
        if (local != null && local.getUUID().equals(entityId) && MMDCameraController.getInstance().isInStageMode()) {
            return null;
        }
        return state.modelId();
    }

    public static boolean updateAnimation(LivingEntity entity, ManagedModel managed, boolean allowPlayback) {
        var data = managed.entityState();
        if (data.playStageAnim) {
            data.scriptedModelState = null;
            data.scriptedAnimationPlaying = false;
            return false;
        }

        State request = allowPlayback && entity.isAlive() ? STATES.get(entity.getUUID()) : null;
        if (request != null && (!request.modelId().equals(managed.modelName()) || request.animationId().isEmpty())) {
            request = null;
        }
        if (Objects.equals(data.scriptedModelState, request)) return data.scriptedAnimationPlaying;

        var model = managed.modelInstance();
        if (data.scriptedAnimationPlaying) {
            model.setLayerLoop(0, true);
            data.invalidateStateLayers();
            LOGGER.debug("Cleared scripted animation for {}", entity.getUUID());
        }
        data.scriptedModelState = request;
        data.scriptedAnimationPlaying = false;
        if (request == null) return false;

        long animation = managed.animationLibrary().animation(request.animationId());
        if (animation == 0) return false;

        data.playCustomAnim = false;
        data.gesture = null;
        data.invalidateStateLayers();
        model.setLocomotion(-1.0f, 1.0f);
        model.setLayerLoop(0, request.loop());
        for (int layer = 1; layer < data.stateLayers.length; layer++) {
            model.transitionAnim(0, layer, 0.18f);
        }
        model.setFootTerrain(null);
        model.transitionAnim(animation, 0, 0.18f);
        data.scriptedAnimationPlaying = true;
        LOGGER.debug("Applied scripted animation {} to {} ({})", request.animationId(), request.modelId(), entity.getUUID());
        return true;
    }
}
