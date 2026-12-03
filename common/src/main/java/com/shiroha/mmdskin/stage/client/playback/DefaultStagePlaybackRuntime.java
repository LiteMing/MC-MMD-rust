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
                cameraController.getMotionAnimationHandle(), cameraController.getCurrentFrame());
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
        if (pack == null || !pack.hasMotionVmd()) {
            return HostStartResult.failed();
        }

        StageConfig config = StageConfig.getInstance();
        config.lastStagePack = pack.getName();
        config.cinematicMode = cinematicMode;
        config.cameraHeightOffset = cameraHeightOffset;
        config.audioVolume = Math.max(0.0f, Math.min(1.0f, config.audioVolume));
        config.save();

        StagePack.VmdFileInfo cameraFile = null;
        List<StagePack.VmdFileInfo> motionFiles = new ArrayList<>();
        for (StagePack.VmdFileInfo info : pack.getVmdFiles()) {
            if (info.hasCamera && cameraFile == null) {
                cameraFile = info;
            }
            if (info.hasBones || info.hasMorphs) {
                motionFiles.add(info);
            }
        }

        if (selectedMotionFileName != null && !selectedMotionFileName.isEmpty()) {
            motionFiles = motionFiles.stream()
                    .filter(info -> selectedMotionFileName.equals(info.name))
                    .collect(Collectors.toCollection(ArrayList::new));
        }

        if (motionFiles.isEmpty()) {
            LOGGER.warn("[舞台模式] 没有可用的动作 VMD");
            return HostStartResult.failed();
        }

        long mergedAnim = animationPort.loadAnimation(0, motionFiles.get(0).path);
        if (mergedAnim == 0) {
            LOGGER.error("[舞台模式] 动作 VMD 加载失败: {}", motionFiles.get(0).path);
            return HostStartResult.failed();
        }

        List<Long> tempHandles = new ArrayList<>();
        for (int i = 1; i < motionFiles.size(); i++) {
            long tempAnim = animationPort.loadAnimation(0, motionFiles.get(i).path);
            if (tempAnim != 0) {
                animationPort.mergeAnimation(mergedAnim, tempAnim);
                tempHandles.add(tempAnim);
            }
        }
        for (long handle : tempHandles) {
            animationPort.deleteAnimation(handle);
        }

        long cameraAnim = 0;
        if (cameraFile != null) {
            cameraAnim = animationPort.loadAnimation(0, cameraFile.path);
        }

        StageDescriptor sessionDescriptor = buildSessionDescriptor(pack, motionFiles, cameraFile);
        List<UUID> entityPerformers = selectedStageEntityPerformers();
        sessionDescriptor.setEntityMotions(resolveEntityMotions(pack, motionFiles.get(0).name, entityPerformers));
        if (sessionDescriptor == null || !sessionDescriptor.isValid()) {
            cleanupHandles(mergedAnim, cameraAnim);
            LOGGER.warn("[舞台模式] 舞台描述构建失败");
            return HostStartResult.failed();
        }

        StageLocalModelBindingPort.StageLocalModelBinding localModelBinding = localPlayerPerforms
                ? localModelBindingPort.bindLocalModel(mergedAnim)
                : StageLocalModelBindingPort.StageLocalModelBinding.empty();
        boolean started = cameraController.startStage(
                mergedAnim,
                cameraAnim,
                cinematicMode,
                localModelBinding.modelHandle(),
                localModelBinding.modelName(),
                sessionDescriptor.resolveAudioPath(new File(pack.getFolderPath())),
                cameraHeightOffset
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
            for (String motionFile : effectiveDescriptor.getMotionFiles()) {
                String filePath = new File(motionStageDir, motionFile).getAbsolutePath();
                long tempAnim = animationPort.loadAnimation(0, filePath);
                if (tempAnim == 0) {
                    continue;
                }

                boolean hasMotion = animationPort.hasBoneData(tempAnim) || animationPort.hasMorphData(tempAnim);
                if (hasMotion) {
                    if (mergedAnim == 0) {
                        mergedAnim = tempAnim;
                    } else {
                        animationPort.mergeAnimation(mergedAnim, tempAnim);
                        animationPort.deleteAnimation(tempAnim);
                    }
                } else {
                    animationPort.deleteAnimation(tempAnim);
                }
            }

            if (effectiveDescriptor.getCameraFile() != null && !effectiveDescriptor.getCameraFile().isEmpty()) {
                cameraAnim = animationPort.loadAnimation(
                        0,
                        new File(hostStageDir, effectiveDescriptor.getCameraFile()).getAbsolutePath()
                );
            }

            if (mergedAnim == 0 && cameraAnim == 0) {
                LOGGER.warn("[多人舞台] 没有可用的动作或相机数据");
                return GuestStartResult.failed();
            }

            String audioPath = effectiveDescriptor.resolveAudioPath(hostStageDir);

            float hostHeightOffset = request.hostHeightOffset() != null ? request.hostHeightOffset() : 0.0f;
            float effectiveHeight = useHostCamera ? hostHeightOffset : StageConfig.getInstance().cameraHeightOffset;

            if (useHostCamera) {
                cameraController.enterWatchMode(hostUUID);
                if (!cameraController.isWatching()) {
                    cleanupHandles(mergedAnim, cameraAnim);
                    LOGGER.warn("[多人舞台] 进入观演模式失败");
                    return GuestStartResult.failed();
                }
                if (cameraAnim != 0) {
                    cameraController.setWatchCamera(cameraAnim, effectiveHeight);
                }
                if (mergedAnim != 0L) {
                    localModelBinding = localModelBindingPort.bindLocalModel(mergedAnim);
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
                localModelBinding = localModelBindingPort.bindLocalModel(mergedAnim);
            }
            boolean started = cameraController.startStage(
                    mergedAnim != 0 ? mergedAnim : cameraAnim,
                    cameraAnim,
                    StageConfig.getInstance().cinematicMode,
                    localModelBinding.modelHandle(),
                    localModelBinding.modelName(),
                    audioPath,
                    effectiveHeight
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
        return remoteDescriptor.isValid() ? remoteDescriptor : null;
    }

    private Map<String, String> resolveEntityMotions(StagePack pack, String defaultMotion, List<UUID> entityIds) {
        Set<String> available = pack.getVmdFiles().stream()
                .filter(file -> file.hasBones || file.hasMorphs)
                .map(file -> file.name)
                .collect(Collectors.toSet());
        var preferences = StageLocalPlaybackPreferences.getInstance();
        Map<String, String> assignments = new LinkedHashMap<>();
        for (UUID entityId : entityIds) {
            String chosen = preferences.entityMotion(pack.getName(), entityId);
            assignments.put(entityId.toString(), available.contains(chosen) ? chosen : defaultMotion);
        }
        return assignments;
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
