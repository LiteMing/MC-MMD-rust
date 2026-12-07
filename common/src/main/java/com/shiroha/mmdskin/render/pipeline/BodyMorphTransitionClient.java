package com.shiroha.mmdskin.render.pipeline;

import com.shiroha.mmdskin.api.BodyMorphTransitionApi.Snapshot;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Committed morphs and temporary arm poses, received before or after the model loads. */
public final class BodyMorphTransitionClient {
    private static final Map<UUID, Map<String, Snapshot>> SNAPSHOTS = new HashMap<>();

    private BodyMorphTransitionClient() {}

    public static void receive(Snapshot snapshot) {
        if (snapshot.weights().isEmpty() && snapshot.arms().isEmpty()) {
            var models = SNAPSHOTS.get(snapshot.entity());
            if (models != null) {
                models.remove(snapshot.model());
                if (models.isEmpty()) clear(snapshot.entity());
            }
            return;
        }
        SNAPSHOTS.computeIfAbsent(snapshot.entity(), entity -> new HashMap<>()).put(snapshot.model(), snapshot);
    }

    public static Snapshot get(UUID entity, String model) {
        var models = SNAPSHOTS.get(entity);
        return models == null ? null : models.get(model);
    }

    public static void clear(UUID entity) { SNAPSHOTS.remove(entity); }

    public static void clear() { SNAPSHOTS.clear(); }
}
