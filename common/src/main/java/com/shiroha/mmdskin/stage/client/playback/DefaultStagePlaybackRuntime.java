/* 文件职责：执行舞台播放运行时逻辑并驱动相机控制器。 */
package com.shiroha.mmdskin.stage.client.playback;

import com.shiroha.mmdskin.bridge.runtime.NativeAnimationPort;
import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.config.StageConfig;
import com.shiroha.mmdskin.config.StagePack;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.entity.NearbyMmdEntities;
import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import com.shiroha.mmdskin.stage.client.StageClientContext;
import com.shiroha.mmdskin.stage.client.StageClientRuntime;
import com.shiroha.mmdskin.stage.client.sync.StageAnimSyncHelper;
import com.shiroha.mmdskin.stage.client.playback.port.StageLocalModelBindingPort;
import com.shiroha.mmdskin.stage.client.playback.port.StagePlaybackRuntimePort;
import com.shiroha.mmdskin.stage.domain.model.StageDescriptor;
import com.shiroha.mmdskin.stage.domain.model.StageOrigin;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** 文件职责：执行舞台播放运行时逻辑并驱动相机控制器。 */
public final class DefaultStagePlaybackRuntime implements StagePlaybackRuntimePort {
    private static final Logger LOGGER = LogManager.getLogger();

    private final StageLocalModelBindingPort localModelBindingPort;
    private final NativeAnimationPort animationPort;
    private final MMDCameraController cameraController;
    private boolean localModelRebindPending;
    private boolean localPlayerPerforms;

    public DefaultStagePlaybackRuntime(StageLocalModelBindingPort localModelBindingPort,
                                       NativeAnimationPort animationPort,
                                       MMDCameraController cameraController) {
        this.localModelBindingPort = Objects.requireNonNull(localModelBindingPort, "localModelBindingPort");
        this.animationPort = Objects.requireNonNull(animationPort, "animationPort");
        this.cameraController = Objects.requireNonNull(cameraController, "cameraController");
    }

    @Override
    public void enterStageSelection(boolean waitingForHost) {
        cameraController.enterStageMode();
        cameraController.setWaitingForHost(waitingForHost);
    }

    @Override
    public void setWaitingForHost(boolean waitingForHost) {
        cameraController.setWaitingForHost(waitingForHost);
    }

    @Override
    public void exitStageSelection() {
        localModelRebindPending = false;
        cameraController.setWaitingForHost(false);
        if (cameraController.isInStageMode()) {
            cameraController.exitStageMode();
        }
    }

    @Override
    public void stopActivePlaybackForRemoteEnd() {
        localModelRebindPending = false;
        cameraController.setWaitingForHost(false);
        if (cameraController.isWatching()) {
            cameraController.exitWatchMode(false);
        } else if (cameraController.isInStageMode()) {
            cameraController.exitStageMode();
        }
    }

    @Override
    public void applyFrameSync(float frame) {
        cameraController.onFrameSync(frame);
    }

    @Override
    public void applyFrameSync(float frame, Float speed, boolean seek) {
        cameraController.onFrameSync(frame, speed, seek);
    }

    @Override
    public void applyInitialFrameSync(float frame) {
        cameraController.onFrameSync(frame, null, true);
    }

    public void requestLocalModelRebind() {
        if (localPlayerPerforms && cameraController.getMotionAnimationHandle() != 0L) {
            localModelRebindPending = true;
        }
    }

    public void tickLocalModelRebind() {
        if (!localModelRebindPending) return;
        if (!localPlayerPerforms || (!cameraController.isPlaying() && !cameraController.isWatching())) {
            localModelRebindPending = false;
            return;
        }
        var binding = localModelBindingPort.rebindLocalModel(
                cameraController.getMotionAnimationHandle(), cameraController.getCurrentFrame(), cameraController.playbackOrigin());
        if (binding.isEmpty()) return;
        cameraController.updateLocalStageModelBinding(
                binding.get().modelHandle(), binding.get().modelName());
        localModelRebindPending = false;
    }

    @Override
    public HostStartResult startHostPlayback(StagePack pack, boolean cinematicMode,
                                             float cameraHeightOffset, String selectedMotionFileName) {
        return startHostPlayback(pack, cinematicMode, cameraHeightOffset, selectedMotionFileName, true);
    }

    @Override
    public HostStartResult startHostPlayback(StagePack pack, boolean cinematicMode,
                                             float cameraHeightOffset, String selectedMotionFileName,
                                             boolean localPlayerPerforms) {
        var host = StageClientContext.minecraft().player;
        if (pack == null || !pack.hasMotionVmd() || host == null) {
            return HostStartResult.failed();
        }

        StageConfig config = StageConfig.getInstance();
        config.lastStagePack = pack.getName();
        config.cinematicMode = cinematicMode;
        config.cameraHeightOffset = cameraHeightOffset;
        config.audioVolume = Math.max(0.0f, Math.min(1.0f, config.audioVolume));
        config.save();

        StagePack.VmdFileInfo cameraFile = null;
        for (StagePack.VmdFileInfo info : pack.getVmdFiles()) {
            if (info.hasCamera) {
                cameraFile = info;
                break;
            }
        }
        var preferences = StageLocalPlaybackPreferences.getInstance();
        List<StagePack.VmdFileInfo> motionFiles = pack.selectMotion(selectedMotionFileName, preferences.hostExpression(pack.getName()));
        if (motionFiles.isEmpty()) {
            LOGGER.warn("[舞台模式] 没有可用的动作 VMD");
            return HostStartResult.failed();
        }

        File folder = new File(pack.getFolderPath());
        long mergedAnim = StageMotionLoader.load(animationPort, folder, motionFiles.stream().map(file -> file.name).toList());
        if (mergedAnim == 0) return HostStartResult.failed();

        long cameraAnim = 0;
        if (cameraFile != null) {
            cameraAnim = animationPort.loadAnimation(0, cameraFile.path);
        }

        StageDescriptor sessionDescriptor = buildSessionDescriptor(pack, motionFiles, cameraFile);
        StageOrigin origin = new StageOrigin(host.getX(), host.getY(), host.getZ());
        sessionDescriptor.setOrigin(origin);
        List<UUID> entityPerformers = selectedStageEntityPerformers();
        assignEntityClips(sessionDescriptor, pack, motionFiles.get(0).name, entityPerformers);
        if (!sessionDescriptor.isValid()) {
            cleanupHandles(mergedAnim, cameraAnim);
            LOGGER.warn("[舞台模式] 舞台描述构建失败");
            return HostStartResult.failed();
        }

        StageLocalModelBindingPort.StageLocalModelBinding localModelBinding = localPlayerPerforms
                ? localModelBindingPort.bindLocalModel(mergedAnim, origin)
                : StageLocalModelBindingPort.StageLocalModelBinding.empty();
        boolean started = cameraController.startStage(
                mergedAnim,
                cameraAnim,
                cinematicMode,
                localModelBinding.modelHandle(),
                localModelBinding.modelName(),
                sessionDescriptor.resolveAudioPath(new File(pack.getFolderPath())),
                cameraHeightOffset, origin
        );
        if (!started) {
            if (localModelBinding.modelHandle() != 0L) localModelBindingPort.restoreLocalModelState();
            cleanupHandles(mergedAnim, cameraAnim);
            LOGGER.warn("[舞台模式] 相机控制器启动失败，已释放动画句柄");
            return HostStartResult.failed();
        }
        StageDescriptor remoteDescriptor = localPlayerPerforms
                ? buildRemoteStageDescriptor(sessionDescriptor, null) : null;
        this.localPlayerPerforms = localPlayerPerforms;
        localModelRebindPending = false;
        List<UUID> startedEntities = startEntityPerformers(sessionDescriptor, entityPerformers, 0f);
        return HostStartResult.success(sessionDescriptor, remoteDescriptor, startedEntities);
    }

    @Override
    public GuestStartResult startGuestPlayback(UUID hostUUID, StagePlaybackStartRequest request, boolean useHostCamera) {
        if (request == null || request.descriptor() == null || !request.descriptor().isValid()) {
            return GuestStartResult.failed();
        }

        StageDescriptor effectiveDescriptor = request.descriptor().copy();
        StageOrigin origin = effectiveDescriptor.getOrigin();
        if (origin == null) {
            var level = StageClientContext.minecraft().level;
            var host = level == null ? null : level.getPlayerByUUID(hostUUID);
            if (host == null) return GuestStartResult.failed();
            origin = new StageOrigin(host.getX(), host.getY(), host.getZ());
            effectiveDescriptor.setOrigin(origin);
        }
        File hostStageDir = new File(PathConstants.getStageAnimDir(), effectiveDescriptor.getPackName());
        if (!hostStageDir.exists() || !hostStageDir.isDirectory()) {
            LOGGER.warn("[多人舞台] 本地缺少舞台包 {}", effectiveDescriptor.getPackName());
            return GuestStartResult.failed();
        }

        String motionPackName = request.motionPackName();
        File motionStageDir = resolveMotionStageDir(hostStageDir, motionPackName);
        if (motionStageDir == null) {
            return GuestStartResult.failed();
        }

        long mergedAnim = 0;
        long cameraAnim = 0;
        StageLocalModelBindingPort.StageLocalModelBinding localModelBinding = StageLocalModelBindingPort.StageLocalModelBinding.empty();

        try {
            mergedAnim = StageMotionLoader.load(animationPort, motionStageDir, effectiveDescriptor.getMotionFiles());

            if (effectiveDescriptor.getCameraFile() != null && !effectiveDescriptor.getCameraFile().isEmpty()) {
                String cameraPath = StageDescriptor.resolveMotionPath(hostStageDir, effectiveDescriptor.getCameraFile());
                if (cameraPath != null) cameraAnim = animationPort.loadAnimation(0, cameraPath);
            }

            if (mergedAnim == 0 && cameraAnim == 0) {
                LOGGER.warn("[多人舞台] 没有可用的动作或相机数据");
                return GuestStartResult.failed();
            }

            String audioPath = effectiveDescriptor.resolveAudioPath(hostStageDir);

            float hostHeightOffset = request.hostHeightOffset() != null ? request.hostHeightOffset() : 0.0f;
            float effectiveHeight = useHostCamera ? hostHeightOffset : StageConfig.getInstance().cameraHeightOffset;

            if (useHostCamera) {
                cameraController.enterWatchMode(hostUUID, origin);
                if (!cameraController.isWatching()) {
                    cleanupHandles(mergedAnim, cameraAnim);
                    LOGGER.warn("[多人舞台] 进入观演模式失败");
                    return GuestStartResult.failed();
                }
                if (cameraAnim != 0) {
                    cameraController.setWatchCamera(cameraAnim, effectiveHeight);
                }
                if (mergedAnim != 0L) {
                    localModelBinding = localModelBindingPort.bindLocalModel(mergedAnim, origin);
                }
                cameraController.setWatchMotion(mergedAnim, localModelBinding.modelHandle(), localModelBinding.modelName());
                startGuestEntityPerformers(request, effectiveDescriptor);
                if (audioPath != null && !audioPath.isEmpty()) {
                    cameraController.loadWatchAudio(audioPath);
                }
                return GuestStartResult.success(
                        effectiveDescriptor,
                        buildRemoteStageDescriptor(effectiveDescriptor, motionPackName)
                );
            }

            if (mergedAnim != 0L) {
                localModelBinding = localModelBindingPort.bindLocalModel(mergedAnim, origin);
            }
            boolean started = cameraController.startStage(
                    mergedAnim != 0 ? mergedAnim : cameraAnim,
                    cameraAnim,
                    StageConfig.getInstance().cinematicMode,
                    localModelBinding.modelHandle(),
                    localModelBinding.modelName(),
                    audioPath,
                    effectiveHeight, origin
            );
            if (!started) {
                if (localModelBinding.modelHandle() != 0L) localModelBindingPort.restoreLocalModelState();
                cleanupHandles(mergedAnim, cameraAnim);
                LOGGER.warn("[多人舞台] 启动播放失败");
                return GuestStartResult.failed();
            }
            startGuestEntityPerformers(request, effectiveDescriptor);
            return GuestStartResult.success(
                    effectiveDescriptor,
                    buildRemoteStageDescriptor(effectiveDescriptor, motionPackName)
            );
        } catch (Exception e) {
            LOGGER.error("[多人舞台] 启动来宾播放失败", e);
            if (localModelBinding.modelHandle() != 0L) localModelBindingPort.restoreLocalModelState();
            cleanupHandles(mergedAnim, cameraAnim);
            return GuestStartResult.failed();
        }
    }

    private StageDescriptor buildSessionDescriptor(StagePack pack, List<StagePack.VmdFileInfo> motionFiles,
                                                   StagePack.VmdFileInfo cameraFile) {
        List<String> motionNames = new ArrayList<>();
        for (StagePack.VmdFileInfo motionFile : motionFiles) {
            motionNames.add(motionFile.name);
        }

        String audioFileName = null;
        if (pack.hasAudio() && !pack.getAudioFiles().isEmpty()) {
            String selectedAudio = StageLocalPlaybackPreferences.getInstance().stageAudio(pack.getName());
            audioFileName = pack.getAudioFiles().stream().map(file -> file.name)
                    .filter(name -> name.equals(selectedAudio))
                    .findFirst().orElse(pack.getAudioFiles().get(0).name);
        }

        return new StageDescriptor(
                pack.getName(),
                motionNames,
                cameraFile != null ? cameraFile.name : null,
                audioFileName
        );
    }

    private File resolveMotionStageDir(File hostStageDir, String motionPackName) {
        if (motionPackName == null || motionPackName.equals(hostStageDir.getName())) {
            return hostStageDir;
        }
        File motionStageDir = new File(PathConstants.getStageAnimDir(), motionPackName);
        if (!motionStageDir.exists() || !motionStageDir.isDirectory()) {
            LOGGER.warn("[多人舞台] 本地缺少自选动作包: {}", motionPackName);
            return null;
        }
        return motionStageDir;
    }

    private StageDescriptor buildRemoteStageDescriptor(StageDescriptor descriptor, String motionPackName) {
        if (descriptor == null || descriptor.getMotionFiles().isEmpty()) {
            return null;
        }
        StageDescriptor remoteDescriptor = descriptor.copy();
        if (motionPackName != null && !motionPackName.isEmpty()) {
            remoteDescriptor.setPackName(motionPackName);
        }
        remoteDescriptor.setCameraFile(null);
        remoteDescriptor.setAudioFile(null);
        remoteDescriptor.setEntityMotions(Map.of());
        remoteDescriptor.setEntityExpressions(Map.of());
        return remoteDescriptor.isValid() ? remoteDescriptor : null;
    }

    private void assignEntityClips(StageDescriptor descriptor, StagePack pack, String defaultBody, List<UUID> entities) {
        var preferences = StageLocalPlaybackPreferences.getInstance();
        Map<String, String> bodies = new LinkedHashMap<>();
        Map<String, String> faces = new LinkedHashMap<>();
        for (UUID entity : entities) {
            String body = preferences.entityMotion(pack.getName(), entity);
            String face = preferences.entityExpression(pack.getName(), entity);
            List<StagePack.VmdFileInfo> clips = pack.selectMotion(body == null ? defaultBody : body, face);
            if (clips.isEmpty()) clips = pack.selectMotion(defaultBody, face);
            bodies.put(entity.toString(), clips.get(0).name);
            if (clips.size() > 1) faces.put(entity.toString(), clips.get(1).name);
        }
        descriptor.setEntityMotions(bodies);
        descriptor.setEntityExpressions(faces);
    }

    private void startGuestEntityPerformers(StagePlaybackStartRequest request, StageDescriptor descriptor) {
        localPlayerPerforms = true;
        localModelRebindPending = false;
        startEntityPerformers(descriptor, request.stageEntityPerformers(),
                request.startFrame() == null ? 0f : request.startFrame());
    }

    private List<UUID> startEntityPerformers(StageDescriptor descriptor, List<UUID> entityIds, float frame) {
        var stage = StageClientRuntime.get();
        var sync = stage.animSyncHelper();
        sync.synchronizeSession(stage.sessionService().getSessionId());
        List<UUID> started = sync.startEntityPerformers(descriptor, entityIds, frame);
        cameraController.extendPlaybackForEntityMotions(sync.getEntityMaxFrame());
        return started;
    }

    private List<UUID> selectedStageEntityPerformers() {
        var player = StageClientContext.minecraft().player;
        if (player == null || !player.hasPermissions(2)) return List.of();
        Set<UUID> nearbyModels = NearbyMmdEntities.scan(false).stream()
                .filter(target -> !target.player() && target.modelName() != null)
                .map(ModelEntityTarget::uuid)
                .collect(Collectors.toSet());
        return StageLocalPlaybackPreferences.getInstance().getSelectedStageEntities().stream()
                .filter(nearbyModels::contains)
                .limit(16)
                .toList();
    }

    private void cleanupHandles(long mergedAnim, long cameraAnim) {
        if (mergedAnim != 0) {
            animationPort.deleteAnimation(mergedAnim);
        }
        if (cameraAnim != 0 && cameraAnim != mergedAnim) {
            animationPort.deleteAnimation(cameraAnim);
        }
    }

}
