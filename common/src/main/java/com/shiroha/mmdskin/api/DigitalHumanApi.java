package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.digitalhuman.DigitalHumanAction;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanArkitMapper;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanMoodTimeline;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanClientController;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanMood;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanProvider;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * Mod-agnostic Digital Human Foundation API for MMDSkin.
 *
 * Designed for direct consumption from:
 * - KubeJS / Rhino scripts ({@code Java.loadClass('com.shiroha.mmdskin.api.DigitalHumanApi')})
 * - External LLM / JEV intent routers
 * - Companion / dialogue / TTS mods
 * - {@code /mmdskin dh ...} Brigadier commands
 *
 * All public methods strictly use Rhino-safe types (primitives, {@code String}, {@code String[]},
 * {@code Entity}, {@code LivingEntity}, JSON strings) — never private JDK collection classes.
 * Calls on the logical server automatically sync to all tracking clients (and replay persistent
 * configuration / active mood / active looping gesture when a new player starts tracking).
 */
public final class DigitalHumanApi {
    private static volatile BiConsumer<LivingEntity, DigitalHumanAction> serverTransport;

    /**
     * Tracks server-side persistent config and active long-lived actions per entity so players who
     * start tracking the entity later receive the current digital-human configuration immediately.
     */
    private static final Map<LivingEntity, ServerMirrorState> SERVER_STATE = new WeakHashMap<>();

    private DigitalHumanApi() {
    }

    /** Reusable mutable frame for allocation-free client render-loop updates. Angles are degrees. */
    public static final class RealtimePerformance {
        public boolean speaking;
        public float[] arkitWeights;
        public String moodId;
        public float moodIntensity;
        public float vowelA, vowelI, vowelU, vowelE, vowelO;
        public float vocalEnergy;
        public float mouthSmileL, mouthSmileR, mouthGrin, mouthCat, mouthFrown, mouthPout;
        public float browHappyL, browHappyR, browUpL, browUpR, browDownL, browDownR;
        public float browAngryL, browAngryR, browSadL, browSadR;
        public float eyeSmile, eyeGentleL, eyeGentleR, eyeHalfL, eyeHalfR, eyeSerious;
        public float eyeSurprise, eyeShy, eyeWinkL, eyeWinkR, pupilSmall;
        public float blush, pale, sweat;
        public float headPitchDeg, headYawDeg, headRollDeg, eyeYawDeg, eyePitchDeg;
        public float ttlSeconds = 0.20f;
    }

    // ==================== Capability & Introspection (Rhino-safe) ====================

    /** Returns true if this entity is a LivingEntity capable of receiving digital-human directives. */
    public static boolean supports(Entity entity) {
        return entity instanceof LivingEntity;
    }

    /** Returns all 13 canonical mood IDs as a plain {@code String[]}. */
    public static String[] getMoodNames() {
        return DigitalHumanMood.canonicalNames();
    }

    /**
     * Client-side introspection: returns all PMX/VRM morph names available on the entity's currently
     * loaded MMD model. On a dedicated server returns an empty array.
     */
    public static String[] getAvailableMorphNames(Entity entity) {
        if (!(entity instanceof LivingEntity living) || !living.level().isClientSide()) {
            return new String[0];
        }
        return DigitalHumanClientController.getAvailableMorphNames(living.getUUID());
    }

    /**
     * Returns a compact JSON catalog of supported moods and capabilities (safe to {@code JSON.parse} in KubeJS).
     */
    public static String catalogJson(Entity entity) {
        boolean supported = supports(entity);
        boolean bound = entity instanceof LivingEntity living && !living.level().isClientSide() && ModelStateApi.isBound(living);
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"available\":").append(supported)
                .append(",\"bound\":").append(bound)
                .append(",\"moods\":[");
        String[] moods = DigitalHumanMood.canonicalNames();
        for (int i = 0; i < moods.length; i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(moods[i]).append('"');
        }
        sb.append("],\"owned_requests\":true,\"supports_raw_morphs\":true,\"supports_gesture_weight\":true,\"supports_timeline\":true,\"supports_arkit_frame\":true}");
        return sb.toString();
    }

    /**
     * Returns a compact JSON summary of the entity's current digital-human configuration & overrides.
     */
    public static String statusJson(Entity entity) {
        if (!(entity instanceof LivingEntity living)) {
            return "{\"available\":false}";
        }
        if (living.level().isClientSide()) {
            return DigitalHumanClientController.getClientStatusJson(living.getUUID());
        }
        synchronized (SERVER_STATE) {
            ServerMirrorState mirror = SERVER_STATE.get(living);
            if (mirror == null) {
                return "{\"available\":true,\"autoMood\":true,\"autoGesture\":true,\"gestureWeightCap\":1.0,\"expressionScale\":1.0,\"mood\":\"\"}";
            }
            return mirror.toStatusJson();
        }
    }

    // ==================== Emotion / Expression ====================

    /** Sets an explicit mood (supports English, Chinese, and common synonyms). durationSeconds <= 0 means persistent. */
    public static boolean setMood(LivingEntity entity, String moodId, float intensity, float durationSeconds) {
        return setMoodOwned(entity, moodId, intensity, durationSeconds, "");
    }

    /** Owned-lease variant of {@link #setMood}, cleanly releasable via {@link #releaseOwned(LivingEntity, String)}. */
    public static boolean setMoodOwned(LivingEntity entity, String moodId, float intensity, float durationSeconds, String owner) {
        DigitalHumanMood parsed = DigitalHumanMood.parse(moodId);
        if (entity == null || parsed == null) {
            return false;
        }
        float clampedIntensity = clamp(intensity <= 0f ? 0.85f : intensity, 0.05f, 1.0f);
        return dispatch(entity, DigitalHumanAction.setMood(entity.getUUID(), parsed.id(), clampedIntensity, durationSeconds, owner));
    }

    /** Clears any explicit mood override and returns control to providers / ambient state. */
    public static boolean clearMood(LivingEntity entity) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.clearMood(entity.getUUID()));
    }

    /**
     * Plays a multi-segment emotion timeline for automatic mid-dialogue expression transitions.
     * Spec format: {@code "0:surprised:0.95;1.6:shy:0.9:照れ=0.9;3.4:playful:0.9:wink=right;5.0:happy:0.95"}
     * (or {@code "demo"} for the built-in 4-beat showcase).
     */
    public static boolean setMoodTimeline(LivingEntity entity, String timelineSpec, float totalDurationSeconds) {
        return setMoodTimelineOwned(entity, timelineSpec, totalDurationSeconds, "");
    }

    /** Owned-lease variant of {@link #setMoodTimeline} (ideal for JEV / KubeJS dialogue turns). */
    public static boolean setMoodTimelineOwned(LivingEntity entity, String timelineSpec, float totalDurationSeconds, String owner) {
        if (entity == null || DigitalHumanMoodTimeline.parse(timelineSpec, totalDurationSeconds) == null) {
            return false;
        }
        return dispatch(entity, DigitalHumanAction.setMoodTimeline(entity.getUUID(), timelineSpec, totalDurationSeconds, owner));
    }

    /** Stops any active emotion timeline cleanly. */
    public static boolean clearTimeline(LivingEntity entity) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.clearTimeline(entity.getUUID()));
    }

    /**
     * Feeds a real-time Apple ARKit 52 (or NeuroSync 68-dim) blendshape frame.
     * On the client (e.g. from {@code cchat_voicechat_bridge} during SVC audio playback), this updates
     * in memory at 60fps with zero network overhead; on the server it syncs mapped A/I/U/E/O visemes.
     */
    public static boolean setArkitFrame(LivingEntity entity, float[] weights, float durationSeconds) {
        if (entity == null || weights == null || weights.length == 0) {
            return false;
        }
        float dur = durationSeconds > 0f ? durationSeconds : 0.15f;
        if (entity.level().isClientSide()) {
            DigitalHumanClientController.receiveArkitFrame(entity.getUUID(), weights, dur);
            return true;
        }
        DigitalHumanArkitMapper.MappedFrame mapped = DigitalHumanArkitMapper.map(weights);
        return setViseme(entity, mapped.vowelA(), mapped.vowelI(), mapped.vowelU(), mapped.vowelE(), mapped.vowelO(), dur);
    }

    /** Clears an active ARKit / NeuroSync blendshape stream frame. */
    public static boolean clearArkitFrame(LivingEntity entity) {
        if (entity == null) return false;
        if (entity.level().isClientSide()) {
            DigitalHumanClientController.clearArkitFrame(entity.getUUID());
            return true;
        }
        return stopSpeech(entity);
    }

    /** Atomically replaces a client-side real-time performance frame. Reuse the frame instance. */
    public static boolean pushRealtimePerformance(LivingEntity entity, RealtimePerformance frame) {
        if (entity == null || frame == null) return false;
        if (!entity.level().isClientSide()) return false;
        DigitalHumanClientController.receiveRealtimePerformance(entity.getUUID(), frame);
        return true;
    }

    /** Releases the real-time frame and lets the solver's springs return channels to neutral. */
    public static void clearRealtimePerformance(LivingEntity entity) {
        if (entity != null && entity.level().isClientSide()) {
            DigitalHumanClientController.clearRealtimePerformance(entity.getUUID());
        }
    }

    /** Directly drives any raw PMX/VRM morph by name (e.g. "照れ", "星目", "ハイライト消し", "ω"). */
    public static boolean setMorph(LivingEntity entity, String morphName, float weight, float durationSeconds) {
        return setMorphOwned(entity, morphName, weight, durationSeconds, "");
    }

    /** Owned-lease variant of {@link #setMorph}. */
    public static boolean setMorphOwned(LivingEntity entity, String morphName, float weight, float durationSeconds, String owner) {
        if (entity == null || morphName == null || morphName.isBlank()) {
            return false;
        }
        return dispatch(entity, DigitalHumanAction.setMorph(entity.getUUID(), morphName, clamp(weight, 0f, 1f), durationSeconds, owner));
    }

    /** Releases a previously set raw morph override. */
    public static boolean clearMorph(LivingEntity entity, String morphName) {
        if (entity == null || morphName == null || morphName.isBlank()) {
            return false;
        }
        return dispatch(entity, DigitalHumanAction.clearMorph(entity.getUUID(), morphName));
    }

    /** Triggers a crisp wink pulse on the left or right eye. */
    public static boolean triggerWink(LivingEntity entity, boolean rightEye, float durationSeconds) {
        if (entity == null) return false;
        float dur = durationSeconds > 0f ? durationSeconds : 0.42f;
        return dispatch(entity, DigitalHumanAction.triggerWink(entity.getUUID(), rightEye, dur));
    }

    // ==================== Speech, Thinking & Lip-Sync ====================

    /** Sets explicit thinking state (tilted head, pondering eyes/brows). timeoutSeconds <= 0 means until cleared. */
    public static boolean setThinking(LivingEntity entity, boolean thinking, float timeoutSeconds) {
        return setThinkingOwned(entity, thinking, timeoutSeconds, "");
    }

    public static boolean setThinkingOwned(LivingEntity entity, boolean thinking, float timeoutSeconds, String owner) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.setThinking(entity.getUUID(), thinking, timeoutSeconds, owner));
    }

    /** Pushes dialogue text & typewriter progress directly (mod-agnostic alternative to CChat). */
    public static boolean setSpeechText(LivingEntity entity, String utteranceId, String text, int visibleGlyphs, boolean complete) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.setSpeechText(entity.getUUID(), utteranceId, text, visibleGlyphs, complete));
    }

    /** Directly drives A/I/U/E/O lip-sync visemes (ideal for TTS / audio-driven lip-sync bridges). */
    public static boolean setViseme(LivingEntity entity, float a, float i, float u, float e, float o, float durationSeconds) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.setViseme(entity.getUUID(), a, i, u, e, o, durationSeconds));
    }

    /** Stops explicit speech / viseme playback cleanly. */
    public static boolean stopSpeech(LivingEntity entity) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.stopSpeech(entity.getUUID()));
    }

    // ==================== Upper-Body Gestures & Anti-Clipping ====================

    /**
     * Plays an explicit upper-body gesture clip on Layer 1 with adjustable blend weight (0..1).
     * Lower weights (e.g. 0.45-0.65) gently scale arm motion to prevent sleeve/dress clipping.
     */
    public static boolean playGesture(LivingEntity entity, String clipName, float weight, boolean loop,
                                      float fadeSeconds, float durationSeconds) {
        return playGestureOwned(entity, clipName, weight, loop, fadeSeconds, durationSeconds, "");
    }

    /** Owned-lease variant of {@link #playGesture} (ideal for JEV / KubeJS action routers). */
    public static boolean playGestureOwned(LivingEntity entity, String clipName, float weight, boolean loop,
                                           float fadeSeconds, float durationSeconds, String owner) {
        if (entity == null || clipName == null || clipName.isBlank()) {
            return false;
        }
        return dispatch(entity, DigitalHumanAction.playGesture(
                entity.getUUID(), clipName,
                clamp(weight <= 0f ? 1.0f : weight, 0.05f, 1.0f),
                loop, fadeSeconds, durationSeconds, owner));
    }

    /** Smoothly fades out the active upper-body gesture on Layer 1. */
    public static boolean stopGesture(LivingEntity entity, float fadeSeconds) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.stopGesture(entity.getUUID(), fadeSeconds));
    }

    // ==================== Automation & Per-Entity Calibration ====================

    /**
     * Enables/disables automatic text-heuristic mood guessing.
     * Set to {@code false} when JEV or an external LLM router explicitly drives moods.
     */
    public static boolean setAutoMoodEnabled(LivingEntity entity, boolean enabled) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.setAutoMood(entity.getUUID(), enabled));
    }

    /**
     * Enables/disables built-in hash-cycled speech gestures.
     * Set to {@code false} when JEV decides exact gestures or to suppress gestures on wide-sleeve models.
     */
    public static boolean setAutoGestureEnabled(LivingEntity entity, boolean enabled) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.setAutoGesture(entity.getUUID(), enabled));
    }

    /**
     * Caps upper-body gesture blend weight [0..1] for this entity (e.g. 0.50 for kimono/wide-sleeve models
     * to prevent arm-cloth clipping while keeping gentle motion).
     */
    public static boolean setGestureWeightCap(LivingEntity entity, float maxWeight) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.setGestureWeightCap(entity.getUUID(), clamp(maxWeight, 0f, 1f)));
    }

    /** Multiplies facial expression intensity [0..2] (default 1.0; raise to 1.25 for subtle models, lower to 0.7 for exaggerated ones). */
    public static boolean setExpressionScale(LivingEntity entity, float scale) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.setExpressionScale(entity.getUUID(), clamp(scale, 0f, 2f)));
    }

    // ==================== Head Pose & Gaze Offsets ====================

    public static boolean setHeadPoseOffset(LivingEntity entity, float pitchDeg, float yawDeg, float rollDeg, float durationSeconds) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.setHeadPoseOffset(entity.getUUID(), pitchDeg, yawDeg, rollDeg, durationSeconds));
    }

    public static boolean setGazeOffset(LivingEntity entity, float yawDeg, float pitchDeg, float durationSeconds) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.setGazeOffset(entity.getUUID(), yawDeg, pitchDeg, durationSeconds));
    }

    // ==================== Lease & Reset ====================

    /** Releases all mood, morph, thinking, and gesture leases owned by {@code owner}. */
    public static boolean releaseOwned(LivingEntity entity, String owner) {
        if (entity == null || owner == null || owner.isBlank()) {
            return false;
        }
        return dispatch(entity, DigitalHumanAction.releaseOwner(entity.getUUID(), owner));
    }

    /** Resets all digital-human overrides and restores default settings for this entity. */
    public static boolean clearAll(LivingEntity entity) {
        if (entity == null) return false;
        return dispatch(entity, DigitalHumanAction.clearAll(entity.getUUID()));
    }

    // ==================== Client Provider Registry ====================

    /** Registers an optional client-side dialogue/AI presentation provider (e.g. "cchat"). */
    public static void registerProvider(String id, DigitalHumanProvider provider) {
        DigitalHumanClientController.registerProvider(id, provider);
    }

    /** Unregisters a previously registered client-side provider. */
    public static void unregisterProvider(String id) {
        DigitalHumanClientController.unregisterProvider(id);
    }

    // ==================== Loader Network Integration ====================

    /** Loader integration hook. Bound once during Forge/Fabric network registration. */
    public static void bindTransport(BiConsumer<LivingEntity, DigitalHumanAction> sender) {
        serverTransport = sender;
    }

    /**
     * Returns persistent actions to replay to a player who just started tracking {@code entity}.
     */
    public static List<DigitalHumanAction> snapshotForNewObserver(LivingEntity entity) {
        if (entity == null) return List.of();
        synchronized (SERVER_STATE) {
            ServerMirrorState mirror = SERVER_STATE.get(entity);
            if (mirror == null) return List.of();
            return mirror.buildReplayActions(entity.getUUID());
        }
    }

    private static boolean dispatch(LivingEntity entity, DigitalHumanAction action) {
        if (entity.level().isClientSide()) {
            DigitalHumanClientController.receiveAction(action);
            return true;
        }
        if (entity.level() instanceof ServerLevel level && !level.getServer().isSameThread()) {
            level.getServer().execute(() -> dispatchOnServerThread(entity, action));
            return true;
        }
        return dispatchOnServerThread(entity, action);
    }

    private static boolean dispatchOnServerThread(LivingEntity entity, DigitalHumanAction action) {
        synchronized (SERVER_STATE) {
            if (action.kind() == DigitalHumanAction.Kind.CLEAR_ALL) {
                SERVER_STATE.remove(entity);
            } else {
                SERVER_STATE.computeIfAbsent(entity, k -> new ServerMirrorState()).record(action);
            }
        }
        var sender = serverTransport;
        if (sender != null) {
            sender.accept(entity, action);
            return true;
        }
        return false;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private static final class ServerMirrorState {
        boolean autoMood = true;
        boolean autoGesture = true;
        float gestureWeightCap = 1.0f;
        float expressionScale = 1.0f;
        DigitalHumanAction persistentMood;
        DigitalHumanAction persistentGesture;
        final Map<String, DigitalHumanAction> persistentMorphs = new LinkedHashMap<>();

        void record(DigitalHumanAction a) {
            switch (a.kind()) {
                case SET_AUTO_MOOD -> autoMood = a.flag();
                case SET_AUTO_GESTURE -> autoGesture = a.flag();
                case SET_GESTURE_WEIGHT_CAP -> gestureWeightCap = a.f1();
                case SET_EXPRESSION_SCALE -> expressionScale = a.f1();
                case SET_MOOD -> persistentMood = (a.durationSeconds() <= 0f) ? a : null;
                case CLEAR_MOOD -> persistentMood = null;
                case PLAY_GESTURE -> persistentGesture = (a.flag() && a.durationSeconds() <= 0f) ? a : null;
                case STOP_GESTURE -> persistentGesture = null;
                case SET_MORPH -> {
                    if (a.f1() <= 0.001f || a.durationSeconds() > 0f) {
                        persistentMorphs.remove(a.primaryText());
                    } else {
                        persistentMorphs.put(a.primaryText(), a);
                    }
                }
                case CLEAR_MORPH -> persistentMorphs.remove(a.primaryText());
                case RELEASE_OWNER -> {
                    String owner = a.owner();
                    if (persistentMood != null && owner.equals(persistentMood.owner())) persistentMood = null;
                    if (persistentGesture != null && owner.equals(persistentGesture.owner())) persistentGesture = null;
                    persistentMorphs.values().removeIf(m -> owner.equals(m.owner()));
                }
                default -> {}
            }
        }

        List<DigitalHumanAction> buildReplayActions(java.util.UUID entityId) {
            List<DigitalHumanAction> list = new ArrayList<>();
            if (!autoMood) list.add(DigitalHumanAction.setAutoMood(entityId, false));
            if (!autoGesture) list.add(DigitalHumanAction.setAutoGesture(entityId, false));
            if (Math.abs(gestureWeightCap - 1.0f) > 0.001f) list.add(DigitalHumanAction.setGestureWeightCap(entityId, gestureWeightCap));
            if (Math.abs(expressionScale - 1.0f) > 0.001f) list.add(DigitalHumanAction.setExpressionScale(entityId, expressionScale));
            if (persistentMood != null) list.add(persistentMood);
            if (persistentGesture != null) list.add(persistentGesture);
            list.addAll(persistentMorphs.values());
            return list;
        }

        String toStatusJson() {
            String moodStr = persistentMood != null ? persistentMood.primaryText() : "";
            return "{\"available\":true"
                    + ",\"autoMood\":" + autoMood
                    + ",\"autoGesture\":" + autoGesture
                    + ",\"gestureWeightCap\":" + gestureWeightCap
                    + ",\"expressionScale\":" + expressionScale
                    + ",\"mood\":\"" + moodStr + "\""
                    + ",\"persistentMorphCount\":" + persistentMorphs.size()
                    + "}";
        }
    }
}
