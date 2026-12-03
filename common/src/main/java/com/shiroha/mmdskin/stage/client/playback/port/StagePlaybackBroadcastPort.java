package com.shiroha.mmdskin.stage.client.playback.port;

import com.shiroha.mmdskin.stage.domain.model.StageDescriptor;
import java.util.List;
import java.util.UUID;

/** 定义舞台播放广播边界。 */
public interface StagePlaybackBroadcastPort {
    void sendStageWatch(StagePlaybackWatchRequest request);

    void sendRemoteStageStart(StageDescriptor descriptor);

    default void startStageEntities(UUID sessionId, List<UUID> entityIds) {}
}
