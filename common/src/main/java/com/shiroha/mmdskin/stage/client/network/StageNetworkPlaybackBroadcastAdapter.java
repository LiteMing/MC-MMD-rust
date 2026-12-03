package com.shiroha.mmdskin.stage.client.network;

import com.shiroha.mmdskin.stage.application.StageSessionService;
import com.shiroha.mmdskin.stage.client.camera.port.StageCameraBroadcastPort;
import com.shiroha.mmdskin.stage.client.playback.StagePlaybackStartRequest;
import com.shiroha.mmdskin.stage.client.playback.port.StagePlaybackBroadcastPort;
import com.shiroha.mmdskin.stage.client.playback.port.StagePlaybackWatchRequest;
import com.shiroha.mmdskin.stage.domain.model.StageDescriptor;

import java.util.Objects;
import java.util.UUID;

/** 文件职责：把舞台播放广播请求适配到网络层。 */
public final class StageNetworkPlaybackBroadcastAdapter implements StagePlaybackBroadcastPort, StageCameraBroadcastPort {
    private final StageSessionService sessionService;
    private UUID activeEntityStage;

    public StageNetworkPlaybackBroadcastAdapter(StageSessionService sessionService) {
        this.sessionService = Objects.requireNonNull(sessionService, "sessionService");
    }

    @Override
    public void sendStageWatch(StagePlaybackWatchRequest request) {
        if (request == null) {
            return;
        }
        StageNetworkHandler.sendStageWatch(
                request.targetUUID(),
                request.sessionId(),
                request.descriptor(),
                request.heightOffset(),
                request.startFrame(),
                request.stageEntityPerformers()
        );
    }

    @Override
    public void sendRemoteStageStart(StageDescriptor descriptor) {
        StageNetworkHandler.sendRemoteStageStart(sessionService.getSessionId(), descriptor);
    }

    @Override
    public void sendRemoteStageStop() {
        StageNetworkHandler.sendRemoteStageStop(sessionService.getSessionId());
    }

    @Override
    public void startStageEntities(UUID sessionId, java.util.List<UUID> entityIds) {
        if (entityIds.isEmpty()) return;
        activeEntityStage = sessionId == null ? UUID.randomUUID() : sessionId;
        StageNetworkHandler.startStageEntities(activeEntityStage, entityIds);
    }

    @Override
    public void stopStageEntities() {
        UUID session = activeEntityStage;
        activeEntityStage = null;
        StageNetworkHandler.stopStageEntities(session);
    }

    @Override
    public void sendFrameSync(UUID sessionId, float frame) {
        sendFrameSync(sessionId, frame, 1f, false);
    }

    @Override
    public void sendFrameSync(UUID sessionId, float frame, float speed, boolean seek) {
        StageNetworkHandler.sendFrameSync(sessionId, frame, speed, seek);
    }

    @Override
    public void sendLeave(UUID hostUUID, UUID sessionId) {
        StageNetworkHandler.sendLeave(hostUUID, sessionId);
    }
}
