package com.shiroha.mmdskin.stage.client.playback.port;

import com.shiroha.mmdskin.stage.domain.model.StageDescriptor;

import java.util.List;
import java.util.UUID;

/** 舞台播放开始广播请求。 */
public record StagePlaybackWatchRequest(UUID targetUUID, UUID sessionId, StageDescriptor descriptor,
                                        float heightOffset, float startFrame, List<UUID> stageEntityPerformers) {
    public StagePlaybackWatchRequest {
        descriptor = descriptor != null ? descriptor.copy() : null;
        stageEntityPerformers = stageEntityPerformers == null ? List.of() : List.copyOf(stageEntityPerformers);
    }

    public StagePlaybackWatchRequest(UUID targetUUID, UUID sessionId, StageDescriptor descriptor,
                                    float heightOffset, float startFrame) {
        this(targetUUID, sessionId, descriptor, heightOffset, startFrame, List.of());
    }
}
