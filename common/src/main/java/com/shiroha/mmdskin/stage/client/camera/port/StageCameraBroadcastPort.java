package com.shiroha.mmdskin.stage.client.camera.port;

import java.util.UUID;

public interface StageCameraBroadcastPort {
    void sendRemoteStageStop();

    default void stopStageEntities() {}

    void sendFrameSync(UUID sessionId, float frame);

    default void sendFrameSync(UUID sessionId, float frame, float speed, boolean seek) {
        sendFrameSync(sessionId, frame);
    }

    void sendLeave(UUID hostUUID, UUID sessionId);
}
