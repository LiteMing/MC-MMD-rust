package com.shiroha.mmdskin.digitalhuman;

import com.shiroha.mmdskin.api.DigitalHumanApi;
import com.shiroha.mmdskin.bridge.runtime.NativeMorphPort;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanFaceSolver.FrameInput;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanFaceSolver.Phase;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanFaceSolver.PoseOffsets;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanMorphResolver.ResolvedMorphs;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanProvider.Snapshot;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanSpeechAnalyzer.MoodResult;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanSpeechAnalyzer.VowelTarget;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelInstance;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Mod-agnostic client-side runtime controller for MMDSkin's digital human foundation.
 *
 * Priority layering (highest to lowest):
 * 1. Explicit API / script / JEV / command overrides (with optional owner lease & TTL).
 * 2. Pluggable external {@link DigitalHumanProvider}s (e.g. optional CreatureChat adapter).
 * 3. Ambient living presence (proximity warmth, hurt grimace, sleep/death relaxation).
 */
public final class DigitalHumanClientController {
    private static final int GESTURE_LAYER = 1;
    private static final float DEFAULT_GESTURE_FADE_IN_SEC = 0.24f;
    private static final float DEFAULT_GESTURE_FADE_OUT_SEC = 0.28f;
    private static final float AFTERGLOW_DURATION_SEC = 2.4f;
    private static final float PROXIMITY_RADIUS_SQ = 20.25f; // 4.5 blocks
    private static final String[] UPPER_BODY_ROOTS = {"上半身", "上半身2", "upper_body", "UpperBody", "chest"};

    private static final float AUTO_GESTURE_CROSSFADE_SEC = 0.36f;

    // Optional user custom talk clips (probed silently via animationIfPresent)
    private static final String[] CUSTOM_TALK_CLIPS = {"talk", "talk_1", "talk_2", "talk_3", "speaking", "chat"};
    // Built-in upper-body VMD clips extracted to 3d-skin/DefaultAnim by MmdClientResourceBootstrap
    private static final String[] GESTURES_NEUTRAL = {"talk_explain", "talk_left", "talk_both"};
    private static final String[] GESTURES_HAPPY = {"talk_both", "talk_explain", "wave", "talk_left"};
    private static final String[] GESTURES_GENTLE = {"talk_left", "talk_explain", "talk_think"};
    private static final String[] GESTURES_EMPHATIC = {"talk_emphatic", "talk_both", "talk_explain"};
    private static final String[] GESTURES_THINKING = {"talk_think", "talk_left"};

    private static final NativeMorphPort NOOP_MORPH_PORT = new NativeMorphPort() {
        @Override public void setMorphWeight(long modelHandle, int morphIndex, float weight) {}
        @Override public void resetAllMorphs(long modelHandle) {}
        @Override public void syncGpuMorphWeights(long modelHandle) {}
        @Override public int applyVpdMorph(long modelHandle, String filePath) { return 0; }
    };

    private static final Map<UUID, EntityState> STATES = new ConcurrentHashMap<>();
    private static final Map<String, DigitalHumanProvider> PROVIDERS = new ConcurrentHashMap<>();
    private static volatile NativeMorphPort morphPort = NOOP_MORPH_PORT;

    private DigitalHumanClientController() {
    }

    public static void configureRuntimeCollaborators(NativeMorphPort port) {
        morphPort = port != null ? port : NOOP_MORPH_PORT;
    }

    public static void registerProvider(String id, DigitalHumanProvider provider) {
        if (id != null && !id.isBlank() && provider != null) {
            PROVIDERS.put(id.trim(), provider);
        }
    }

    public static void unregisterProvider(String id) {
        if (id != null && !id.isBlank()) {
            PROVIDERS.remove(id.trim());
        }
    }

    /** Applies a network-synced or local {@link DigitalHumanAction} immediately on the client. */
    public static void receiveAction(DigitalHumanAction action) {
        if (action == null || action.entityId() == null) {
            return;
        }
        EntityState state = STATES.computeIfAbsent(action.entityId(), EntityState::new);
        state.applyAction(action);
    }

    /** Zero-allocation client-side 60fps entry point for NeuroSync / ARKit / webcam tracking bridges. */
    public static void receiveArkitFrame(UUID entityId, float[] weights, float durationSeconds) {
        if (entityId == null || weights == null || weights.length == 0) {
            return;
        }
        EntityState state = STATES.computeIfAbsent(entityId, EntityState::new);
        state.setArkitFrame(DigitalHumanArkitMapper.map(weights), durationSeconds);
    }

    public static void clearArkitFrame(UUID entityId) {
        if (entityId == null) return;
        EntityState state = STATES.get(entityId);
        if (state != null) {
            state.clearArkitFrame();
        }
    }

    /** Client-thread hot path. The caller may reuse and mutate {@code frame} after this returns. */
    public static void receiveRealtimePerformance(UUID entityId, DigitalHumanApi.RealtimePerformance frame) {
        if (entityId == null || frame == null) return;
        EntityState state = STATES.computeIfAbsent(entityId, EntityState::new);
        state.setRealtimePerformance(frame);
    }

    public static void clearRealtimePerformance(UUID entityId) {
        if (entityId == null) return;
        EntityState state = STATES.get(entityId);
        if (state != null) state.clearRealtimePerformance();
    }

    static boolean resolveSpeaking(boolean realtimeActive, boolean realtimeSpeaking,
                                    boolean explicitSpeech, boolean providerSpeaking,
                                    boolean explicitViseme, boolean arkitActive) {
        return realtimeActive ? realtimeSpeaking
                : explicitSpeech || providerSpeaking || explicitViseme || arkitActive;
    }

    static float decrementRealtimeTtl(float remainingSeconds, float deltaSeconds) {
        return Math.max(0f, remainingSeconds - Math.max(0f, deltaSeconds));
    }

    static boolean shouldUseIdleAmbient(boolean idle, boolean dead, boolean sleeping,
                                        boolean hasExplicitMood, boolean realtimeActive) {
        return idle && !dead && !sleeping && !hasExplicitMood && !realtimeActive;
    }

    static float resolveRealtimeSpeechEnergy(boolean realtimeActive, boolean realtimeSpeaking,
                                             float realtimeEnergy, float fallbackEnergy) {
        if (!realtimeActive || !realtimeSpeaking || !Float.isFinite(realtimeEnergy)) return fallbackEnergy;
        return Mth.clamp(realtimeEnergy, 0f, 1f);
    }

    public static void update(LivingEntity entity, ManagedModel managed) {
        if (entity == null || managed == null || managed.modelInstance() == null) {
            return;
        }
        long handle = managed.modelInstance().getModelHandle();
        if (handle == 0L) {
            return;
        }
        UUID entityId = entity.getUUID();
        EntityState state = STATES.computeIfAbsent(entityId, EntityState::new);
        state.tick(entity, managed, handle);
    }

    public static PoseOffsets getPoseOffsets(UUID entityId) {
        if (entityId == null) {
            return PoseOffsets.ZERO;
        }
        EntityState state = STATES.get(entityId);
        return state != null ? state.currentOffsets : PoseOffsets.ZERO;
    }

    public static String[] getAvailableMorphNames(UUID entityId) {
        if (entityId == null) {
            return new String[0];
        }
        EntityState state = STATES.get(entityId);
        if (state == null || state.lastModelHandle == 0L) {
            return new String[0];
        }
        return DigitalHumanMorphResolver.listMorphNames(state.lastModelHandle);
    }

    public static String getClientStatusJson(UUID entityId) {
        EntityState state = entityId != null ? STATES.get(entityId) : null;
        if (state == null) {
            return "{\"tracked\":false}";
        }
        return state.toStatusJson();
    }

    public static void removeEntity(UUID entityId) {
        if (entityId != null) {
            STATES.remove(entityId);
        }
    }

    public static void clear() {
        STATES.clear();
    }

    private static Snapshot pollProviders(UUID entityId) {
        if (PROVIDERS.isEmpty()) {
            return Snapshot.INACTIVE;
        }
        Snapshot fallbackThinking = Snapshot.INACTIVE;
        for (DigitalHumanProvider provider : PROVIDERS.values()) {
            try {
                Snapshot snap = provider.observe(entityId);
                if (snap != null && snap.speaking()) {
                    return snap;
                }
                if (snap != null && snap.thinking() && !fallbackThinking.isActive()) {
                    fallbackThinking = snap;
                }
            } catch (Throwable ignored) {
            }
        }
        return fallbackThinking;
    }

    private static float computeProximityWarmth(LivingEntity entity) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc != null ? mc.player : null;
        if (player == null || player == entity) {
            return 0.0f;
        }
        double distSq = entity.distanceToSqr(player);
        if (distSq > PROXIMITY_RADIUS_SQ) {
            return 0.0f;
        }
        double dist = Math.sqrt(distSq);
        return Mth.clamp((float) (1.0 - dist / 4.5), 0.0f, 1.0f);
    }

    private static float computeAmbientRain(LivingEntity entity) {
        if (entity.level() == null) {
            return 0.0f;
        }
        return entity.level().isRainingAt(entity.blockPosition().above()) ? 1.0f : 0.0f;
    }

    private static float computeAmbientNight(LivingEntity entity) {
        if (entity.level() == null || !entity.level().dimensionType().hasSkyLight()) {
            return 0.0f;
        }
        if (entity.getDeltaMovement().horizontalDistanceSqr() >= 0.0004) {
            return 0.0f;
        }
        long dayTime = Math.floorMod(entity.level().getDayTime(), 24000L);
        if (dayTime < 14500L || dayTime > 22500L) {
            return 0.0f;
        }
        // Smooth bell curve peaking around midnight (18000)
        float distFromMidnight = Math.abs(dayTime - 18000L) / 4000.0f;
        return Mth.clamp((1.0f - distFromMidnight) * 0.85f, 0.0f, 0.85f);
    }

    static String selectAutoGestureClip(boolean thinkingOnly, MoodResult activeMood, float vocalEmphasis,
                                        int utteranceSeed, int cycle, String previousClip,
                                        Predicate<String> hasClip) {
        int baseHash = Math.abs(utteranceSeed);
        if (!thinkingOnly) {
            for (int i = 0; i < CUSTOM_TALK_CLIPS.length; i++) {
                String candidate = CUSTOM_TALK_CLIPS[(baseHash + cycle + i) % CUSTOM_TALK_CLIPS.length];
                if (hasClip.test(candidate)) {
                    return candidate;
                }
            }
        }
        String[] pool;
        if (thinkingOnly) {
            pool = GESTURES_THINKING;
        } else if (vocalEmphasis >= 0.72f) {
            pool = GESTURES_EMPHATIC;
        } else {
            DigitalHumanMood mood = activeMood != null ? activeMood.mood() : DigitalHumanMood.NEUTRAL;
            pool = switch (mood) {
                case HAPPY, EXCITED, PLAYFUL -> GESTURES_HAPPY;
                case CURIOUS, SHY, SAD, THINKING, RELIEVED -> GESTURES_GENTLE;
                case ANGRY, SURPRISED, FLUSTERED, SKEPTICAL -> GESTURES_EMPHATIC;
                case NEUTRAL -> GESTURES_NEUTRAL;
            };
        }
        String fallback = null;
        for (int i = 0; i < pool.length; i++) {
            String candidate = pool[(baseHash + cycle + i) % pool.length];
            if (!hasClip.test(candidate)) {
                continue;
            }
            if (fallback == null) {
                fallback = candidate;
            }
            // Only use "wave" on opening cycle so NPCs don't randomly wave mid-paragraph
            if ("wave".equals(candidate) && cycle > 0) {
                continue;
            }
            if (pool.length > 1 && candidate.equals(previousClip)) {
                continue;
            }
            return candidate;
        }
        return fallback;
    }

    static float computeTargetGestureWeight(boolean thinkingOnly, float vocalEnergy, float vocalEmphasis,
                                            float speechPauseSec, float gestureWeightCap) {
        float cap = Mth.clamp(gestureWeightCap, 0.0f, 1.0f);
        if (thinkingOnly) {
            return 0.62f * cap;
        }
        if (speechPauseSec > 0.28f) {
            return 0.36f * cap;
        }
        float drive = Mth.clamp(vocalEnergy * 0.65f + vocalEmphasis * 0.55f, 0.0f, 1.0f);
        return (0.72f + 0.28f * drive) * cap;
    }

    private static final class RawMorphLease {
        float weight;
        float remainingSec; // <= 0 means persistent until cleared
        boolean hasTtl;
        String owner;
    }

    private static final class EntityState {
        private final UUID entityId;
        private final DigitalHumanFaceSolver faceSolver = new DigitalHumanFaceSolver();
        private long lastModelHandle;
        private long lastUpdateMs;
        private boolean layerMaskPrepared;

        // Per-entity configuration (script/JEV controllable)
        private boolean autoMoodEnabled = true;
        private boolean autoGestureEnabled = true;
        private float gestureWeightCap = 1.0f;
        private float expressionScale = 1.0f;

        // Explicit script/API mood lease
        private DigitalHumanMood explicitMood;
        private float explicitMoodIntensity = 0.85f;
        private float explicitMoodRemainingSec;
        private boolean explicitMoodHasTtl;
        private String explicitMoodOwner = "";

        // Multi-segment mood timeline (automatic mid-dialogue expression switching)
        private static final String TIMELINE_MORPH_OWNER = "__dh_timeline__";
        private DigitalHumanMoodTimeline activeTimeline;
        private float timelineElapsedSec;
        private int timelineAppliedIndex = -1;
        private String timelineOwner = "";

        // Real-time ARKit 52 / NeuroSync 68 blendshape stream frame
        private DigitalHumanArkitMapper.MappedFrame activeArkitFrame;
        private float arkitRemainingSec;
        private final DigitalHumanArkitMapper.MappedFrame realtimeArkitFrame =
                new DigitalHumanArkitMapper.MappedFrame(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        private final DigitalHumanFaceSolver.ContinuousChannels realtimeChannels = new DigitalHumanFaceSolver.ContinuousChannels();
        private boolean realtimeSpeaking;
        private float realtimeRemainingSec;
        private String realtimeMoodId;
        private float realtimeMoodIntensity;

        // Explicit raw morph overrides
        private final Map<String, RawMorphLease> rawMorphLeases = new LinkedHashMap<>();
        private final Map<String, Float> rawMorphFrame = new HashMap<>();

        // Explicit wink pulse
        private float explicitWinkRemainingSec;
        private boolean explicitWinkRight;

        // Explicit thinking override
        private boolean explicitThinking;
        private float explicitThinkingRemainingSec;
        private boolean explicitThinkingHasTtl;
        private String explicitThinkingOwner = "";

        // Explicit script speech text
        private boolean explicitSpeechActive;
        private String explicitUtteranceId = "";
        private String explicitSpeechText = "";
        private int explicitVisibleGlyphs;

        // Explicit external viseme override
        private VowelTarget explicitViseme;
        private float explicitVisemeRemainingSec;

        // Explicit gesture lease
        private String explicitGestureClip = "";
        private float explicitGestureWeight = 1.0f;
        private boolean explicitGestureLoop;
        private float explicitGestureFadeSec = DEFAULT_GESTURE_FADE_IN_SEC;
        private float explicitGestureRemainingSec;
        private boolean explicitGestureHasTtl;
        private String explicitGestureOwner = "";
        private boolean explicitGesturePendingStart;
        private boolean explicitGesturePlaying;
        private boolean stopGestureRequested;
        private float stopGestureFadeSec = DEFAULT_GESTURE_FADE_OUT_SEC;

        // Explicit pose & gaze offsets
        private float extraHeadPitchRad, extraHeadYawRad, extraHeadRollRad;
        private float extraHeadPoseRemainingSec;
        private boolean extraHeadPoseHasTtl;
        private float extraEyeYawRad, extraEyePitchRad;
        private float extraGazeRemainingSec;
        private boolean extraGazeHasTtl;

        // Provider / speech tracking state
        private String utteranceId = "";
        private String lastFullText = "";
        private int lastVisibleGlyphs = -1;
        private MoodResult macroMood = MoodResult.NEUTRAL;
        private MoodResult liveMood = MoodResult.NEUTRAL;
        private VowelTarget targetVowel = VowelTarget.SILENT;
        private float syllablePulse;
        private float emphasisPulse;
        private float afterglowRemaining;

        // Auto gesture layer state
        private boolean autoGestureActive;
        private boolean autoGestureIsThinking;
        private int autoGestureCycle;
        private float autoGestureElapsed;
        private float autoGestureWeight;
        private float smoothedVocalEnergy;
        private float vocalEmphasis;
        private float speechPauseSec;
        private boolean resumedFromPause;
        private String activeAutoGestureName = "";

        private PoseOffsets currentOffsets = PoseOffsets.ZERO;

        private EntityState(UUID entityId) {
            this.entityId = entityId;
        }

        synchronized void setRealtimePerformance(DigitalHumanApi.RealtimePerformance frame) {
            realtimeChannels.active = true;
            realtimeSpeaking = frame.speaking;
            realtimeChannels.speaking = frame.speaking;
            realtimeChannels.vowelA = frame.vowelA; realtimeChannels.vowelI = frame.vowelI;
            realtimeChannels.vowelU = frame.vowelU; realtimeChannels.vowelE = frame.vowelE;
            realtimeChannels.vowelO = frame.vowelO;
            realtimeChannels.vocalEnergy = frame.vocalEnergy;
            realtimeRemainingSec = Math.max(0.02f, Math.min(2.0f,
                    Float.isFinite(frame.ttlSeconds) ? frame.ttlSeconds : 0.20f));
            realtimeMoodId = frame.moodId;
            realtimeMoodIntensity = Mth.clamp(Float.isFinite(frame.moodIntensity) ? frame.moodIntensity : 0f, 0f, 1f);
            realtimeChannels.moodIntensity = realtimeMoodIntensity;
            realtimeChannels.mouthSmileL = frame.mouthSmileL; realtimeChannels.mouthSmileR = frame.mouthSmileR;
            realtimeChannels.mouthGrin = frame.mouthGrin; realtimeChannels.mouthCat = frame.mouthCat;
            realtimeChannels.mouthFrown = frame.mouthFrown; realtimeChannels.mouthPout = frame.mouthPout;
            realtimeChannels.browHappyL = frame.browHappyL; realtimeChannels.browHappyR = frame.browHappyR;
            realtimeChannels.browUpL = frame.browUpL; realtimeChannels.browUpR = frame.browUpR;
            realtimeChannels.browDownL = frame.browDownL; realtimeChannels.browDownR = frame.browDownR;
            realtimeChannels.browAngryL = frame.browAngryL; realtimeChannels.browAngryR = frame.browAngryR;
            realtimeChannels.browSadL = frame.browSadL; realtimeChannels.browSadR = frame.browSadR;
            realtimeChannels.eyeSmile = frame.eyeSmile; realtimeChannels.eyeGentleL = frame.eyeGentleL;
            realtimeChannels.eyeGentleR = frame.eyeGentleR; realtimeChannels.eyeHalfL = frame.eyeHalfL;
            realtimeChannels.eyeHalfR = frame.eyeHalfR; realtimeChannels.eyeSerious = frame.eyeSerious;
            realtimeChannels.eyeSurprise = frame.eyeSurprise; realtimeChannels.eyeShy = frame.eyeShy;
            realtimeChannels.eyeWinkL = frame.eyeWinkL; realtimeChannels.eyeWinkR = frame.eyeWinkR;
            realtimeChannels.pupilSmall = frame.pupilSmall; realtimeChannels.blush = frame.blush;
            realtimeChannels.pale = frame.pale; realtimeChannels.sweat = frame.sweat;
            realtimeChannels.headPitchDeg = frame.headPitchDeg; realtimeChannels.headYawDeg = frame.headYawDeg;
            realtimeChannels.headRollDeg = frame.headRollDeg; realtimeChannels.eyeYawDeg = frame.eyeYawDeg;
            realtimeChannels.eyePitchDeg = frame.eyePitchDeg;
            if (frame.arkitWeights != null && frame.arkitWeights.length > 0) {
                activeArkitFrame = DigitalHumanArkitMapper.map(frame.arkitWeights, realtimeArkitFrame);
                arkitRemainingSec = realtimeRemainingSec;
            } else {
                activeArkitFrame = null;
                arkitRemainingSec = 0f;
            }
        }

        synchronized void clearRealtimePerformance() {
            realtimeChannels.active = false;
            realtimeChannels.speaking = false;
            realtimeSpeaking = false;
            realtimeRemainingSec = 0f;
            realtimeMoodId = null;
            realtimeMoodIntensity = 0f;
            realtimeChannels.moodIntensity = 0f;
            activeArkitFrame = null;
            arkitRemainingSec = 0f;
        }

        synchronized void applyAction(DigitalHumanAction a) {
            switch (a.kind()) {
                case SET_MOOD -> {
                    DigitalHumanMood parsed = DigitalHumanMood.parse(a.primaryText());
                    if (parsed != null) {
                        explicitMood = parsed;
                        explicitMoodIntensity = Mth.clamp(a.f1() <= 0f ? 0.85f : a.f1(), 0.05f, 1.0f);
                        explicitMoodHasTtl = a.durationSeconds() > 0f;
                        explicitMoodRemainingSec = Math.max(0f, a.durationSeconds());
                        explicitMoodOwner = a.owner();
                    }
                }
                case CLEAR_MOOD -> {
                    explicitMood = null;
                    explicitMoodRemainingSec = 0f;
                    explicitMoodHasTtl = false;
                    explicitMoodOwner = "";
                }
                case SET_MOOD_TIMELINE -> {
                    DigitalHumanMoodTimeline parsed = DigitalHumanMoodTimeline.parse(a.secondaryText(), a.durationSeconds());
                    clearTimelineInternal();
                    if (parsed != null) {
                        activeTimeline = parsed;
                        timelineElapsedSec = 0f;
                        timelineAppliedIndex = -1;
                        timelineOwner = a.owner();
                        applyTimelineKeyframeIfChanged();
                    }
                }
                case CLEAR_TIMELINE -> clearTimelineInternal();
                case SET_MORPH -> {
                    if (!a.primaryText().isEmpty()) {
                        float w = Mth.clamp(a.f1(), 0f, 1f);
                        if (w <= 0.001f) {
                            rawMorphLeases.remove(a.primaryText());
                        } else {
                            RawMorphLease lease = rawMorphLeases.computeIfAbsent(a.primaryText(), k -> new RawMorphLease());
                            lease.weight = w;
                            lease.hasTtl = a.durationSeconds() > 0f;
                            lease.remainingSec = Math.max(0f, a.durationSeconds());
                            lease.owner = a.owner();
                        }
                    }
                }
                case CLEAR_MORPH -> rawMorphLeases.remove(a.primaryText());
                case TRIGGER_WINK -> {
                    explicitWinkRight = a.flag();
                    explicitWinkRemainingSec = a.durationSeconds() > 0f ? a.durationSeconds() : 0.42f;
                }
                case SET_THINKING -> {
                    explicitThinking = a.flag();
                    explicitThinkingHasTtl = a.durationSeconds() > 0f;
                    explicitThinkingRemainingSec = Math.max(0f, a.durationSeconds());
                    explicitThinkingOwner = a.owner();
                }
                case SET_SPEECH_TEXT -> {
                    explicitSpeechActive = !a.flag(); // flag == complete
                    explicitUtteranceId = a.primaryText().isEmpty() ? ("api-" + System.nanoTime()) : a.primaryText();
                    explicitSpeechText = a.secondaryText();
                    explicitVisibleGlyphs = a.i1() > 0 ? a.i1() : explicitSpeechText.length();
                    if (a.flag()) {
                        explicitSpeechActive = false;
                    }
                }
                case SET_VISEME -> {
                    explicitViseme = new VowelTarget(
                            Mth.clamp(a.f1(), 0f, 1f),
                            Mth.clamp(a.f2(), 0f, 1f),
                            Mth.clamp(a.f3(), 0f, 1f),
                            Mth.clamp(a.f4(), 0f, 1f),
                            Mth.clamp(a.f5(), 0f, 1f),
                            false);
                    explicitVisemeRemainingSec = a.durationSeconds() > 0f ? a.durationSeconds() : 0.35f;
                }
                case STOP_SPEECH -> {
                    explicitSpeechActive = false;
                    explicitViseme = null;
                    explicitVisemeRemainingSec = 0f;
                }
                case PLAY_GESTURE -> {
                    if (!a.primaryText().isEmpty()) {
                        explicitGestureClip = a.primaryText();
                        explicitGestureWeight = Mth.clamp(a.f1() <= 0f ? 1.0f : a.f1(), 0.05f, 1.0f);
                        explicitGestureFadeSec = Mth.clamp(a.f2() <= 0f ? DEFAULT_GESTURE_FADE_IN_SEC : a.f2(), 0.02f, 2.0f);
                        explicitGestureLoop = a.flag();
                        explicitGestureHasTtl = a.durationSeconds() > 0f;
                        explicitGestureRemainingSec = Math.max(0f, a.durationSeconds());
                        explicitGestureOwner = a.owner();
                        explicitGesturePendingStart = true;
                        stopGestureRequested = false;
                    }
                }
                case STOP_GESTURE -> {
                    explicitGestureClip = "";
                    explicitGesturePendingStart = false;
                    explicitGesturePlaying = false;
                    explicitGestureOwner = "";
                    stopGestureRequested = true;
                    stopGestureFadeSec = Mth.clamp(a.f1() <= 0f ? DEFAULT_GESTURE_FADE_OUT_SEC : a.f1(), 0.02f, 2.0f);
                }
                case SET_AUTO_MOOD -> autoMoodEnabled = a.flag();
                case SET_AUTO_GESTURE -> {
                    autoGestureEnabled = a.flag();
                    if (!autoGestureEnabled && autoGestureActive) {
                        stopGestureRequested = true;
                        stopGestureFadeSec = DEFAULT_GESTURE_FADE_OUT_SEC;
                    }
                }
                case SET_GESTURE_WEIGHT_CAP -> gestureWeightCap = Mth.clamp(a.f1(), 0.0f, 1.0f);
                case SET_EXPRESSION_SCALE -> expressionScale = Mth.clamp(a.f1(), 0.0f, 2.0f);
                case SET_HEAD_POSE_OFFSET -> {
                    extraHeadPitchRad = a.f1() * Mth.DEG_TO_RAD;
                    extraHeadYawRad = a.f2() * Mth.DEG_TO_RAD;
                    extraHeadRollRad = a.f3() * Mth.DEG_TO_RAD;
                    extraHeadPoseHasTtl = a.durationSeconds() > 0f;
                    extraHeadPoseRemainingSec = Math.max(0f, a.durationSeconds());
                }
                case SET_GAZE_OFFSET -> {
                    extraEyeYawRad = a.f1() * Mth.DEG_TO_RAD;
                    extraEyePitchRad = a.f2() * Mth.DEG_TO_RAD;
                    extraGazeHasTtl = a.durationSeconds() > 0f;
                    extraGazeRemainingSec = Math.max(0f, a.durationSeconds());
                }
                case RELEASE_OWNER -> releaseOwner(a.owner());
                case CLEAR_ALL -> clearAllOverrides();
            }
        }

        private void releaseOwner(String owner) {
            if (owner == null || owner.isEmpty()) return;
            if (owner.equals(explicitMoodOwner)) {
                explicitMood = null;
                explicitMoodOwner = "";
            }
            if (owner.equals(explicitThinkingOwner)) {
                explicitThinking = false;
                explicitThinkingOwner = "";
            }
            if (owner.equals(explicitGestureOwner)) {
                explicitGestureClip = "";
                explicitGesturePendingStart = false;
                if (explicitGesturePlaying) {
                    explicitGesturePlaying = false;
                    stopGestureRequested = true;
                    stopGestureFadeSec = DEFAULT_GESTURE_FADE_OUT_SEC;
                }
                explicitGestureOwner = "";
            }
            if (owner.equals(timelineOwner)) {
                clearTimelineInternal();
            }
            rawMorphLeases.values().removeIf(lease -> owner.equals(lease.owner));
        }

        synchronized void setArkitFrame(DigitalHumanArkitMapper.MappedFrame frame, float durationSec) {
            this.activeArkitFrame = frame;
            this.arkitRemainingSec = durationSec > 0f ? durationSec : 0.15f;
        }

        synchronized void clearArkitFrame() {
            this.activeArkitFrame = null;
            this.arkitRemainingSec = 0f;
        }

        private void clearTimelineInternal() {
            activeTimeline = null;
            timelineElapsedSec = 0f;
            timelineAppliedIndex = -1;
            timelineOwner = "";
            rawMorphLeases.values().removeIf(lease -> TIMELINE_MORPH_OWNER.equals(lease.owner));
        }

        private void applyTimelineKeyframeIfChanged() {
            if (activeTimeline == null) return;
            int idx = activeTimeline.activeIndexAt(timelineElapsedSec);
            if (idx == timelineAppliedIndex || idx < 0) return;
            timelineAppliedIndex = idx;
            DigitalHumanMoodTimeline.Keyframe kf = activeTimeline.keyframeAt(idx);
            if (kf == null) return;
            rawMorphLeases.values().removeIf(lease -> TIMELINE_MORPH_OWNER.equals(lease.owner));
            for (DigitalHumanMoodTimeline.ExtraMorph em : kf.extraMorphs()) {
                if (em.weight() > 0.001f) {
                    RawMorphLease lease = rawMorphLeases.computeIfAbsent(em.name(), k -> new RawMorphLease());
                    lease.weight = em.weight();
                    lease.hasTtl = false;
                    lease.remainingSec = 0f;
                    lease.owner = TIMELINE_MORPH_OWNER;
                }
            }
            if (kf.triggerWinkRight()) {
                explicitWinkRight = true;
                explicitWinkRemainingSec = 0.42f;
            } else if (kf.triggerWinkLeft()) {
                explicitWinkRight = false;
                explicitWinkRemainingSec = 0.42f;
            }
        }

        private void clearAllOverrides() {
            explicitMood = null;
            explicitMoodOwner = "";
            clearTimelineInternal();
            activeArkitFrame = null;
            arkitRemainingSec = 0f;
            rawMorphLeases.clear();
            explicitWinkRemainingSec = 0f;
            explicitThinking = false;
            explicitThinkingOwner = "";
            explicitSpeechActive = false;
            explicitViseme = null;
            explicitVisemeRemainingSec = 0f;
            explicitGestureClip = "";
            explicitGesturePendingStart = false;
            if (explicitGesturePlaying || autoGestureActive) {
                stopGestureRequested = true;
                stopGestureFadeSec = DEFAULT_GESTURE_FADE_OUT_SEC;
            }
            explicitGesturePlaying = false;
            explicitGestureOwner = "";
            extraHeadPitchRad = extraHeadYawRad = extraHeadRollRad = 0f;
            extraEyeYawRad = extraEyePitchRad = 0f;
            extraHeadPoseHasTtl = extraGazeHasTtl = false;
            autoMoodEnabled = true;
            autoGestureEnabled = true;
            gestureWeightCap = 1.0f;
            expressionScale = 1.0f;
        }

        synchronized void tick(LivingEntity entity, ManagedModel managed, long handle) {
            long now = System.currentTimeMillis();
            float dt = (lastUpdateMs == 0L) ? (1.0f / 60.0f) : Mth.clamp((now - lastUpdateMs) / 1000.0f, 0.001f, 0.1f);
            lastUpdateMs = now;

            if (lastModelHandle != handle) {
                if (lastModelHandle != 0L) {
                    faceSolver.releaseAllMorphs(morphPort, lastModelHandle);
                }
                lastModelHandle = handle;
                layerMaskPrepared = false;
                autoGestureActive = false;
                explicitGesturePlaying = false;
                activeAutoGestureName = "";
            }

            tickLeases(dt);

            boolean dead = entity.getHealth() <= 0.0f || entity.isDeadOrDying();
            boolean sleeping = entity.isSleeping();
            boolean hurt = entity.hurtTime > 0;
            if (dead && realtimeChannels.active) clearRealtimePerformance();

            // Combine explicit speech/thinking with external pluggable providers (e.g. CChat) and live ARKit stream
            Snapshot providerSnap = pollProviders(entityId);
            boolean speaking = !dead && !sleeping && resolveSpeaking(realtimeChannels.active, realtimeSpeaking,
                    explicitSpeechActive, providerSnap.speaking(), explicitViseme != null, activeArkitFrame != null);
            boolean thinking = !dead && !sleeping && !speaking && (explicitThinking || providerSnap.thinking());

            // 1. Speech & mood signals
            resumedFromPause = false;
            Phase phase;
            if (speaking) {
                phase = Phase.SPEAKING;
                afterglowRemaining = AFTERGLOW_DURATION_SEC;
                if (explicitSpeechActive) {
                    updateSpeakingSignals(explicitUtteranceId, explicitSpeechText, explicitVisibleGlyphs, null, 0f, dt);
                } else if (providerSnap.speaking()) {
                    updateSpeakingSignals(providerSnap.utteranceId(), providerSnap.fullText(),
                            providerSnap.visibleGlyphs(), providerSnap.moodHint(), providerSnap.moodIntensity(), dt);
                } else if (activeArkitFrame == null) {
                    // Viseme-only external speech (e.g. TTS audio amplitude)
                    syllablePulse = 0.7f;
                    emphasisPulse = Math.max(0f, emphasisPulse - dt * 2.8f);
                }

                float rawEnergy;
                float rawEmph;
                if (activeArkitFrame != null) {
                    float arkitMouth = Mth.clamp(Math.max(
                            Math.max(activeArkitFrame.vowelA(), activeArkitFrame.vowelO()),
                            Math.max(activeArkitFrame.vowelE(), Math.max(activeArkitFrame.vowelI(), activeArkitFrame.vowelU()))),
                            0.0f, 1.0f);
                    float arkitBrow = Mth.clamp(Math.max(activeArkitFrame.browUpL(), activeArkitFrame.browUpR()), 0.0f, 1.0f);
                    rawEnergy = Mth.clamp(arkitMouth * 1.15f + arkitBrow * 0.25f, 0.0f, 1.0f);
                    rawEmph = Mth.clamp(Math.max(emphasisPulse, arkitBrow * 0.85f + Math.max(0.0f, arkitMouth - 0.55f) * 0.9f), 0.0f, 1.0f);
                    // Sync head cadence to actual voice energy when Claire/NeuroSync is driving facial sync
                    syllablePulse = Mth.lerp(Mth.clamp(dt * 12.0f, 0.0f, 1.0f), syllablePulse, rawEnergy);
                    emphasisPulse = Math.max(emphasisPulse * Math.max(0.0f, 1.0f - dt * 2.8f), rawEmph * 0.85f);
                } else {
                    rawEnergy = resolveRealtimeSpeechEnergy(realtimeChannels.active, realtimeSpeaking,
                            realtimeChannels.vocalEnergy,
                            targetVowel.pause() ? syllablePulse * 0.25f : syllablePulse);
                    rawEmph = emphasisPulse;
                }
                if (realtimeChannels.active && realtimeSpeaking && activeArkitFrame == null) {
                    syllablePulse = Mth.lerp(Mth.clamp(dt * 12f, 0f, 1f), syllablePulse, rawEnergy);
                }
                float energyRate = rawEnergy > smoothedVocalEnergy ? 10.0f : 4.5f;
                smoothedVocalEnergy += (rawEnergy - smoothedVocalEnergy) * Mth.clamp(dt * energyRate, 0.0f, 1.0f);
                vocalEmphasis = Math.max(vocalEmphasis * Math.max(0.0f, 1.0f - dt * 3.2f), rawEmph);
                if (smoothedVocalEnergy < 0.10f) {
                    speechPauseSec += dt;
                } else if (smoothedVocalEnergy >= 0.14f) {
                    if (speechPauseSec >= 0.26f) {
                        resumedFromPause = true;
                    }
                    speechPauseSec = 0.0f;
                }
            } else if (thinking) {
                phase = Phase.THINKING;
                afterglowRemaining = 0.0f;
                syllablePulse = 0.0f;
                emphasisPulse = 0.0f;
                smoothedVocalEnergy = 0.0f;
                vocalEmphasis = 0.0f;
                speechPauseSec = 0.0f;
                targetVowel = VowelTarget.SILENT;
            } else {
                syllablePulse = 0.0f;
                emphasisPulse = Math.max(0.0f, emphasisPulse - dt * 3.5f);
                smoothedVocalEnergy = Math.max(0.0f, smoothedVocalEnergy - dt * 5.0f);
                vocalEmphasis = Math.max(0.0f, vocalEmphasis - dt * 3.5f);
                speechPauseSec = 0.0f;
                targetVowel = VowelTarget.SILENT;
                if (!realtimeChannels.active && !dead && !sleeping && afterglowRemaining > 0.0f) {
                    afterglowRemaining = Math.max(0.0f, afterglowRemaining - dt);
                    phase = Phase.AFTERGLOW;
                } else {
                    if (realtimeChannels.active) afterglowRemaining = 0f;
                    phase = Phase.IDLE;
                }
            }

            // 2. Resolve active mood (timeline > explicit API/JEV > provider hint > autoMood text analysis > NEUTRAL)
            DigitalHumanMoodTimeline.Keyframe timelineKf = (activeTimeline != null && timelineAppliedIndex >= 0)
                    ? activeTimeline.keyframeAt(timelineAppliedIndex) : null;
            boolean hasExplicitMood = (timelineKf != null) || (explicitMood != null);
            MoodResult activeMood;
            if (timelineKf != null) {
                activeMood = new MoodResult(timelineKf.mood(), timelineKf.intensity());
            } else if (explicitMood != null) {
                activeMood = new MoodResult(explicitMood, explicitMoodIntensity);
            } else if (realtimeChannels.active && realtimeMoodId != null && !realtimeMoodId.isBlank()) {
                DigitalHumanMood parsedRealtimeMood = DigitalHumanMood.parse(realtimeMoodId);
                activeMood = parsedRealtimeMood == null ? MoodResult.NEUTRAL
                        : new MoodResult(parsedRealtimeMood, Math.max(0.3f, realtimeMoodIntensity));
            } else if (autoMoodEnabled) {
                activeMood = liveMood;
            } else {
                activeMood = MoodResult.NEUTRAL;
            }

            // 3. Gesture layer (explicit JEV/API gesture > optional auto gesture)
            updateGestures(dt, managed, dead || sleeping, speaking, thinking, activeMood);

            // 4. Collect raw morph target snapshot
            Map<String, Float> rawTargets = rawMorphLeases.isEmpty() ? Collections.emptyMap() : buildRawMorphMap();

            float winkL = (explicitWinkRemainingSec > 0f && !explicitWinkRight) ? 0.96f : 0f;
            float winkR = (explicitWinkRemainingSec > 0f && explicitWinkRight) ? 0.96f : 0f;

            float afterglowFactor = (AFTERGLOW_DURATION_SEC > 0f)
                    ? Mth.clamp(afterglowRemaining / AFTERGLOW_DURATION_SEC, 0f, 1f) : 0f;
            boolean idleAmbient = shouldUseIdleAmbient(phase == Phase.IDLE, dead, sleeping,
                    hasExplicitMood, realtimeChannels.active);
            float proximity = idleAmbient ? computeProximityWarmth(entity) : 0f;
            float ambientRain = idleAmbient ? computeAmbientRain(entity) : 0f;
            float ambientNight = idleAmbient ? computeAmbientNight(entity) : 0f;
            boolean ambientUsingItem = idleAmbient && entity.isUsingItem();
            int seed = utteranceId.isEmpty() ? entityId.hashCode() : utteranceId.hashCode();

            VowelTarget activeVowel = (explicitViseme != null) ? explicitViseme : targetVowel;
            FrameInput input = new FrameInput(
                    phase,
                    activeMood,
                    hasExplicitMood,
                    activeVowel,
                    explicitViseme != null,
                    syllablePulse,
                    emphasisPulse,
                    afterglowFactor,
                    proximity,
                    hurt,
                    sleeping,
                    dead,
                    seed,
                    expressionScale,
                    winkL,
                    winkR,
                    extraHeadPitchRad,
                    extraHeadYawRad,
                    extraHeadRollRad,
                    extraEyePitchRad,
                    extraEyeYawRad,
                    rawTargets,
                    activeArkitFrame,
                    ambientRain,
                    ambientNight,
                    ambientUsingItem,
                    realtimeChannels);

            faceSolver.step(dt, input);
            ResolvedMorphs resolved = DigitalHumanMorphResolver.resolve(handle);
            faceSolver.applyToModel(morphPort, handle, resolved);
            currentOffsets = faceSolver.poseOffsets();
        }

        private void tickLeases(float dt) {
            if (realtimeChannels.active) {
                realtimeRemainingSec = decrementRealtimeTtl(realtimeRemainingSec, dt);
                if (realtimeRemainingSec <= 0f) clearRealtimePerformance();
            }
            if (activeTimeline != null) {
                timelineElapsedSec += dt;
                if (timelineElapsedSec >= activeTimeline.totalDurationSeconds()) {
                    clearTimelineInternal();
                } else {
                    applyTimelineKeyframeIfChanged();
                }
            }
            if (activeArkitFrame != null && !realtimeChannels.active) {
                arkitRemainingSec -= dt;
                if (arkitRemainingSec <= 0f) {
                    activeArkitFrame = null;
                }
            }
            if (explicitMood != null && explicitMoodHasTtl) {
                explicitMoodRemainingSec -= dt;
                if (explicitMoodRemainingSec <= 0f) {
                    explicitMood = null;
                    explicitMoodHasTtl = false;
                    explicitMoodOwner = "";
                }
            }
            if (!rawMorphLeases.isEmpty()) {
                Iterator<RawMorphLease> it = rawMorphLeases.values().iterator();
                while (it.hasNext()) {
                    RawMorphLease lease = it.next();
                    if (lease.hasTtl) {
                        lease.remainingSec -= dt;
                        if (lease.remainingSec <= 0f) {
                            it.remove();
                        }
                    }
                }
            }
            if (explicitWinkRemainingSec > 0f) {
                explicitWinkRemainingSec = Math.max(0f, explicitWinkRemainingSec - dt);
            }
            if (explicitThinking && explicitThinkingHasTtl) {
                explicitThinkingRemainingSec -= dt;
                if (explicitThinkingRemainingSec <= 0f) {
                    explicitThinking = false;
                    explicitThinkingHasTtl = false;
                    explicitThinkingOwner = "";
                }
            }
            if (explicitViseme != null) {
                explicitVisemeRemainingSec -= dt;
                if (explicitVisemeRemainingSec <= 0f) {
                    explicitViseme = null;
                }
            }
            if (explicitGesturePlaying && explicitGestureHasTtl) {
                explicitGestureRemainingSec -= dt;
                if (explicitGestureRemainingSec <= 0f) {
                    explicitGestureClip = "";
                    explicitGesturePlaying = false;
                    explicitGestureHasTtl = false;
                    explicitGestureOwner = "";
                    stopGestureRequested = true;
                    stopGestureFadeSec = DEFAULT_GESTURE_FADE_OUT_SEC;
                }
            }
            if (extraHeadPoseHasTtl) {
                extraHeadPoseRemainingSec -= dt;
                if (extraHeadPoseRemainingSec <= 0f) {
                    extraHeadPitchRad = extraHeadYawRad = extraHeadRollRad = 0f;
                    extraHeadPoseHasTtl = false;
                }
            }
            if (extraGazeHasTtl) {
                extraGazeRemainingSec -= dt;
                if (extraGazeRemainingSec <= 0f) {
                    extraEyeYawRad = extraEyePitchRad = 0f;
                    extraGazeHasTtl = false;
                }
            }
        }

        private void updateSpeakingSignals(String nextUtteranceId, String fullText, int glyphs,
                                           DigitalHumanMood providerMoodHint, float providerMoodIntensity, float dt) {
            String safeId = nextUtteranceId != null ? nextUtteranceId : "";
            boolean newUtterance = !safeId.equals(this.utteranceId);
            if (newUtterance) {
                this.utteranceId = safeId;
                this.lastFullText = "";
                this.lastVisibleGlyphs = -1;
                this.autoGestureCycle = 0;
                this.emphasisPulse = 0.45f;
            }

            String text = fullText != null ? fullText : "";
            if (providerMoodHint != null) {
                this.macroMood = new MoodResult(providerMoodHint, Mth.clamp(providerMoodIntensity <= 0f ? 0.8f : providerMoodIntensity, 0.2f, 1.0f));
                this.liveMood = this.macroMood;
            } else if (!text.equals(this.lastFullText) && !text.isBlank()) {
                this.lastFullText = text;
                this.macroMood = autoMoodEnabled ? DigitalHumanSpeechAnalyzer.analyzeMood(text) : MoodResult.NEUTRAL;
                this.liveMood = this.macroMood;
            }

            if (glyphs != lastVisibleGlyphs) {
                lastVisibleGlyphs = glyphs;
                targetVowel = DigitalHumanSpeechAnalyzer.vowelForGlyph(text, glyphs);
                if (!targetVowel.pause()) {
                    syllablePulse = 1.0f;
                } else {
                    syllablePulse *= 0.35f;
                }
                if (DigitalHumanSpeechAnalyzer.isEmphaticGlyph(text, glyphs)) {
                    emphasisPulse = 1.0f;
                }
                if (providerMoodHint == null && autoMoodEnabled && !text.isBlank()) {
                    this.liveMood = DigitalHumanSpeechAnalyzer.analyzeLiveMood(text, glyphs, this.macroMood);
                }
            } else {
                syllablePulse = Math.max(0.0f, syllablePulse - dt * 5.2f);
                if (syllablePulse < 0.08f && !targetVowel.pause()) {
                    syllablePulse = 0.28f + 0.18f * (0.5f + 0.5f * Mth.sin(lastUpdateMs * 0.0085f));
                }
            }
            emphasisPulse = Math.max(0.0f, emphasisPulse - dt * 2.8f);
        }

        private void updateGestures(float dt, ManagedModel managed, boolean suppressed,
                                    boolean speaking, boolean thinking, MoodResult activeMood) {
            ModelInstance instance = managed.modelInstance();
            if (!layerMaskPrepared) {
                layerMaskPrepared = true;
                for (String rootBone : UPPER_BODY_ROOTS) {
                    if (instance.setLayerBoneMask(GESTURE_LAYER, rootBone)) {
                        break;
                    }
                }
            }

            if (suppressed) {
                if (explicitGesturePlaying || autoGestureActive) {
                    instance.transitionAnim(0L, GESTURE_LAYER, DEFAULT_GESTURE_FADE_OUT_SEC);
                    explicitGesturePlaying = false;
                    autoGestureActive = false;
                    activeAutoGestureName = "";
                }
                return;
            }

            if (stopGestureRequested) {
                stopGestureRequested = false;
                instance.transitionAnim(0L, GESTURE_LAYER, stopGestureFadeSec);
                explicitGesturePlaying = false;
                autoGestureActive = false;
                activeAutoGestureName = "";
            }

            // Priority 1: Explicit script/JEV/command gesture
            if (explicitGesturePendingStart && !explicitGestureClip.isEmpty()) {
                explicitGesturePendingStart = false;
                long animHandle = managed.animationLibrary().animation(explicitGestureClip);
                if (animHandle != 0L) {
                    float effectiveWeight = Mth.clamp(explicitGestureWeight * gestureWeightCap, 0.0f, 1.0f);
                    instance.setLayerWeight(GESTURE_LAYER, effectiveWeight);
                    instance.setLayerLoop(GESTURE_LAYER, explicitGestureLoop);
                    instance.transitionAnim(animHandle, GESTURE_LAYER, explicitGestureFadeSec);
                    explicitGesturePlaying = true;
                    autoGestureActive = false;
                    activeAutoGestureName = "";
                } else {
                    explicitGestureClip = "";
                    explicitGesturePlaying = false;
                }
                return;
            }

            if (explicitGesturePlaying) {
                // Continuously honor live gestureWeightCap changes
                float effectiveWeight = Mth.clamp(explicitGestureWeight * gestureWeightCap, 0.0f, 1.0f);
                instance.setLayerWeight(GESTURE_LAYER, effectiveWeight);
                if (!explicitGestureLoop && !explicitGestureHasTtl && instance.isLayerAnimationFinished(GESTURE_LAYER)) {
                    instance.transitionAnim(0L, GESTURE_LAYER, DEFAULT_GESTURE_FADE_OUT_SEC);
                    explicitGesturePlaying = false;
                    explicitGestureClip = "";
                    explicitGestureOwner = "";
                }
                return;
            }

            // Priority 2: Automatic fallback speech gestures (can be disabled via setAutoGestureEnabled(false))
            if (!autoGestureEnabled || gestureWeightCap <= 0.01f) {
                if (autoGestureActive) {
                    instance.transitionAnim(0L, GESTURE_LAYER, DEFAULT_GESTURE_FADE_OUT_SEC);
                    autoGestureActive = false;
                    activeAutoGestureName = "";
                }
                return;
            }

            if (speaking || thinking) {
                boolean thinkingOnly = thinking && !speaking;
                float targetWeight = computeTargetGestureWeight(
                        thinkingOnly, smoothedVocalEnergy, vocalEmphasis, speechPauseSec, gestureWeightCap);
                float rate = targetWeight > autoGestureWeight ? 6.5f : 2.8f;
                autoGestureWeight += (targetWeight - autoGestureWeight) * Mth.clamp(dt * rate, 0.0f, 1.0f);
                instance.setLayerWeight(GESTURE_LAYER, autoGestureWeight);

                if (autoGestureActive && autoGestureIsThinking != thinkingOnly) {
                    autoGestureCycle++;
                    startNextAutoGesture(managed, thinkingOnly, activeMood, AUTO_GESTURE_CROSSFADE_SEC);
                } else if (autoGestureActive) {
                    autoGestureElapsed += dt;
                    float maxCycleSec = thinkingOnly ? 6.2f : 5.6f;
                    boolean phraseResumeSwitch = !thinkingOnly && autoGestureElapsed >= 2.2f && resumedFromPause;
                    boolean emphasisSwitch = !thinkingOnly && autoGestureElapsed >= 1.6f
                            && vocalEmphasis >= 0.75f && !"talk_emphatic".equals(activeAutoGestureName);
                    if (instance.isLayerAnimationFinished(GESTURE_LAYER)
                            || phraseResumeSwitch
                            || emphasisSwitch
                            || autoGestureElapsed >= maxCycleSec) {
                        autoGestureCycle++;
                        startNextAutoGesture(managed, thinkingOnly, activeMood, AUTO_GESTURE_CROSSFADE_SEC);
                    }
                } else {
                    autoGestureWeight = targetWeight;
                    startNextAutoGesture(managed, thinkingOnly, activeMood, DEFAULT_GESTURE_FADE_IN_SEC);
                }
            } else if (autoGestureActive) {
                instance.transitionAnim(0L, GESTURE_LAYER, DEFAULT_GESTURE_FADE_OUT_SEC);
                autoGestureActive = false;
                autoGestureIsThinking = false;
                activeAutoGestureName = "";
                autoGestureElapsed = 0.0f;
                autoGestureWeight = 0.0f;
            }
        }

        private void startNextAutoGesture(ManagedModel managed, boolean thinkingOnly,
                                          MoodResult activeMood, float fadeSec) {
            long animHandle = resolveAutoGestureAnimation(managed, thinkingOnly, activeMood);
            if (animHandle == 0L) {
                autoGestureActive = false;
                return;
            }
            ModelInstance instance = managed.modelInstance();
            instance.setLayerWeight(GESTURE_LAYER, autoGestureWeight > 0.01f ? autoGestureWeight : gestureWeightCap);
            instance.setLayerLoop(GESTURE_LAYER, false);
            instance.transitionAnim(animHandle, GESTURE_LAYER, fadeSec);
            autoGestureActive = true;
            autoGestureIsThinking = thinkingOnly;
            autoGestureElapsed = 0.0f;
        }

        private long resolveAutoGestureAnimation(ManagedModel managed, boolean thinkingOnly, MoodResult activeMood) {
            var library = managed.animationLibrary();
            int seed = utteranceId.isEmpty() ? entityId.hashCode() : utteranceId.hashCode();
            String chosen = selectAutoGestureClip(
                    thinkingOnly,
                    activeMood,
                    vocalEmphasis,
                    seed,
                    autoGestureCycle,
                    activeAutoGestureName,
                    name -> library.animationIfPresent(name) != 0L);
            if (chosen == null) {
                return 0L;
            }
            long handle = library.animationIfPresent(chosen);
            if (handle != 0L) {
                activeAutoGestureName = chosen;
            }
            return handle;
        }

        private Map<String, Float> buildRawMorphMap() {
            rawMorphFrame.clear();
            for (Map.Entry<String, RawMorphLease> entry : rawMorphLeases.entrySet()) {
                rawMorphFrame.put(entry.getKey(), entry.getValue().weight);
            }
            return rawMorphFrame;
        }

        synchronized String toStatusJson() {
            String moodStr = explicitMood != null ? explicitMood.id() : liveMood.mood().id();
            String activeGesture = explicitGesturePlaying ? explicitGestureClip : activeAutoGestureName;
            return "{\"tracked\":true"
                    + ",\"mood\":\"" + escapeJson(moodStr) + "\""
                    + ",\"explicitMood\":" + (explicitMood != null)
                    + ",\"autoMood\":" + autoMoodEnabled
                    + ",\"autoGesture\":" + autoGestureEnabled
                    + ",\"gestureWeightCap\":" + gestureWeightCap
                    + ",\"expressionScale\":" + expressionScale
                    + ",\"activeGesture\":\"" + escapeJson(activeGesture) + "\""
                    + ",\"rawMorphCount\":" + rawMorphLeases.size()
                    + "}";
        }

        private static String escapeJson(String s) {
            if (s == null) return "";
            return s.replace("\\", "\\\\").replace("\"", "\\\"");
        }
    }
}
