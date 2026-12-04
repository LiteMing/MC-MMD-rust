/* 文件职责：协调舞台模式下的相机、音频与观演状态。 */
package com.shiroha.mmdskin.stage.client.camera;

import com.shiroha.mmdskin.bridge.runtime.NativeAnimationPort;
import com.shiroha.mmdskin.config.StageConfig;
import com.shiroha.mmdskin.stage.client.StageClientRuntime;
import com.shiroha.mmdskin.stage.client.camera.port.StageCameraBroadcastPort;
import com.shiroha.mmdskin.stage.client.camera.port.StageCameraSessionPort;
import com.shiroha.mmdskin.stage.client.camera.port.StageCameraUiPort;
import com.shiroha.mmdskin.stage.client.camera.port.StagePlayerSyncPort;
import com.shiroha.mmdskin.stage.client.playback.port.PlayerStageAnimationPort;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import com.shiroha.mmdskin.ui.stage.StagePlaybackControlsScreen;
import net.minecraft.network.chat.Component;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Objects;
import java.util.UUID;

/** 文件职责：协调舞台模式下的相机、音频与观演状态。 */
public final class MMDCameraController {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final float MMD_TO_MC_SCALE = 0.09f;
    private static final float VMD_FPS = 30.0f;
    private static final long DOUBLE_ESC_WINDOW_NS = 600_000_000L;
    public static final float MAX_PLAYBACK_SPEED = 3f;
    private static final int SYNC_INTERVAL_FRAMES = 60;
    private static final float CATCHUP_SPEED_MAX = 1.15f;
    private static final float CATCHUP_SPEED_MIN = 0.85f;
    private static final float SYNC_TOLERANCE = 2.0f;
    private static final float INTRO_DURATION = 2.0f;
    private static final float OUTRO_DURATION = 2.5f;

    private final StageCameraSessionStateMachine stateMachine = new StageCameraSessionStateMachine();
    private final StageCameraPlaybackSession playbackSession = new StageCameraPlaybackSession();
    private final StageAudioPlayer audioPlayer = new StageAudioPlayer();
    private final MMDCameraData cameraData = new MMDCameraData();
    private final StageCameraEnvironmentController environmentController = new StageCameraEnvironmentController();

    private final StageCameraSessionPort sessionPort;
    private final StageCameraBroadcastPort broadcastPort;
    private final StageCameraUiPort uiPort;
    private final StagePlayerSyncPort playerSyncPort;
    private final PlayerStageAnimationPort playerStageAnimationPort;
    private final NativeAnimationPort animationPort;

    private boolean cinematicMode;
    private boolean freeCamera;

    private double anchorX;
    private double anchorY;
    private double anchorZ;
    private float anchorYaw;

    private double cameraX;
    private double cameraY;
    private double cameraZ;
    private float cameraPitch;
    private float cameraYaw;
    private float cameraRoll;
    private float cameraFov = 70.0f;

    private long lastTickTimeNs;
    private boolean escWasPressed;
    private long lastEscTimeNs;

    private UUID watchingHostUUID;
    private boolean waitingForHost;

    private float introElapsed;
    private StageCameraPose introStartPose = new StageCameraPose(0.0, 0.0, 0.0, 0.0f, 0.0f, 0.0f, 70.0f);
    private StageCameraPose standbyPose = new StageCameraPose(0.0, 0.0, 0.0, 15.0f, 180.0f, 0.0f, 70.0f);
    private float outroElapsed;
    private StageCameraPose outroStartPose = new StageCameraPose(0.0, 0.0, 0.0, 0.0f, 0.0f, 0.0f, 70.0f);
    private boolean outroIsGuest;

    public MMDCameraController(StageCameraSessionPort sessionPort,
                               StageCameraBroadcastPort broadcastPort,
                               StageCameraUiPort uiPort,
                               StagePlayerSyncPort playerSyncPort,
                               PlayerStageAnimationPort playerStageAnimationPort,
                               NativeAnimationPort animationPort) {
        this.sessionPort = Objects.requireNonNull(sessionPort, "sessionPort");
        this.broadcastPort = Objects.requireNonNull(broadcastPort, "broadcastPort");
        this.uiPort = Objects.requireNonNull(uiPort, "uiPort");
        this.playerSyncPort = Objects.requireNonNull(playerSyncPort, "playerSyncPort");
        this.playerStageAnimationPort = Objects.requireNonNull(playerStageAnimationPort, "playerStageAnimationPort");
        this.animationPort = Objects.requireNonNull(animationPort, "animationPort");
        this.cameraData.setAnimationPort(animationPort);
    }

    public static MMDCameraController getInstance() {
        return StageClientRuntime.get().cameraController();
    }

    public synchronized void enterStageMode() {
        if (!stateMachine.canEnterStageMode()) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        environmentController.enterStageCameraMode(minecraft);

        if (minecraft.player != null) {
            anchorX = minecraft.player.getX();
            anchorY = minecraft.player.getY();
            anchorZ = minecraft.player.getZ();
            anchorYaw = minecraft.player.getYRot();
            minecraft.player.setXRot(0.0f);
            minecraft.player.setYRot(anchorYaw);
            minecraft.player.yHeadRot = anchorYaw;
            minecraft.player.yBodyRot = anchorYaw;
        }

        computeIntroAndStandby(minecraft);
        introElapsed = 0.0f;
        lastTickTimeNs = System.nanoTime();
        escWasPressed = false;
        lastEscTimeNs = 0L;
        environmentController.resetStageInputState();
        if (sessionPort.getHostPlayerId() == null) {
            waitingForHost = false;
        }
        stateMachine.enterIntro();
        applyPose(introStartPose);
    }

    public synchronized boolean startStage(long motionAnim, long cameraAnim, boolean cinematic,
                              long modelHandle, String modelName, String audioPath, float heightOffset) {
        if (!stateMachine.canStartStage()) {
            return false;
        }

        boolean hasCameraData = playbackSession.configureStagePlayback(
                motionAnim,
                cameraAnim,
                modelHandle,
                modelName,
                heightOffset,
                animationPort
        );
        if (!hasCameraData) {
            LOGGER.warn("[舞台模式] 没有可用的相机数据，将以无相机模式继续");
        } else {
            cameraData.setAnimHandle(playbackSession.cameraAnimHandle());
        }

        cinematicMode = cinematic;
        if (cinematic) {
            environmentController.enterCinematicMode(Minecraft.getInstance());
        }

        if (modelHandle != 0L) {
            playerStageAnimationPort.prepareLocalModelForStage(modelHandle);
        }

        audioPlayer.setVolume(StageConfig.getInstance().audioVolume);
        if (audioPath != null && !audioPath.isEmpty()) {
            if (audioPlayer.load(audioPath)) {
                playbackSession.extendMaxFrame(audioPlayer.getDuration() * VMD_FPS);
                audioPlayer.play();
            } else {
                LOGGER.warn("[舞台模式] 音频加载失败: {}", audioPath);
            }
        }

        stateMachine.enterPlaying();
        lastTickTimeNs = System.nanoTime();
        escWasPressed = false;
        lastEscTimeNs = 0L;
        environmentController.resetStageInputState();
        return true;
    }

    public synchronized void exitStageMode() {
        if (stateMachine.isInactive()) {
            return;
        }
        if (stateMachine.isWatching()) {
            exitWatchMode();
            return;
        }

        boolean wasPlaying = stateMachine.isPlaying();
        if (wasPlaying) {
            cleanupPlayingResources();
        }

        restoreMouseGrab();
        Minecraft minecraft = Minecraft.getInstance();
        environmentController.restoreCameraType(minecraft);

        stateMachine.enterInactive();
        waitingForHost = false;
        playbackSession.clearAllState();

        if (wasPlaying) {
            broadcastPort.sendRemoteStageStop();
            if (sessionPort.isWatchingStage()) {
                playerSyncPort.stopLocalStageAnimation();
                waitingForHost = true;
                uiPort.openStageSelection();
            } else {
                sessionPort.closeHostedSession();
            }
        }

        environmentController.releaseAllKeys();
    }

    public synchronized void updateCamera() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null && stateMachine.shouldPinPlayer()) {
            minecraft.player.setPos(anchorX, anchorY, anchorZ);
            minecraft.player.setDeltaMovement(0, 0, 0);
        }

        switch (stateMachine.current()) {
            case INTRO -> updateIntro();
            case PLAYING -> updatePlaying();
            case OUTRO -> updateOutro();
            case WATCHING -> updateWatching();
            default -> {
            }
        }
    }

    public synchronized void checkEscapeKey() {
        if (stateMachine.isInactive()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen instanceof PauseScreen) {
            minecraft.setScreen(null);
            return;
        }
        if (minecraft.screen != null) {
            return;
        }

        long window = minecraft.getWindow().getWindow();
        boolean escNow = org.lwjgl.glfw.GLFW.glfwGetKey(window, org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE)
                == org.lwjgl.glfw.GLFW.GLFW_PRESS;
        if (escNow && !escWasPressed) {
            if (stateMachine.isPlaying()) {
                long now = System.nanoTime();
                if (lastEscTimeNs != 0L && now - lastEscTimeNs < DOUBLE_ESC_WINDOW_NS) {
                    lastEscTimeNs = 0L;
                    endPlayback();
                } else {
                    lastEscTimeNs = now;
                    if (cinematicMode) {
                        environmentController.leaveCinematicMode(minecraft);
                    }
                    if (minecraft.gui != null) {
                        minecraft.gui.setOverlayMessage(Component.translatable("gui.mmdskin.stage.esc_hint"), false);
                    }
                }
            } else if (stateMachine.isWatching()) {
                exitWatchMode();
            } else {
                exitStageMode();
            }
        }
        escWasPressed = escNow;
    }

    public void openPlaybackControls() {
        Minecraft minecraft = Minecraft.getInstance();
        if (hasPlaybackControls() && minecraft.screen == null) {
            environmentController.releaseForControls(minecraft);
            minecraft.setScreen(new StagePlaybackControlsScreen(this));
        }
    }

    public void closePlaybackControls() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return;
        if (minecraft.screen instanceof StagePlaybackControlsScreen) minecraft.setScreen(null);
        environmentController.restoreMouseGrab(minecraft);
    }

    public boolean hasPlaybackControls() {
        return stateMachine.isPlaying() || stateMachine.isWatching();
    }

    public boolean canControlTimeline() {
        return stateMachine.isPlaying() && !sessionPort.isWatchingStage();
    }

    public boolean isFreeCamera() {
        return freeCamera;
    }

    public void toggleFreeCamera() {
        if (!hasPlaybackControls()) return;
        freeCamera = !freeCamera;
        cameraRoll = 0f;
        if (!freeCamera && playbackSession.cameraAnimHandle() == 0L
                && playbackSession.watchCameraAnimHandle() == 0L) {
            applyPose(StageCameraTimeline.standbyPose(anchorX, anchorY, anchorZ, anchorYaw));
        }
    }

    public void turnFreeCamera(double dx, double dy) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!freeCamera || minecraft.screen != null || !minecraft.mouseHandler.isMouseGrabbed()) return;
        if (minecraft.options.invertYMouse().get()) dy = -dy;
        double sensitivity = minecraft.options.sensitivity().get() * 0.6 + 0.2;
        double scale = sensitivity * sensitivity * sensitivity * 1.2;
        cameraYaw = Mth.wrapDegrees(cameraYaw + (float) (dx * scale));
        cameraPitch = Mth.clamp(cameraPitch + (float) (dy * scale), -89f, 89f);
    }

    private void moveFreeCamera(float seconds) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen != null || !minecraft.mouseHandler.isMouseGrabbed()) return;
        var options = minecraft.options;
        Vec3 forward = Vec3.directionFromRotation(cameraPitch, cameraYaw);
        Vec3 left = Vec3.directionFromRotation(0, cameraYaw - 90f);
        Vec3 movement = forward.scale((options.keyUp.isDown() ? 1 : 0) - (options.keyDown.isDown() ? 1 : 0))
                .add(left.scale((options.keyLeft.isDown() ? 1 : 0) - (options.keyRight.isDown() ? 1 : 0)))
                .add(0, (options.keyJump.isDown() ? 1 : 0) - (options.keyShift.isDown() ? 1 : 0), 0);
        double speed = options.keySprint.isDown() ? 12 : 5;
        Vec3 step = movement.normalize().scale(speed * seconds);
        cameraX += step.x;
        cameraY += step.y;
        cameraZ += step.z;
    }

    public boolean isMouseReleased() {
        return environmentController.isMouseReleased();
    }

    public boolean isActive() {
        return stateMachine.isActive();
    }

    public boolean isPlaying() {
        return stateMachine.isPlaying();
    }

    public boolean isInStageMode() {
        return stateMachine.isActive();
    }

    public boolean isStagePlayingModel(long handle) {
        return stateMachine.isPlaying() && playbackSession.modelHandle() != 0L && playbackSession.modelHandle() == handle;
    }

    public float getAnchorYaw() {
        return anchorYaw;
    }

    public boolean isCinematicMode() {
        return cinematicMode;
    }

    public float getCurrentFrame() {
        return playbackSession.currentFrame();
    }

    public synchronized long getMotionAnimationHandle() {
        return playbackSession.motionAnimHandle();
    }

    public synchronized void updateLocalStageModelBinding(long modelHandle, String modelName) {
        if (!stateMachine.isPlaying() && !stateMachine.isWatching()) return;
        playbackSession.updateModelBinding(modelHandle, modelName);
        if (modelHandle != 0L) playerStageAnimationPort.prepareLocalModelForStage(modelHandle);
    }

    public synchronized void extendPlaybackForEntityMotions(float animationEndFrame) {
        playbackSession.extendMaxFrame(animationEndFrame);
    }

    public float getMaxFrame() {
        return playbackSession.maxFrame();
    }

    public float getProgress() {
        return playbackSession.maxFrame() > 0 ? playbackSession.currentFrame() / playbackSession.maxFrame() : 0.0f;
    }

    public double getCameraX() {
        return cameraX;
    }

    public double getCameraY() {
        return cameraY;
    }

    public double getCameraZ() {
        return cameraZ;
    }

    public float getCameraPitch() {
        return cameraPitch;
    }

    public float getCameraYaw() {
        return cameraYaw;
    }

    public float getCameraRoll() {
        return cameraRoll;
    }

    public float getCameraFov() {
        return cameraFov;
    }

    public synchronized void togglePlaybackPause() {
        setPlaybackSpeed(getPlaybackSpeed() == 0f ? playbackSession.resumeSpeed() : 0f);
    }

    public synchronized void setPlaybackSpeed(float speed) {
        if (!canControlTimeline()) return;
        float previous = getPlaybackSpeed();
        playbackSession.setPlaybackSpeed(speed);
        float current = getPlaybackSpeed();
        if (previous == current) return;
        boolean pauseChanged = previous == 0f || current == 0f;
        if (pauseChanged) seekTimeline(playbackSession.currentFrame());
        audioPlayer.setPlaybackSpeed(current);
        broadcastTimeline(pauseChanged);
    }

    public synchronized void seekPlayback(float frame) {
        if (!canControlTimeline() || !Float.isFinite(frame)) return;
        seekTimeline(frame);
        broadcastTimeline(true);
    }

    private void seekTimeline(float frame) {
        playbackSession.seek(frame);
        playerSyncPort.syncStageFrame(playbackSession.currentFrame());
        audioPlayer.setPlaybackPosition(playbackSession.currentFrame() / VMD_FPS);
        lastTickTimeNs = System.nanoTime();
    }

    private void broadcastTimeline(boolean seek) {
        UUID sessionId = sessionPort.getSessionId();
        if (sessionPort.isSessionHost() && sessionId != null) {
            broadcastPort.sendFrameSync(sessionId, playbackSession.currentFrame(), playbackSession.playbackSpeed(), seek);
        }
    }

    public synchronized float getPlaybackSpeed() {
        return playbackSession.playbackSpeed();
    }

    public synchronized String getActiveStageModelName() {
        return playbackSession.modelName();
    }

    public synchronized boolean isWaitingForHost() {
        return waitingForHost;
    }

    public synchronized void setWaitingForHost(boolean waiting) {
        this.waitingForHost = waiting;
    }

    public synchronized UUID getWatchingHostUUID() {
        return watchingHostUUID;
    }

    public synchronized void enterWatchMode(UUID hostUUID) {
        if (stateMachine.isWatching()) {
            return;
        }
        if (!stateMachine.isInactive()) {
            forceCleanupForWatch();
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            return;
        }

        var host = minecraft.level.getPlayerByUUID(hostUUID);
        if (host == null) {
            return;
        }

        environmentController.enterStageCameraMode(minecraft);

        anchorX = host.getX();
        anchorY = host.getY();
        anchorZ = host.getZ();
        anchorYaw = host.getYRot();
        watchingHostUUID = hostUUID;

        cinematicMode = StageConfig.getInstance().cinematicMode;
        if (cinematicMode) {
            environmentController.enterCinematicMode(minecraft);
        }

        lastTickTimeNs = System.nanoTime();
        escWasPressed = false;
        environmentController.resetStageInputState();
        playbackSession.clearPresentationState();
        stateMachine.enterWatching();
    }

    public synchronized void setWatchCamera(long cameraAnimHandle, float heightOffset) {
        if (!stateMachine.isWatching()) {
            return;
        }
        if (playbackSession.watchCameraAnimHandle() != 0L) {
            animationPort.deleteAnimation(playbackSession.watchCameraAnimHandle());
        }
        playbackSession.configureWatchCamera(cameraAnimHandle, heightOffset, animationPort);
        if (cameraAnimHandle != 0L && animationPort.hasCameraData(cameraAnimHandle)) {
            cameraData.setAnimHandle(cameraAnimHandle);
        }
    }

    public synchronized void setWatchMotion(long motionAnim, long modelHandle, String modelName) {
        if (!stateMachine.isWatching()) {
            return;
        }
        playbackSession.configureWatchMotion(motionAnim, modelHandle, modelName, animationPort);
        if (modelHandle != 0L) {
            playerStageAnimationPort.prepareLocalModelForStage(modelHandle);
        }
    }

    public synchronized void loadWatchAudio(String audioPath) {
        if (!stateMachine.isWatching()) {
            return;
        }
        audioPlayer.setVolume(StageConfig.getInstance().audioVolume);
        if (audioPlayer.load(audioPath)) {
            playbackSession.extendMaxFrame(audioPlayer.getDuration() * VMD_FPS);
            audioPlayer.play();
            audioPlayer.setPlaybackSpeed(playbackSession.playbackSpeed());
            audioPlayer.setPlaybackPosition(playbackSession.currentFrame() / VMD_FPS);
        } else {
            LOGGER.warn("[WATCHING] 音频加载失败: {}", audioPath);
        }
    }

    public synchronized void syncAudioPosition(float seconds) {
        if (!audioPlayer.isLoaded() || playbackSession.playbackSpeed() == 0f) {
            return;
        }
        if (seconds >= audioPlayer.getDuration()) return;
        float current = audioPlayer.getPlaybackPosition();
        if (!audioPlayer.isPlaying() || Math.abs(current - seconds) > 0.15f) {
            audioPlayer.setPlaybackPosition(seconds);
        }
    }

    public synchronized void exitWatchMode() {
        exitWatchMode(true);
    }

    public synchronized void exitWatchMode(boolean sendLeave) {
        if (!stateMachine.isWatching()) {
            return;
        }

        audioPlayer.cleanup();
        playerSyncPort.stopStageEntityAnimations();
        if (cinematicMode) {
            environmentController.leaveCinematicMode(Minecraft.getInstance());
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) {
            playerSyncPort.stopLocalStageAnimation();
            broadcastPort.sendRemoteStageStop();
            UUID hostPlayerId = sessionPort.getHostPlayerId();
            UUID sessionId = sessionPort.getSessionId();
            if (sendLeave && hostPlayerId != null && sessionId != null) {
                broadcastPort.sendLeave(hostPlayerId, sessionId);
            }

            anchorX = minecraft.player.getX();
            anchorY = minecraft.player.getY();
            anchorZ = minecraft.player.getZ();
            anchorYaw = minecraft.player.getYRot();
        }

        computeIntroAndStandby(minecraft);
        playerStageAnimationPort.restoreLocalModelState();
        if (playbackSession.motionAnimHandle() != 0L) {
            animationPort.deleteAnimation(playbackSession.motionAnimHandle());
        }
        if (playbackSession.watchCameraAnimHandle() != 0L) {
            animationPort.deleteAnimation(playbackSession.watchCameraAnimHandle());
            playbackSession.clearWatchCameraHandle();
        }

        playbackSession.clearPresentationState();
        outroStartPose = currentPose();
        outroElapsed = 0.0f;
        lastTickTimeNs = System.nanoTime();
        outroIsGuest = true;
        restoreMouseGrab();

        if (sendLeave) {
            sessionPort.stopWatching();
            watchingHostUUID = null;
        } else {
            sessionPort.stopWatchingStageOnly();
            waitingForHost = true;
        }
        stateMachine.enterOutro();
    }

    public synchronized void onFrameSync(float hostFrame) {
        if (!stateMachine.isWatching() && !stateMachine.isPlaying()) {
            return;
        }
        if (Float.isFinite(hostFrame)) playbackSession.setTargetSyncFrame(hostFrame);
    }

    public synchronized void onFrameSync(float hostFrame, Float speed, boolean seek) {
        if (!hasPlaybackControls() || !Float.isFinite(hostFrame)) return;
        boolean wasPaused = getPlaybackSpeed() == 0f;
        if (speed != null) {
            playbackSession.setPlaybackSpeed(speed);
        }
        boolean paused = getPlaybackSpeed() == 0f;
        if (seek || wasPaused != paused || paused && playbackSession.currentFrame() != hostFrame) seekTimeline(hostFrame);
        else onFrameSync(hostFrame);
        if (speed != null) audioPlayer.setPlaybackSpeed(getPlaybackSpeed());
    }

    public boolean isWatching() {
        return stateMachine.isWatching();
    }

    public boolean shouldBlockInput() {
        return stateMachine.shouldBlockInput();
    }

    public boolean shouldBlockWorldInput() {
        return stateMachine.shouldBlockWorldInput(Minecraft.getInstance().screen != null);
    }

    void setStateForTesting(StageCameraSessionStateMachine.StageState state) {
        stateMachine.set(state);
    }

    StageCameraSessionStateMachine.StageState getStateForTesting() {
        return stateMachine.current();
    }

    private void computeIntroAndStandby(Minecraft minecraft) {
        if (minecraft.gameRenderer != null && minecraft.gameRenderer.getMainCamera() != null) {
            var camera = minecraft.gameRenderer.getMainCamera();
            introStartPose = new StageCameraPose(
                    camera.getPosition().x,
                    camera.getPosition().y,
                    camera.getPosition().z,
                    camera.getXRot(),
                    camera.getYRot(),
                    0.0f,
                    (float) minecraft.options.fov().get()
            );
        } else if (minecraft.player != null) {
            introStartPose = new StageCameraPose(
                    minecraft.player.getX(),
                    minecraft.player.getEyeY(),
                    minecraft.player.getZ(),
                    minecraft.player.getXRot(),
                    minecraft.player.getYRot(),
                    0.0f,
                    (float) minecraft.options.fov().get()
            );
        }
        standbyPose = StageCameraTimeline.standbyPose(anchorX, anchorY, anchorZ, anchorYaw);
    }

    private void updateIntro() {
        long now = System.nanoTime();
        float deltaTime = StageCameraTimeline.cappedDeltaSeconds(now, lastTickTimeNs);
        lastTickTimeNs = now;
        introElapsed += deltaTime;
        applyPose(StageCameraTimeline.interpolateIntro(introStartPose, standbyPose, introElapsed, INTRO_DURATION));
        if (introElapsed >= INTRO_DURATION) {
            applyPose(standbyPose);
            stateMachine.enterStandby();
        }
    }

    private void updatePlaying() {
        long now = System.nanoTime();
        float deltaTime = StageCameraTimeline.cappedDeltaSeconds(now, lastTickTimeNs);
        lastTickTimeNs = now;

        if (freeCamera) moveFreeCamera(deltaTime);
        if (cinematicMode && lastEscTimeNs != 0L && now - lastEscTimeNs >= DOUBLE_ESC_WINDOW_NS) {
            Minecraft.getInstance().options.hideGui = true;
            lastEscTimeNs = 0L;
        }

        StagePlaybackAdvance advance = playbackSession.advance(
                deltaTime,
                VMD_FPS,
                CATCHUP_SPEED_MAX,
                CATCHUP_SPEED_MIN,
                SYNC_TOLERANCE
        );
        if (advance.completed()) {
            endPlayback();
            return;
        }

        audioPlayer.setPlaybackSpeed(advance.effectiveSpeed());
        syncStagePresentation(playbackSession.currentFrame());
        if (playbackSession.shouldBroadcastFrameSync(SYNC_INTERVAL_FRAMES)) broadcastTimeline(false);

        if (!freeCamera && playbackSession.cameraAnimHandle() != 0L) {
            cameraData.update(playbackSession.currentFrame());
            applyPose(StageCameraTimeline.playbackPose(
                    cameraData,
                    anchorX,
                    anchorY,
                    anchorZ,
                    anchorYaw,
                    playbackSession.cameraHeightOffset(),
                    MMD_TO_MC_SCALE
            ));
        }
    }

    private void updateOutro() {
        long now = System.nanoTime();
        float deltaTime = StageCameraTimeline.cappedDeltaSeconds(now, lastTickTimeNs);
        lastTickTimeNs = now;
        outroElapsed += deltaTime;
        applyPose(StageCameraTimeline.interpolateOutro(outroStartPose, standbyPose, outroElapsed, OUTRO_DURATION));
        if (outroElapsed >= OUTRO_DURATION) {
            applyPose(standbyPose);
            stateMachine.enterStandby();
            uiPort.openStageSelection();
        }
    }

    private void updateWatching() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null && watchingHostUUID != null) {
            var host = minecraft.level.getPlayerByUUID(watchingHostUUID);
            if (host != null) {
                anchorX = host.getX();
                anchorY = host.getY();
                anchorZ = host.getZ();
                anchorYaw = host.getYRot();
            }
        }

        long now = System.nanoTime();
        float deltaTime = StageCameraTimeline.cappedDeltaSeconds(now, lastTickTimeNs);
        lastTickTimeNs = now;

        StagePlaybackAdvance advance = playbackSession.advance(
                deltaTime,
                VMD_FPS,
                CATCHUP_SPEED_MAX,
                CATCHUP_SPEED_MIN,
                SYNC_TOLERANCE
        );
        if (advance.completed()) {
            exitWatchMode(true);
            return;
        }

        audioPlayer.setPlaybackSpeed(advance.effectiveSpeed());
        syncStagePresentation(playbackSession.currentFrame());
        if (freeCamera) {
            moveFreeCamera(deltaTime);
            return;
        }
        if (playbackSession.watchCameraAnimHandle() == 0L) {
            applyPose(StageCameraTimeline.standbyPose(anchorX, anchorY, anchorZ, anchorYaw));
            return;
        }

        cameraData.update(playbackSession.currentFrame());
        applyPose(StageCameraTimeline.playbackPose(
                cameraData,
                anchorX,
                anchorY,
                anchorZ,
                anchorYaw,
                playbackSession.cameraHeightOffset(),
                MMD_TO_MC_SCALE
        ));
    }

    private void cleanupPlayingResources() {
        audioPlayer.cleanup();
        playerSyncPort.stopStageEntityAnimations();
        broadcastPort.stopStageEntities();
        if (cinematicMode) {
            environmentController.leaveCinematicMode(Minecraft.getInstance());
        }
        playerStageAnimationPort.restoreLocalModelState();
        if (playbackSession.motionAnimHandle() != 0L) {
            animationPort.deleteAnimation(playbackSession.motionAnimHandle());
        }
        if (playbackSession.cameraAnimHandle() != 0L
                && playbackSession.cameraAnimHandle() != playbackSession.motionAnimHandle()) {
            animationPort.deleteAnimation(playbackSession.cameraAnimHandle());
        }
    }

    private void endPlayback() {
        restoreMouseGrab();
        cleanupPlayingResources();
        playbackSession.clearPresentationState();
        outroStartPose = currentPose();
        outroElapsed = 0.0f;
        lastTickTimeNs = System.nanoTime();
        outroIsGuest = sessionPort.isWatchingStage();
        stateMachine.enterOutro();

        if (outroIsGuest) {
            playerSyncPort.stopLocalStageAnimation();
            broadcastPort.sendRemoteStageStop();
            sessionPort.stopWatchingStageOnly();
        } else {
            broadcastPort.sendRemoteStageStop();
            sessionPort.notifyMembersStageEnd();
        }
    }

    private void forceCleanupForWatch() {
        if (stateMachine.isPlaying()) {
            cleanupPlayingResources();
        }
        if (playbackSession.watchCameraAnimHandle() != 0L) {
            animationPort.deleteAnimation(playbackSession.watchCameraAnimHandle());
            playbackSession.clearWatchCameraHandle();
        }
        restoreMouseGrab();
        playbackSession.clearAllState();
        waitingForHost = false;
        stateMachine.enterInactive();
    }

    private void restoreMouseGrab() {
        closePlaybackControls();
        freeCamera = false;
        escWasPressed = false;
        lastEscTimeNs = 0L;
    }

    private void syncStagePresentation(float frame) {
        playerSyncPort.syncStageFrame(frame);
        syncAudioPosition(frame / VMD_FPS);
    }

    private StageCameraPose currentPose() {
        return new StageCameraPose(cameraX, cameraY, cameraZ, cameraPitch, cameraYaw, cameraRoll, cameraFov);
    }

    private void applyPose(StageCameraPose pose) {
        cameraX = pose.x();
        cameraY = pose.y();
        cameraZ = pose.z();
        cameraPitch = pose.pitch();
        cameraYaw = pose.yaw();
        cameraRoll = pose.roll();
        cameraFov = pose.fov();
    }
}
