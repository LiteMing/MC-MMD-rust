package com.shiroha.mmdskin.stage.client.playback;

import com.shiroha.mmdskin.stage.domain.model.StageDescriptor;
import java.util.List;
import java.util.UUID;

public record StagePlaybackStartRequest(StageDescriptor descriptor, Float startFrame,
                                        Float hostHeightOffset, String motionPackName,
                                        List<UUID> stageEntityPerformers) {
    public StagePlaybackStartRequest {
        descriptor = descriptor != null ? descriptor.copy() : null;
        motionPackName = sanitizePackName(motionPackName);
        stageEntityPerformers = stageEntityPerformers == null ? List.of() : List.copyOf(stageEntityPerformers);
    }

    public StagePlaybackStartRequest(StageDescriptor descriptor, Float startFrame,
                                     Float hostHeightOffset, String motionPackName) {
        this(descriptor, startFrame, hostHeightOffset, motionPackName, List.of());
    }

    private static String sanitizePackName(String packName) {
        return packName != null && !packName.isEmpty()
                && !packName.contains("..")
                && !packName.contains("/")
                && !packName.contains("\\")
                ? packName
                : null;
    }
}
