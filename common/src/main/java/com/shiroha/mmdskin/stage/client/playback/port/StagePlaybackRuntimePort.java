package com.shiroha.mmdskin.stage.client.playback.port;

import com.shiroha.mmdskin.config.StagePack;
import com.shiroha.mmdskin.stage.client.playback.StagePlaybackStartRequest;
import com.shiroha.mmdskin.stage.domain.model.StageDescriptor;

import java.util.List;
import java.util.UUID;

public interface StagePlaybackRuntimePort {
    record HostStartResult(boolean started, StageDescriptor sessionDescriptor, StageDescriptor remoteDescriptor,
                           List<UUID> stageEntityPerformers) {
        public HostStartResult {
            stageEntityPerformers = stageEntityPerformers == null ? List.of() : List.copyOf(stageEntityPerformers);
        }

        public HostStartResult(boolean started, StageDescriptor sessionDescriptor, StageDescriptor remoteDescriptor) {
            this(started, sessionDescriptor, remoteDescriptor, List.of());
        }

        public static HostStartResult success(StageDescriptor sessionDescriptor, StageDescriptor remoteDescriptor) {
            return new HostStartResult(true, sessionDescriptor, remoteDescriptor, List.of());
        }

        public static HostStartResult success(StageDescriptor sessionDescriptor, StageDescriptor remoteDescriptor,
                                              List<UUID> stageEntityPerformers) {
            return new HostStartResult(true, sessionDescriptor, remoteDescriptor, stageEntityPerformers);
        }

        public static HostStartResult failed() {
            return new HostStartResult(false, null, null, List.of());
        }
    }

    record GuestStartResult(boolean started, StageDescriptor sessionDescriptor, StageDescriptor remoteDescriptor) {
        public static GuestStartResult success(StageDescriptor sessionDescriptor, StageDescriptor remoteDescriptor) {
            return new GuestStartResult(true, sessionDescriptor, remoteDescriptor);
        }

        public static GuestStartResult failed() {
            return new GuestStartResult(false, null, null);
        }
    }

    void enterStageSelection(boolean waitingForHost);

    void setWaitingForHost(boolean waitingForHost);

    void exitStageSelection();

    void stopActivePlaybackForRemoteEnd();

    void applyFrameSync(float frame);

    default void applyFrameSync(float frame, Float speed, boolean seek) {
        applyFrameSync(frame);
    }

    void applyInitialFrameSync(float frame);

    HostStartResult startHostPlayback(StagePack pack, boolean cinematicMode,
                                      float cameraHeightOffset, String selectedMotionFileName);

    default HostStartResult startHostPlayback(StagePack pack, boolean cinematicMode,
                                              float cameraHeightOffset, String selectedMotionFileName,
                                              boolean localPlayerPerforms) {
        return startHostPlayback(pack, cinematicMode, cameraHeightOffset, selectedMotionFileName);
    }

    GuestStartResult startGuestPlayback(UUID hostUUID, StagePlaybackStartRequest request, boolean useHostCamera);
}
