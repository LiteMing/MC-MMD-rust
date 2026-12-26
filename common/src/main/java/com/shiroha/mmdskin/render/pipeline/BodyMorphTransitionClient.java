package com.shiroha.mmdskin.render.pipeline;

import com.shiroha.mmdskin.api.BodyMorphTransitionApi.Snapshot;
import com.shiroha.mmdskin.player.sync.MorphEditClient;
import com.shiroha.mmdskin.api.SleepPoseTimeline;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.world.entity.LivingEntity;

/** Committed morphs and temporary arm poses, received before or after the model loads. */
public final class BodyMorphTransitionClient {
    private static final Map<UUID, Map<String, Snapshot>> SNAPSHOTS = new HashMap<>();
    private static final Map<UUID, Sleep> SLEEP = new HashMap<>();

    public record Sleep(long start, String phasedModel) {
        public boolean phased(String model) { return model.equals(phasedModel); }
    }

    private BodyMorphTransitionClient() {}

    public static void receive(Snapshot snapshot) {
        if (snapshot.sleepStart() >= 0) {
            SLEEP.put(snapshot.entity(), new Sleep(snapshot.sleepStart(), snapshot.phasedSleep() ? snapshot.model() : null));
        } else if (snapshot.sleepStart() != Snapshot.NO_SLEEP_UPDATE) {
            SLEEP.remove(snapshot.entity());
        }
        if (snapshot.weights().isEmpty() && snapshot.arms().isEmpty() && snapshot.refitUntil() < 0
                && snapshot.hiddenMaterials().isEmpty()) {
            var models = SNAPSHOTS.get(snapshot.entity());
            if (models != null) {
                models.remove(snapshot.model());
                if (models.isEmpty()) SNAPSHOTS.remove(snapshot.entity());
            }
            return;
        }
        SNAPSHOTS.computeIfAbsent(snapshot.entity(), entity -> new HashMap<>()).put(snapshot.model(), snapshot);
    }

    public static Snapshot get(UUID entity, String model) {
        var models = SNAPSHOTS.get(entity);
        return models == null ? null : models.get(model);
    }

    public static boolean sleepTurning(LivingEntity entity, String model) {
        if (!entity.isSleeping()) return false;
        var sleep = sleep(entity.getUUID());
        return sleep != null && sleep.phased(model)
                && SleepPoseTimeline.turning(SleepPoseTimeline.frame(sleep.start(), entity.level().getGameTime(), 0));
    }

    public static Sleep sleep(UUID entity) { return SLEEP.get(entity); }

    public static void clear(UUID entity) {
        MorphEditClient.clear(entity);
        SNAPSHOTS.remove(entity);
        SLEEP.remove(entity);
    }

    public static void clear() {
        MorphEditClient.clear(null);
        SNAPSHOTS.clear();
        SLEEP.clear();
    }
}
