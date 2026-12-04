package com.shiroha.mmdskin.digitalhuman;

import com.shiroha.mmdskin.bridge.runtime.NativeMorphPort;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanArkitMapper.MappedFrame;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanMorphResolver.ResolvedMorphs;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanSpeechAnalyzer.MoodResult;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanSpeechAnalyzer.VowelTarget;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Pure-math facial expression, lip-sync, and head/gaze micro-motion solver calibrated
 * for stylized anime MMD / VRM-PMX models viewed at Minecraft distances (2-8 blocks).
 *
 * Key properties:
 * - Second-order critically/under-damped spring dynamics (fast open, smooth settle, no robotic ramps).
 * - HAST-SEC-inspired anatomical arbitration (mouth-vs-emotion budget, per-side brow simplex, eyelid simplex).
 * - Independent L/R asymmetric brows & eyes when the model provides split morphs; automatic symmetric fold otherwise.
 * - Direct raw morph override layer with smooth spring blending for model-specific morphs ("星目", "ハイライト消し", etc.).
 */
public final class DigitalHumanFaceSolver {

    public enum Phase {
        IDLE,
        THINKING,
        SPEAKING,
        AFTERGLOW
    }

    public record FrameInput(
            Phase phase,
            MoodResult mood,
            boolean explicitMoodActive,
            VowelTarget vowel,
            boolean explicitVisemeActive,
            float syllablePulse,
            float emphasisPulse,
            float afterglowFactor,
            float proximityWarmth,
            boolean hurt,
            boolean sleeping,
            boolean dead,
            int entitySeed,
            float expressionScale,
            float explicitWinkL,
            float explicitWinkR,
            float extraHeadPitchRad,
            float extraHeadYawRad,
            float extraHeadRollRad,
            float extraEyePitchRad,
            float extraEyeYawRad,
            Map<String, Float> rawMorphTargets,
            MappedFrame arkitFrame,
            float ambientRain,
            float ambientNight,
            boolean ambientUsingItem,
            ContinuousChannels continuousChannels) {

        /** Backward-compatible constructor without continuous performance channels. */
        public FrameInput(
                Phase phase,
                MoodResult mood,
                boolean explicitMoodActive,
                VowelTarget vowel,
                boolean explicitVisemeActive,
                float syllablePulse,
                float emphasisPulse,
                float afterglowFactor,
                float proximityWarmth,
                boolean hurt,
                boolean sleeping,
                boolean dead,
                int entitySeed,
                float expressionScale,
                float explicitWinkL,
                float explicitWinkR,
                float extraHeadPitchRad,
                float extraHeadYawRad,
                float extraHeadRollRad,
                float extraEyePitchRad,
                float extraEyeYawRad,
                Map<String, Float> rawMorphTargets,
                MappedFrame arkitFrame,
                float ambientRain,
                float ambientNight,
                boolean ambientUsingItem) {
            this(phase, mood, explicitMoodActive, vowel, explicitVisemeActive, syllablePulse, emphasisPulse,
                    afterglowFactor, proximityWarmth, hurt, sleeping, dead, entitySeed, expressionScale,
                    explicitWinkL, explicitWinkR, extraHeadPitchRad, extraHeadYawRad, extraHeadRollRad,
                    extraEyePitchRad, extraEyeYawRad, rawMorphTargets, arkitFrame, ambientRain, ambientNight,
                    ambientUsingItem, null);
        }

        /** Backward-compatible constructor without ambient environment hints or continuous channels. */
        public FrameInput(
                Phase phase,
                MoodResult mood,
                boolean explicitMoodActive,
                VowelTarget vowel,
                boolean explicitVisemeActive,
                float syllablePulse,
                float emphasisPulse,
                float afterglowFactor,
                float proximityWarmth,
                boolean hurt,
                boolean sleeping,
                boolean dead,
                int entitySeed,
                float expressionScale,
                float explicitWinkL,
                float explicitWinkR,
                float extraHeadPitchRad,
                float extraHeadYawRad,
                float extraHeadRollRad,
                float extraEyePitchRad,
                float extraEyeYawRad,
                Map<String, Float> rawMorphTargets,
                MappedFrame arkitFrame) {
            this(phase, mood, explicitMoodActive, vowel, explicitVisemeActive, syllablePulse, emphasisPulse,
                    afterglowFactor, proximityWarmth, hurt, sleeping, dead, entitySeed, expressionScale,
                    explicitWinkL, explicitWinkR, extraHeadPitchRad, extraHeadYawRad, extraHeadRollRad,
                    extraEyePitchRad, extraEyeYawRad, rawMorphTargets, arkitFrame, 0.0f, 0.0f, false, null);
        }

        /** Backward-compatible constructor without ARKit stream frame. */
        public FrameInput(
                Phase phase,
                MoodResult mood,
                boolean explicitMoodActive,
                VowelTarget vowel,
                boolean explicitVisemeActive,
                float syllablePulse,
                float emphasisPulse,
                float afterglowFactor,
                float proximityWarmth,
                boolean hurt,
                boolean sleeping,
                boolean dead,
                int entitySeed,
                float expressionScale,
                float explicitWinkL,
                float explicitWinkR,
                float extraHeadPitchRad,
                float extraHeadYawRad,
                float extraHeadRollRad,
                float extraEyePitchRad,
                float extraEyeYawRad,
                Map<String, Float> rawMorphTargets) {
            this(phase, mood, explicitMoodActive, vowel, explicitVisemeActive, syllablePulse, emphasisPulse,
                    afterglowFactor, proximityWarmth, hurt, sleeping, dead, entitySeed, expressionScale,
                    explicitWinkL, explicitWinkR, extraHeadPitchRad, extraHeadYawRad, extraHeadRollRad,
                    extraEyePitchRad, extraEyeYawRad, rawMorphTargets, null);
        }

        /** Convenience constructor for unit tests or simple callers without explicit extras. */
        public FrameInput(
                Phase phase,
                MoodResult mood,
                VowelTarget vowel,
                float syllablePulse,
                float emphasisPulse,
                float afterglowFactor,
                float proximityWarmth,
                boolean hurt,
                boolean sleeping,
                boolean dead,
                int entitySeed) {
            this(phase, mood, false, vowel, false, syllablePulse, emphasisPulse,
                    afterglowFactor, proximityWarmth, hurt, sleeping, dead, entitySeed,
                    1.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, Map.of());
        }
    }

    /** Mutable semantic channels copied into entity-owned storage by the API controller. */
    public static final class ContinuousChannels {
        public boolean active;
        public boolean speaking;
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
    }

    public record PoseOffsets(
            float headPitchRad,
            float headYawRad,
            float headRollRad,
            float eyePitchRad,
            float eyeYawRad) {
        public static final PoseOffsets ZERO = new PoseOffsets(0f, 0f, 0f, 0f, 0f);
    }

    public static final class SpringChannel {
        private float value;
        private float velocity;

        public float step(float target, float omega, float zeta, float dt) {
            if (dt <= 0.0f) return value;
            float clampedDt = Math.min(dt, 0.05f);
            float f = 1.0f + 2.0f * clampedDt * zeta * omega;
            float oo = omega * omega;
            float hoo = clampedDt * oo;
            float hhoo = clampedDt * hoo;
            float detInv = 1.0f / (f + hhoo);
            float detX = f * value + clampedDt * velocity + hhoo * target;
            float detV = velocity + hoo * (target - value);
            value = detX * detInv;
            velocity = detV * detInv;
            if (Math.abs(value) < 1e-4f && Math.abs(target) < 1e-4f && Math.abs(velocity) < 1e-3f) {
                value = 0.0f;
                velocity = 0.0f;
            }
            return value;
        }

        public float value() {
            return value;
        }

        public void reset() {
            value = 0.0f;
            velocity = 0.0f;
        }
    }

    public static final class ResolvedWeights {
        public float vowelA, vowelI, vowelU, vowelE, vowelO;
        public float mouthSmile, mouthGrin, mouthCat, mouthFrown, mouthPout;
        public float mouthSmileL, mouthSmileR;
        public float browHappyL, browHappyR;
        public float browUpL, browUpR;
        public float browDownL, browDownR;
        public float browAngryL, browAngryR;
        public float browSadL, browSadR;
        public float eyeSmile, eyeGentleL, eyeGentleR;
        public float eyeHalfL, eyeHalfR;
        public float eyeSerious, eyeSurprise, eyeShy;
        public float eyeWinkL, eyeWinkR, pupilSmall;
        public float blush, pale, sweat;
    }

    // Spring constants: lively & snappy for anime stylization, zero jitter
    private static final float VOWEL_OMEGA_OPEN = 32.0f;
    private static final float VOWEL_OMEGA_CLOSE = 22.0f;
    private static final float VOWEL_ZETA = 0.84f;

    private static final float BROW_OMEGA = 14.5f;
    private static final float BROW_ZETA = 0.80f;

    private static final float EYE_OMEGA = 16.0f;
    private static final float EYE_ZETA = 0.84f;

    private static final float WINK_OMEGA = 26.0f;
    private static final float WINK_ZETA = 0.86f;

    private static final float MOUTH_EXPR_OMEGA = 13.0f;
    private static final float MOUTH_EXPR_ZETA = 0.86f;

    private static final float CHEEK_OMEGA = 5.2f;
    private static final float CHEEK_ZETA = 0.94f;

    private static final float RAW_MORPH_OMEGA = 16.0f;
    private static final float RAW_MORPH_ZETA = 0.86f;

    private static final float POSE_OMEGA = 8.5f;
    private static final float POSE_ZETA = 0.90f;

    // Springs: Vowels
    private final SpringChannel sVowelA = new SpringChannel();
    private final SpringChannel sVowelI = new SpringChannel();
    private final SpringChannel sVowelU = new SpringChannel();
    private final SpringChannel sVowelE = new SpringChannel();
    private final SpringChannel sVowelO = new SpringChannel();

    // Springs: Mouth expressions
    private final SpringChannel sMouthSmile = new SpringChannel();
    private final SpringChannel sMouthGrin = new SpringChannel();
    private final SpringChannel sMouthCat = new SpringChannel();
    private final SpringChannel sMouthFrown = new SpringChannel();
    private final SpringChannel sMouthPout = new SpringChannel();
    private final SpringChannel sMouthSmileL = new SpringChannel();
    private final SpringChannel sMouthSmileR = new SpringChannel();

    // Springs: Brows (L/R independent)
    private final SpringChannel sBrowHappyL = new SpringChannel();
    private final SpringChannel sBrowHappyR = new SpringChannel();
    private final SpringChannel sBrowUpL = new SpringChannel();
    private final SpringChannel sBrowUpR = new SpringChannel();
    private final SpringChannel sBrowDownL = new SpringChannel();
    private final SpringChannel sBrowDownR = new SpringChannel();
    private final SpringChannel sBrowAngryL = new SpringChannel();
    private final SpringChannel sBrowAngryR = new SpringChannel();
    private final SpringChannel sBrowSadL = new SpringChannel();
    private final SpringChannel sBrowSadR = new SpringChannel();

    // Springs: Eyes
    private final SpringChannel sEyeSmile = new SpringChannel();
    private final SpringChannel sEyeGentleL = new SpringChannel();
    private final SpringChannel sEyeGentleR = new SpringChannel();
    private final SpringChannel sEyeHalfL = new SpringChannel();
    private final SpringChannel sEyeHalfR = new SpringChannel();
    private final SpringChannel sEyeSerious = new SpringChannel();
    private final SpringChannel sEyeSurprise = new SpringChannel();
    private final SpringChannel sEyeShy = new SpringChannel();
    private final SpringChannel sEyeWinkL = new SpringChannel();
    private final SpringChannel sEyeWinkR = new SpringChannel();
    private final SpringChannel sPupilSmall = new SpringChannel();

    // Springs: Cheek & atmosphere
    private final SpringChannel sBlush = new SpringChannel();
    private final SpringChannel sPale = new SpringChannel();
    private final SpringChannel sSweat = new SpringChannel();

    // Springs: Head & eye micro-pose
    private final SpringChannel sHeadPitch = new SpringChannel();
    private final SpringChannel sHeadYaw = new SpringChannel();
    private final SpringChannel sHeadRoll = new SpringChannel();
    private final SpringChannel sEyePitch = new SpringChannel();
    private final SpringChannel sEyeYaw = new SpringChannel();

    // Springs: Raw custom morph overrides (keyed by morph name)
    private final Map<String, SpringChannel> rawMorphSprings = new HashMap<>();

    private final ResolvedWeights targets = new ResolvedWeights();
    private final ResolvedWeights output = new ResolvedWeights();
    private final Set<Integer> touchedMorphs = new HashSet<>();
    private final Set<Integer> writtenMorphs = new HashSet<>();
    private final float[] poseBias = new float[5];

    private float lifeClock;
    private float glanceTimer = 2.0f;
    private float glanceDuration;
    private float glanceYaw;
    private float glancePitch;
    private float idleWanderTimer = 2.4f;
    private float idleWanderDuration;
    private float idleWanderYaw;
    private float idleWanderPitch;
    private float winkTimer = 3.2f;
    private float winkDuration;
    private boolean winkRight;

    private PoseOffsets poseOffsets = PoseOffsets.ZERO;

    public ResolvedWeights step(float dt, FrameInput in) {
        lifeClock += dt;
        clearTargets();

        float scale = clamp(in.expressionScale(), 0.0f, 2.0f);
        if (in.dead()) {
            stepAllSprings(dt, 0f, 0f, 0f, 0f, 0f, Map.of());
            return output;
        }
        if (in.sleeping()) {
            targets.eyeGentleL = 0.35f * scale;
            targets.eyeGentleR = 0.35f * scale;
            targets.browHappyL = 0.25f * scale;
            targets.browHappyR = 0.25f * scale;
            stepAllSprings(dt, 0.08f, 0f, 0f, 0f, 0f, in.rawMorphTargets());
            return output;
        }

        MoodResult moodRes = in.mood() != null ? in.mood() : MoodResult.NEUTRAL;
        DigitalHumanMood mood = moodRes.mood();
        float intensity = clamp(moodRes.intensity(), 0.30f, 1.0f);

        // 1. Speech lip-sync vowels (ARKit/NeuroSync > explicit viseme > text-driven vowel target)
        if (in.arkitFrame() != null) {
            MappedFrame af = in.arkitFrame();
            targets.vowelA = clamp01(af.vowelA() * scale);
            targets.vowelI = clamp01(af.vowelI() * scale);
            targets.vowelU = clamp01(af.vowelU() * scale);
            targets.vowelE = clamp01(af.vowelE() * scale);
            targets.vowelO = clamp01(af.vowelO() * scale);
        } else if (in.explicitVisemeActive() && in.vowel() != null) {
            VowelTarget v = in.vowel();
            targets.vowelA = clamp01(v.a());
            targets.vowelI = clamp01(v.i());
            targets.vowelU = clamp01(v.u());
            targets.vowelE = clamp01(v.e());
            targets.vowelO = clamp01(v.o());
        } else if (in.phase() == Phase.SPEAKING && in.vowel() != null && !in.vowel().pause()) {
            float amp = 0.42f + 0.54f * clamp01(in.syllablePulse());
            VowelTarget v = in.vowel();
            targets.vowelA = v.a() * amp;
            targets.vowelI = v.i() * amp;
            targets.vowelU = v.u() * amp;
            targets.vowelE = v.e() * amp;
            targets.vowelO = v.o() * amp;
        }

        // 2. Determine expression gain based on phase + explicit mood ownership
        float exprGain;
        if (in.explicitMoodActive()) {
            // Script/JEV explicitly commanded a mood -> full vivid readability even when IDLE!
            exprGain = (0.85f + 0.15f * intensity) * scale;
        } else {
            exprGain = switch (in.phase()) {
                case SPEAKING -> (0.72f + 0.28f * intensity) * scale;
                case THINKING -> 0.82f * scale;
                case AFTERGLOW -> (0.65f * clamp01(in.afterglowFactor())) * scale;
                case IDLE -> 0.0f;
            };
        }

        float tiltSign = ((in.entitySeed() & 1) == 0) ? 1.0f : -1.0f;

        // 3. Populate vivid anime-calibrated mood channels
        ContinuousChannels continuous = in.continuousChannels();
        boolean realtimeMood = continuous != null && continuous.active && !in.explicitMoodActive();
        boolean continuousOwnsMood = realtimeMood && continuous.moodIntensity > 0.001f;
        if (in.phase() == Phase.THINKING && !in.explicitMoodActive()) {
            targets.browSadL = 0.48f * exprGain;
            targets.browUpR = 0.56f * exprGain;
            targets.eyeHalfL = 0.48f * exprGain;
            targets.eyeHalfR = 0.48f * exprGain;
            targets.mouthPout = 0.42f * exprGain;
        } else if (!continuousOwnsMood && exprGain > 0.01f) {
            float effectiveGain = (in.arkitFrame() != null && !in.explicitMoodActive() && mood == DigitalHumanMood.NEUTRAL)
                    ? exprGain * 0.35f : exprGain;
            applyMoodTargets(mood, effectiveGain, in.phase() == Phase.SPEAKING, tiltSign, dt, in.entitySeed(),
                    !realtimeMood);
            if (realtimeMood) {
                targets.mouthSmile = targets.mouthSmileL = targets.mouthSmileR = 0f;
                targets.mouthGrin = targets.mouthCat = targets.mouthFrown = targets.mouthPout = 0f;
            }
        }

        // 4. Conversational brow & eye emphasis synced with speaking syllables (skipped when ARKit drives brows)
        if (in.phase() == Phase.SPEAKING && in.arkitFrame() == null) {
            float beat = clamp01(in.syllablePulse());
            float emph = clamp01(in.emphasisPulse());
            float browLift = (0.14f * beat + 0.36f * emph) * scale;
            if (mood == DigitalHumanMood.ANGRY || mood == DigitalHumanMood.SKEPTICAL) {
                targets.browAngryL += browLift * 0.65f;
                targets.browAngryR += browLift * 0.65f;
            } else if (mood == DigitalHumanMood.SAD || mood == DigitalHumanMood.SHY) {
                targets.browSadL += browLift * 0.65f;
                targets.browSadR += browLift * 0.65f;
            } else {
                targets.browUpL += browLift;
                targets.browUpR += browLift * 0.88f;
            }
            if (emph > 0.35f && mood != DigitalHumanMood.ANGRY && mood != DigitalHumanMood.SAD) {
                targets.eyeSurprise += 0.28f * emph * scale;
            }
        }

        // 5. Ambient living presence when idle & no explicit override active
        if (in.phase() == Phase.IDLE && !in.explicitMoodActive()) {
            float prox = clamp01(in.proximityWarmth());
            if (prox > 0.01f) {
                float warm = prox * scale;
                targets.browHappyL += 0.32f * warm;
                targets.browHappyR += 0.32f * warm;
                targets.eyeGentleL += 0.24f * warm;
                targets.eyeGentleR += 0.24f * warm;
                targets.mouthSmile += 0.26f * warm;
            }
            if (in.arkitFrame() == null) {
                float rain = clamp01(in.ambientRain());
                if (rain > 0.05f) {
                    float r = rain * scale;
                    targets.browSadL += 0.18f * r;
                    targets.browSadR += 0.18f * r;
                    targets.eyeHalfL += 0.14f * r;
                    targets.eyeHalfR += 0.14f * r;
                }
                float sleepy = clamp01(in.ambientNight()) * (1.0f - 0.75f * prox);
                if (sleepy > 0.05f) {
                    float sl = sleepy * scale;
                    targets.eyeHalfL += 0.18f * sl;
                    targets.eyeHalfR += 0.18f * sl;
                }
                if (in.ambientUsingItem()) {
                    targets.eyeGentleL += 0.30f * scale;
                    targets.eyeGentleR += 0.30f * scale;
                    targets.mouthSmile += 0.24f * scale;
                }
            }
        }

        // 6. Acute hurt grimace overlay
        if (in.hurt()) {
            targets.browSadL = Math.max(targets.browSadL, 0.85f);
            targets.browSadR = Math.max(targets.browSadR, 0.85f);
            targets.eyeShy = Math.max(targets.eyeShy, 0.78f);
            targets.mouthFrown = Math.max(targets.mouthFrown, 0.65f);
            targets.sweat = Math.max(targets.sweat, 0.75f);
        }

        // 7. Explicit wink overlay (from API/script/command)
        if (in.explicitWinkL() > 0.01f) {
            targets.eyeWinkL = Math.max(targets.eyeWinkL, clamp01(in.explicitWinkL()));
        }
        if (in.explicitWinkR() > 0.01f) {
            targets.eyeWinkR = Math.max(targets.eyeWinkR, clamp01(in.explicitWinkR()));
        }

        // 7b. External ARKit 52 / NeuroSync 68 blendshape stream overlay (vowels already authored in step 1)
        if (in.arkitFrame() != null) {
            MappedFrame af = in.arkitFrame();
            targets.mouthSmileL = Math.max(targets.mouthSmileL, af.mouthSmileL() * scale);
            targets.mouthSmileR = Math.max(targets.mouthSmileR, af.mouthSmileR() * scale);
            targets.mouthSmile = Math.max(targets.mouthSmile, 0.5f * (af.mouthSmileL() + af.mouthSmileR()) * scale);
            targets.mouthFrown = Math.max(targets.mouthFrown, af.mouthFrown() * scale);
            targets.mouthPout = Math.max(targets.mouthPout, af.mouthPout() * scale);
            targets.browUpL = Math.max(targets.browUpL, af.browUpL() * scale);
            targets.browUpR = Math.max(targets.browUpR, af.browUpR() * scale);
            targets.browDownL = Math.max(targets.browDownL, af.browDownL() * scale);
            targets.browDownR = Math.max(targets.browDownR, af.browDownR() * scale);
            targets.browSadL = Math.max(targets.browSadL, af.browSadL() * scale);
            targets.browSadR = Math.max(targets.browSadR, af.browSadR() * scale);
            targets.eyeSmile = Math.max(targets.eyeSmile, af.eyeSmile() * scale);
            targets.eyeSurprise = Math.max(targets.eyeSurprise, af.eyeSurprise() * scale);
            targets.eyeWinkL = Math.max(targets.eyeWinkL, af.eyeWinkL());
            targets.eyeWinkR = Math.max(targets.eyeWinkR, af.eyeWinkR());
            targets.eyeHalfL = Math.max(targets.eyeHalfL, af.eyeHalfL() * scale);
            targets.eyeHalfR = Math.max(targets.eyeHalfR, af.eyeHalfR() * scale);
            targets.blush = Math.max(targets.blush, af.blushBoost() * scale);
        }

        if (continuous != null && continuous.active && continuous.speaking && in.arkitFrame() == null) {
            targets.vowelA = Math.max(targets.vowelA, clamp01(continuous.vowelA) * scale);
            targets.vowelI = Math.max(targets.vowelI, clamp01(continuous.vowelI) * scale);
            targets.vowelU = Math.max(targets.vowelU, clamp01(continuous.vowelU) * scale);
            targets.vowelE = Math.max(targets.vowelE, clamp01(continuous.vowelE) * scale);
            targets.vowelO = Math.max(targets.vowelO, clamp01(continuous.vowelO) * scale);
        }
        if (continuous != null && continuous.active && !in.explicitMoodActive()) {
            targets.mouthSmileL = Math.max(targets.mouthSmileL, clamp01(continuous.mouthSmileL) * scale);
            targets.mouthSmileR = Math.max(targets.mouthSmileR, clamp01(continuous.mouthSmileR) * scale);
            targets.mouthGrin = Math.max(targets.mouthGrin, clamp01(continuous.mouthGrin) * scale);
            targets.mouthCat = Math.max(targets.mouthCat, clamp01(continuous.mouthCat) * scale);
            targets.mouthFrown = Math.max(targets.mouthFrown, clamp01(continuous.mouthFrown) * scale);
            targets.mouthPout = Math.max(targets.mouthPout, clamp01(continuous.mouthPout) * scale);
            targets.browHappyL = Math.max(targets.browHappyL, clamp01(continuous.browHappyL) * scale);
            targets.browHappyR = Math.max(targets.browHappyR, clamp01(continuous.browHappyR) * scale);
            targets.browUpL = Math.max(targets.browUpL, clamp01(continuous.browUpL) * scale);
            targets.browUpR = Math.max(targets.browUpR, clamp01(continuous.browUpR) * scale);
            targets.browDownL = Math.max(targets.browDownL, clamp01(continuous.browDownL) * scale);
            targets.browDownR = Math.max(targets.browDownR, clamp01(continuous.browDownR) * scale);
            targets.browAngryL = Math.max(targets.browAngryL, clamp01(continuous.browAngryL) * scale);
            targets.browAngryR = Math.max(targets.browAngryR, clamp01(continuous.browAngryR) * scale);
            targets.browSadL = Math.max(targets.browSadL, clamp01(continuous.browSadL) * scale);
            targets.browSadR = Math.max(targets.browSadR, clamp01(continuous.browSadR) * scale);
            targets.eyeSmile = Math.max(targets.eyeSmile, clamp01(continuous.eyeSmile) * scale);
            targets.eyeGentleL = Math.max(targets.eyeGentleL, clamp01(continuous.eyeGentleL) * scale);
            targets.eyeGentleR = Math.max(targets.eyeGentleR, clamp01(continuous.eyeGentleR) * scale);
            targets.eyeHalfL = Math.max(targets.eyeHalfL, clamp01(continuous.eyeHalfL) * scale);
            targets.eyeHalfR = Math.max(targets.eyeHalfR, clamp01(continuous.eyeHalfR) * scale);
            targets.eyeSerious = Math.max(targets.eyeSerious, clamp01(continuous.eyeSerious) * scale);
            targets.eyeSurprise = Math.max(targets.eyeSurprise, clamp01(continuous.eyeSurprise) * scale);
            targets.eyeShy = Math.max(targets.eyeShy, clamp01(continuous.eyeShy) * scale);
            targets.eyeWinkL = Math.max(targets.eyeWinkL, clamp01(continuous.eyeWinkL) * scale);
            targets.eyeWinkR = Math.max(targets.eyeWinkR, clamp01(continuous.eyeWinkR) * scale);
            targets.pupilSmall = Math.max(targets.pupilSmall, clamp01(continuous.pupilSmall) * scale);
            targets.blush = Math.max(targets.blush, clamp01(continuous.blush) * scale);
            targets.pale = Math.max(targets.pale, clamp01(continuous.pale) * scale);
            targets.sweat = Math.max(targets.sweat, clamp01(continuous.sweat) * scale);
        }

        if (continuous != null && continuous.active && continuous.speaking && continuous.moodIntensity > 0.001f
                && continuous.vocalEnergy > 0.01f) {
            float vocalAccent = clamp01(continuous.vocalEnergy) * scale;
            if (in.arkitFrame() == null) {
                targets.browUpL = Math.max(targets.browUpL, vocalAccent * 0.10f);
                targets.browUpR = Math.max(targets.browUpR, vocalAccent * 0.085f);
            }
            targets.eyeSurprise = Math.max(targets.eyeSurprise, vocalAccent * 0.08f);
        }

        // 8. HAST-SEC Anatomical Arbitration (prevents clipping/distortion while keeping anime readability)
        arbitrate(targets);

        // 9. Head & eye micro-pose synthesis + explicit pose/gaze offsets
        float targetHeadPitch = in.extraHeadPitchRad();
        float targetHeadYaw = in.extraHeadYawRad();
        float targetHeadRoll = in.extraHeadRollRad();
        float targetEyePitch = in.extraEyePitchRad();
        float targetEyeYaw = in.extraEyeYawRad();

        if (continuous != null && continuous.active && !in.explicitMoodActive()) {
            targetHeadPitch += (float) Math.toRadians(clamp(continuous.headPitchDeg * scale, -18f, 18f));
            targetHeadYaw += (float) Math.toRadians(clamp(continuous.headYawDeg * scale, -24f, 24f));
            targetHeadRoll += (float) Math.toRadians(clamp(continuous.headRollDeg * scale, -16f, 16f));
            targetEyeYaw += (float) Math.toRadians(clamp(continuous.eyeYawDeg * scale, -22f, 22f));
            targetEyePitch += (float) Math.toRadians(clamp(continuous.eyePitchDeg * scale, -16f, 16f));
        }

        if (in.phase() == Phase.THINKING) {
            targetHeadPitch += -0.095f + 0.016f * (float) Math.sin(lifeClock * 1.4f);
            targetHeadRoll += tiltSign * (0.145f + 0.022f * (float) Math.sin(lifeClock * 1.0f));
            targetHeadYaw += tiltSign * 0.065f;
            targetEyeYaw += tiltSign * 0.070f;
            targetEyePitch += -0.055f;
        } else if (in.phase() == Phase.SPEAKING) {
            float cadence = 0.40f + 0.60f * clamp01(in.syllablePulse());
            float emph = clamp01(in.emphasisPulse());
            targetHeadPitch += (0.046f * (float) Math.sin(lifeClock * 4.2f) * cadence) + 0.048f * emph;
            targetHeadYaw += 0.040f * (float) Math.sin(lifeClock * 2.1f) * cadence;
            targetHeadRoll += 0.052f * (float) Math.sin(lifeClock * 1.65f + tiltSign);
            if (!continuousOwnsMood)
                computeMoodPoseBias(mood, intensity, tiltSign, dt, in.entitySeed(), true, poseBias);
            else java.util.Arrays.fill(poseBias, 0f);
            float[] bias = poseBias;
            targetHeadPitch += bias[0];
            targetHeadYaw += bias[1];
            targetHeadRoll += bias[2];
            targetEyePitch += bias[3];
            targetEyeYaw += bias[4];
        } else if (!continuousOwnsMood && in.explicitMoodActive()) {
            computeMoodPoseBias(mood, intensity, tiltSign, dt, in.entitySeed(), false, poseBias);
            float[] bias = poseBias;
            targetHeadPitch += bias[0];
            targetHeadYaw += bias[1];
            targetHeadRoll += bias[2];
            targetEyePitch += bias[3];
            targetEyeYaw += bias[4];
        } else if (in.phase() == Phase.AFTERGLOW) {
            float ag = clamp01(in.afterglowFactor());
            targetHeadRoll += tiltSign * 0.045f * ag;
            targetHeadPitch += 0.024f * ag * (float) Math.sin(lifeClock * 2.0f);
        } else if (in.phase() == Phase.IDLE) {
            float seedPhase = (in.entitySeed() & 0xFF) * 0.0245f;
            float prox = clamp01(in.proximityWarmth());
            // Gentle breathing / poise micro-sway so standing NPCs never look frozen
            targetHeadPitch += 0.016f * (float) Math.sin(lifeClock * 1.15f + seedPhase);
            targetHeadRoll += 0.022f * (float) Math.sin(lifeClock * 0.62f + seedPhase * 1.7f);

            // Occasional natural idle gaze wander (attenuated when player is close so NPC stays attentive)
            updateIdleWander(dt, in.entitySeed(), tiltSign);
            if (idleWanderDuration > 0.0f) {
                float atten = 1.0f - 0.65f * prox;
                targetEyeYaw += idleWanderYaw * atten;
                targetEyePitch += idleWanderPitch * atten;
                targetHeadYaw += idleWanderYaw * 0.35f * atten;
                targetHeadRoll += idleWanderYaw * 0.22f * atten;
            }

            float rain = clamp01(in.ambientRain());
            if (rain > 0.05f) {
                targetHeadPitch -= 0.028f * rain;
                targetEyePitch -= 0.032f * rain;
            }
            float sleepy = clamp01(in.ambientNight()) * (1.0f - 0.75f * prox);
            if (sleepy > 0.05f) {
                targetHeadPitch += 0.026f * sleepy;
            }
            if (in.ambientUsingItem()) {
                targetHeadPitch += 0.028f * (float) Math.sin(lifeClock * 5.0f);
            }
        }

        stepAllSprings(dt, targetHeadPitch, targetHeadYaw, targetHeadRoll, targetEyePitch, targetEyeYaw, in.rawMorphTargets());
        return output;
    }

    private void applyMoodTargets(DigitalHumanMood mood, float gain, boolean speaking, float tiltSign, float dt,
                                  int seed, boolean mouthEnabled) {
        switch (mood) {
            case HAPPY -> {
                targets.browHappyL = 0.74f * gain;
                targets.browHappyR = 0.74f * gain;
                if (speaking) {
                    targets.eyeSmile = 0.58f * gain;
                    targets.eyeGentleL = 0.30f * gain;
                    targets.eyeGentleR = 0.30f * gain;
                    targets.mouthSmile = 0.62f * gain;
                } else {
                    targets.eyeSmile = 0.72f * gain;
                    targets.mouthSmile = 0.74f * gain;
                }
                targets.blush = 0.35f * gain;
            }
            case EXCITED -> {
                targets.browUpL = 0.62f * gain;
                targets.browUpR = 0.62f * gain;
                targets.browHappyL = 0.42f * gain;
                targets.browHappyR = 0.42f * gain;
                targets.eyeSmile = 0.78f * gain;
                targets.mouthGrin = 0.80f * gain;
                targets.mouthSmile = 0.45f * gain;
                targets.blush = 0.52f * gain;
            }
            case PLAYFUL -> {
                if (tiltSign > 0) {
                    targets.browHappyL = 0.76f * gain;
                    targets.browUpR = 0.60f * gain;
                    targets.mouthSmileL = 0.78f * gain;
                    targets.mouthSmileR = 0.30f * gain;
                } else {
                    targets.browUpL = 0.60f * gain;
                    targets.browHappyR = 0.76f * gain;
                    targets.mouthSmileL = 0.30f * gain;
                    targets.mouthSmileR = 0.78f * gain;
                }
                targets.eyeSmile = 0.48f * gain;
                targets.mouthCat = 0.78f * gain;
                targets.mouthSmile = 0.52f * gain;
                targets.blush = 0.30f * gain;
                updatePlayfulWink(dt, seed, gain);
            }
            case SHY -> {
                targets.browSadL = 0.64f * gain;
                targets.browSadR = 0.64f * gain;
                targets.eyeShy = 0.68f * gain;
                targets.eyeGentleL = 0.25f * gain;
                targets.eyeGentleR = 0.25f * gain;
                targets.mouthSmile = 0.38f * gain;
                targets.mouthPout = 0.30f * gain;
                targets.blush = 0.88f * gain;
            }
            case CURIOUS -> {
                if (tiltSign > 0) {
                    targets.browUpL = 0.78f * gain;
                    targets.browHappyR = 0.36f * gain;
                } else {
                    targets.browHappyL = 0.36f * gain;
                    targets.browUpR = 0.78f * gain;
                }
                targets.eyeSurprise = 0.42f * gain;
                targets.mouthSmile = 0.34f * gain;
            }
            case THINKING -> {
                targets.browSadL = 0.50f * gain;
                targets.browUpR = 0.56f * gain;
                targets.eyeHalfL = 0.52f * gain;
                targets.eyeHalfR = 0.52f * gain;
                targets.mouthPout = 0.44f * gain;
            }
            case SKEPTICAL -> {
                targets.eyeHalfL = 0.78f * gain;
                targets.eyeHalfR = 0.78f * gain;
                if (tiltSign > 0) {
                    targets.browAngryL = 0.66f * gain;
                    targets.browUpR = 0.48f * gain;
                } else {
                    targets.browUpL = 0.48f * gain;
                    targets.browAngryR = 0.66f * gain;
                }
                targets.mouthFrown = 0.52f * gain;
                targets.mouthPout = 0.28f * gain;
            }
            case SURPRISED -> {
                targets.browUpL = 0.90f * gain;
                targets.browUpR = 0.90f * gain;
                targets.eyeSurprise = 0.85f * gain;
                targets.pupilSmall = 0.60f * gain;
                if (!speaking && mouthEnabled) {
                    targets.vowelO = Math.max(targets.vowelO, 0.55f * gain);
                }
            }
            case ANGRY -> {
                targets.browAngryL = 0.90f * gain;
                targets.browAngryR = 0.90f * gain;
                targets.eyeSerious = 0.78f * gain;
                targets.mouthFrown = 0.72f * gain;
                targets.blush = 0.24f * gain;
            }
            case SAD -> {
                targets.browSadL = 0.88f * gain;
                targets.browSadR = 0.88f * gain;
                targets.eyeHalfL = 0.54f * gain;
                targets.eyeHalfR = 0.54f * gain;
                targets.mouthFrown = 0.68f * gain;
                targets.pale = 0.42f * gain;
            }
            case RELIEVED -> {
                targets.browHappyL = 0.72f * gain;
                targets.browHappyR = 0.72f * gain;
                targets.eyeGentleL = 0.74f * gain;
                targets.eyeGentleR = 0.74f * gain;
                targets.mouthSmile = 0.62f * gain;
                targets.blush = 0.25f * gain;
            }
            case FLUSTERED -> {
                targets.browSadL = 0.76f * gain;
                targets.browSadR = 0.76f * gain;
                targets.eyeSurprise = 0.56f * gain;
                targets.pupilSmall = 0.50f * gain;
                targets.blush = 0.90f * gain;
                targets.sweat = 0.88f * gain;
                targets.mouthPout = 0.36f * gain;
            }
            case NEUTRAL -> {
                // Conversational lively baseline when speaking (no longer deadpan!)
                if (speaking) {
                    targets.browHappyL = 0.36f * gain;
                    targets.browHappyR = 0.36f * gain;
                    targets.eyeGentleL = 0.30f * gain;
                    targets.eyeGentleR = 0.30f * gain;
                    targets.mouthSmile = 0.32f * gain;
                }
            }
        }
    }

    private void computeMoodPoseBias(DigitalHumanMood mood, float intensity, float tiltSign, float dt,
                                     int seed, boolean speaking, float[] out) {
        float hp = 0f, hy = 0f, hr = 0f, ep = 0f, ey = 0f;
        switch (mood) {
            case CURIOUS -> {
                hr += tiltSign * 0.165f * intensity;
                hp -= 0.040f * intensity;
                if (speaking) updateGlance(dt, seed, 0.055f, -0.020f, 1.8f, 1.8f, tiltSign, true);
            }
            case SHY -> {
                hp += 0.075f * intensity;
                hr += tiltSign * 0.095f * intensity;
                hy += tiltSign * 0.075f * intensity;
                ey += tiltSign * 0.080f * intensity;
                ep += 0.045f * intensity;
            }
            case FLUSTERED -> {
                hr += 0.075f * (float) Math.sin(lifeClock * 5.2f) * intensity;
                hy += 0.060f * (float) Math.sin(lifeClock * 6.0f) * intensity;
                updateGlance(dt, seed, 0.080f, -0.020f, 0.8f, 0.8f, tiltSign, false);
            }
            case PLAYFUL -> {
                hr += tiltSign * 0.115f * intensity;
                hp -= 0.030f * intensity;
                if (speaking) updateGlance(dt, seed, 0.048f, -0.016f, 2.4f, 2.2f, tiltSign, false);
            }
            case ANGRY -> {
                hp += 0.055f * intensity;
                hy *= 0.5f;
            }
            case SAD -> {
                hp += 0.105f * intensity;
                hr += tiltSign * 0.055f * intensity;
                ep += 0.055f * intensity;
            }
            case SURPRISED -> {
                hp -= 0.068f * intensity;
            }
            case EXCITED -> {
                hp -= 0.045f * intensity;
                hr += 0.065f * (float) Math.sin(lifeClock * 3.4f) * intensity;
                if (speaking) updateGlance(dt, seed, 0.048f, -0.018f, 2.4f, 2.4f, tiltSign, false);
            }
            case SKEPTICAL -> {
                hr -= tiltSign * 0.085f * intensity;
                hy += tiltSign * 0.060f * intensity;
                ey -= tiltSign * 0.065f * intensity;
            }
            case THINKING -> {
                hp -= 0.085f * intensity;
                hr += tiltSign * 0.130f * intensity;
                ey += tiltSign * 0.070f * intensity;
                ep -= 0.050f * intensity;
            }
            case RELIEVED -> {
                hp += 0.040f * intensity;
                hr += tiltSign * 0.060f * intensity;
                if (speaking) updateGlance(dt, seed, 0.044f, -0.012f, 2.8f, 2.4f, tiltSign, false);
            }
            default -> {
                if (speaking) {
                    updateGlance(dt, seed, 0.048f, -0.016f, 2.2f, 2.4f, tiltSign, false);
                }
            }
        }
        if (glanceDuration > 0.0f) {
            ey += glanceYaw;
            ep += glancePitch;
            hy += glanceYaw * 0.28f;
        }
        out[0] = hp; out[1] = hy; out[2] = hr; out[3] = ep; out[4] = ey;
    }

    private void updatePlayfulWink(float dt, int seed, float gain) {
        if (winkDuration > 0.0f) {
            winkDuration = Math.max(0.0f, winkDuration - dt);
            if (winkRight) {
                targets.eyeWinkR = Math.max(targets.eyeWinkR, 0.92f * gain);
            } else {
                targets.eyeWinkL = Math.max(targets.eyeWinkL, 0.92f * gain);
            }
            return;
        }
        winkTimer -= dt;
        if (winkTimer <= 0.0f) {
            int hash = (seed * 31) ^ (int) (lifeClock * 13.0f);
            winkRight = (Math.floorMod(hash, 2) == 0);
            winkDuration = 0.42f;
            winkTimer = 3.2f + 2.4f * (Math.floorMod(hash >>> 4, 10) / 10.0f);
        }
    }

    /**
     * HAST-SEC anatomical arbitration: preserves vivid anime silhouettes while guaranteeing
     * morph channels never sum past mesh distortion limits.
     */
    static void arbitrate(ResolvedWeights w) {
        float vowelSum = w.vowelA + w.vowelI + w.vowelU + w.vowelE + w.vowelO;
        if (vowelSum > 1.15f) {
            float inv = 1.15f / vowelSum;
            w.vowelA *= inv;
            w.vowelI *= inv;
            w.vowelU *= inv;
            w.vowelE *= inv;
            w.vowelO *= inv;
        }

        // 1. Mouth-vs-emotion budget: keep vowels clear while letting smile/frown stay clearly visible!
        float speechOpen = Math.max(
                Math.max(w.vowelA, w.vowelO),
                Math.max(w.vowelE, Math.max(w.vowelI, w.vowelU)));
        float mouthExprAllowance = Math.max(0.32f, 1.0f - 0.62f * speechOpen);
        w.mouthSmile = clamp01(w.mouthSmile * mouthExprAllowance);
        w.mouthGrin = clamp01(w.mouthGrin * mouthExprAllowance);
        w.mouthCat = clamp01(w.mouthCat * mouthExprAllowance);
        w.mouthFrown = clamp01(w.mouthFrown * mouthExprAllowance);
        w.mouthPout = clamp01(w.mouthPout * mouthExprAllowance);
        w.mouthSmileL = clamp01(w.mouthSmileL * mouthExprAllowance);
        w.mouthSmileR = clamp01(w.mouthSmileR * mouthExprAllowance);

        // Mouth expression mutual budget
        float mouthExprSum = Math.max(w.mouthSmile, 0.5f * (w.mouthSmileL + w.mouthSmileR))
                + w.mouthGrin + w.mouthCat + w.mouthFrown + w.mouthPout;
        if (mouthExprSum > 1.05f) {
            float inv = 1.05f / mouthExprSum;
            w.mouthSmile *= inv;
            w.mouthSmileL *= inv;
            w.mouthSmileR *= inv;
            w.mouthGrin *= inv;
            w.mouthCat *= inv;
            w.mouthFrown *= inv;
            w.mouthPout *= inv;
        }

        // 2. Per-side brow simplex (sum <= 1.05)
        float sumL = w.browHappyL + w.browUpL + w.browDownL + w.browAngryL + w.browSadL;
        if (sumL > 1.05f) {
            float inv = 1.05f / sumL;
            w.browHappyL *= inv;
            w.browUpL *= inv;
            w.browDownL *= inv;
            w.browAngryL *= inv;
            w.browSadL *= inv;
        }
        float sumR = w.browHappyR + w.browUpR + w.browDownR + w.browAngryR + w.browSadR;
        if (sumR > 1.05f) {
            float inv = 1.05f / sumR;
            w.browHappyR *= inv;
            w.browUpR *= inv;
            w.browDownR *= inv;
            w.browAngryR *= inv;
            w.browSadR *= inv;
        }

        // 3. Eyelid closure simplex (sum <= 0.92; wink suppresses bilateral smile/gentle on the same eye)
        float winkMax = Math.max(w.eyeWinkL, w.eyeWinkR);
        if (winkMax > 0.20f) {
            float atten = Math.max(0.15f, 1.0f - 0.85f * winkMax);
            w.eyeSmile *= atten;
            w.eyeShy *= atten;
            if (w.eyeWinkL > 0.20f) {
                w.eyeGentleL *= atten;
                w.eyeHalfL *= atten;
            }
            if (w.eyeWinkR > 0.20f) {
                w.eyeGentleR *= atten;
                w.eyeHalfR *= atten;
            }
        }
        float eyeCloseL = w.eyeSmile + w.eyeGentleL + w.eyeHalfL + w.eyeShy;
        if (eyeCloseL > 0.92f) {
            float inv = 0.92f / eyeCloseL;
            w.eyeSmile *= inv;
            w.eyeGentleL *= inv;
            w.eyeHalfL *= inv;
            w.eyeShy *= inv;
        }
        float eyeCloseR = w.eyeSmile + w.eyeGentleR + w.eyeHalfR + w.eyeShy;
        if (eyeCloseR > 0.92f) {
            float inv = 0.92f / eyeCloseR;
            w.eyeSmile *= inv;
            w.eyeGentleR *= inv;
            w.eyeHalfR *= inv;
            w.eyeShy *= inv;
        }

        // 4. Surprise vs closed eyes
        if (w.eyeSurprise > 0.1f) {
            float closeAvg = 0.5f * (eyeCloseL + eyeCloseR);
            w.eyeSurprise = clamp01(w.eyeSurprise * Math.max(0.0f, 1.0f - closeAvg));
        }

        w.blush = clamp01(w.blush);
        w.pale = clamp01(w.pale);
        w.sweat = clamp01(w.sweat);
        w.eyeSerious = clamp01(w.eyeSerious);
        w.pupilSmall = clamp01(w.pupilSmall);
        w.eyeWinkL = clamp01(w.eyeWinkL);
        w.eyeWinkR = clamp01(w.eyeWinkR);
    }

    private void stepAllSprings(float dt, float hp, float hy, float hr, float ep, float ey,
                                Map<String, Float> rawTargets) {
        output.vowelA = stepVowel(sVowelA, targets.vowelA, dt);
        output.vowelI = stepVowel(sVowelI, targets.vowelI, dt);
        output.vowelU = stepVowel(sVowelU, targets.vowelU, dt);
        output.vowelE = stepVowel(sVowelE, targets.vowelE, dt);
        output.vowelO = stepVowel(sVowelO, targets.vowelO, dt);

        output.mouthSmile = clamp01(sMouthSmile.step(targets.mouthSmile, MOUTH_EXPR_OMEGA, MOUTH_EXPR_ZETA, dt));
        output.mouthGrin = clamp01(sMouthGrin.step(targets.mouthGrin, MOUTH_EXPR_OMEGA, MOUTH_EXPR_ZETA, dt));
        output.mouthCat = clamp01(sMouthCat.step(targets.mouthCat, MOUTH_EXPR_OMEGA, MOUTH_EXPR_ZETA, dt));
        output.mouthFrown = clamp01(sMouthFrown.step(targets.mouthFrown, MOUTH_EXPR_OMEGA, MOUTH_EXPR_ZETA, dt));
        output.mouthPout = clamp01(sMouthPout.step(targets.mouthPout, MOUTH_EXPR_OMEGA, MOUTH_EXPR_ZETA, dt));
        output.mouthSmileL = clamp01(sMouthSmileL.step(targets.mouthSmileL, MOUTH_EXPR_OMEGA, MOUTH_EXPR_ZETA, dt));
        output.mouthSmileR = clamp01(sMouthSmileR.step(targets.mouthSmileR, MOUTH_EXPR_OMEGA, MOUTH_EXPR_ZETA, dt));

        output.browHappyL = clamp01(sBrowHappyL.step(targets.browHappyL, BROW_OMEGA, BROW_ZETA, dt));
        output.browHappyR = clamp01(sBrowHappyR.step(targets.browHappyR, BROW_OMEGA, BROW_ZETA, dt));
        output.browUpL = clamp01(sBrowUpL.step(targets.browUpL, BROW_OMEGA, BROW_ZETA, dt));
        output.browUpR = clamp01(sBrowUpR.step(targets.browUpR, BROW_OMEGA, BROW_ZETA, dt));
        output.browDownL = clamp01(sBrowDownL.step(targets.browDownL, BROW_OMEGA, BROW_ZETA, dt));
        output.browDownR = clamp01(sBrowDownR.step(targets.browDownR, BROW_OMEGA, BROW_ZETA, dt));
        output.browAngryL = clamp01(sBrowAngryL.step(targets.browAngryL, BROW_OMEGA, BROW_ZETA, dt));
        output.browAngryR = clamp01(sBrowAngryR.step(targets.browAngryR, BROW_OMEGA, BROW_ZETA, dt));
        output.browSadL = clamp01(sBrowSadL.step(targets.browSadL, BROW_OMEGA, BROW_ZETA, dt));
        output.browSadR = clamp01(sBrowSadR.step(targets.browSadR, BROW_OMEGA, BROW_ZETA, dt));

        output.eyeSmile = clamp01(sEyeSmile.step(targets.eyeSmile, EYE_OMEGA, EYE_ZETA, dt));
        output.eyeGentleL = clamp01(sEyeGentleL.step(targets.eyeGentleL, EYE_OMEGA, EYE_ZETA, dt));
        output.eyeGentleR = clamp01(sEyeGentleR.step(targets.eyeGentleR, EYE_OMEGA, EYE_ZETA, dt));
        output.eyeHalfL = clamp01(sEyeHalfL.step(targets.eyeHalfL, EYE_OMEGA, EYE_ZETA, dt));
        output.eyeHalfR = clamp01(sEyeHalfR.step(targets.eyeHalfR, EYE_OMEGA, EYE_ZETA, dt));
        output.eyeSerious = clamp01(sEyeSerious.step(targets.eyeSerious, EYE_OMEGA, EYE_ZETA, dt));
        output.eyeSurprise = clamp01(sEyeSurprise.step(targets.eyeSurprise, EYE_OMEGA, EYE_ZETA, dt));
        output.eyeShy = clamp01(sEyeShy.step(targets.eyeShy, EYE_OMEGA, EYE_ZETA, dt));
        output.eyeWinkL = clamp01(sEyeWinkL.step(targets.eyeWinkL, WINK_OMEGA, WINK_ZETA, dt));
        output.eyeWinkR = clamp01(sEyeWinkR.step(targets.eyeWinkR, WINK_OMEGA, WINK_ZETA, dt));
        output.pupilSmall = clamp01(sPupilSmall.step(targets.pupilSmall, EYE_OMEGA, EYE_ZETA, dt));

        output.blush = clamp01(sBlush.step(targets.blush, CHEEK_OMEGA, CHEEK_ZETA, dt));
        output.pale = clamp01(sPale.step(targets.pale, CHEEK_OMEGA, CHEEK_ZETA, dt));
        output.sweat = clamp01(sSweat.step(targets.sweat, EYE_OMEGA, EYE_ZETA, dt));

        // Step raw custom morph springs
        if (rawTargets != null) {
            for (String key : rawTargets.keySet()) {
                rawMorphSprings.computeIfAbsent(key, k -> new SpringChannel());
            }
        }
        Iterator<Map.Entry<String, SpringChannel>> it = rawMorphSprings.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, SpringChannel> entry = it.next();
            float target = (rawTargets != null && rawTargets.containsKey(entry.getKey()))
                    ? clamp01(rawTargets.get(entry.getKey())) : 0.0f;
            float val = entry.getValue().step(target, RAW_MORPH_OMEGA, RAW_MORPH_ZETA, dt);
            if (target <= 0.001f && val <= 0.001f) {
                // Keep one final zero write inside applyToModel via touchedMorphs, then prune
                it.remove();
            }
        }

        float p = clamp(sHeadPitch.step(hp, POSE_OMEGA, POSE_ZETA, dt), -0.35f, 0.35f);
        float y = clamp(sHeadYaw.step(hy, POSE_OMEGA, POSE_ZETA, dt), -0.40f, 0.40f);
        float r = clamp(sHeadRoll.step(hr, POSE_OMEGA, POSE_ZETA, dt), -0.35f, 0.35f);
        float epOut = clamp(sEyePitch.step(ep, POSE_OMEGA * 1.4f, POSE_ZETA, dt), -0.25f, 0.25f);
        float eyOut = clamp(sEyeYaw.step(ey, POSE_OMEGA * 1.4f, POSE_ZETA, dt), -0.30f, 0.30f);
        poseOffsets = new PoseOffsets(p, y, r, epOut, eyOut);
    }

    private void clearTargets() {
        targets.vowelA = targets.vowelI = targets.vowelU = targets.vowelE = targets.vowelO = 0f;
        targets.mouthSmile = targets.mouthGrin = targets.mouthCat = targets.mouthFrown = targets.mouthPout = 0f;
        targets.mouthSmileL = targets.mouthSmileR = 0f;
        targets.browHappyL = targets.browHappyR = 0f;
        targets.browUpL = targets.browUpR = 0f;
        targets.browDownL = targets.browDownR = 0f;
        targets.browAngryL = targets.browAngryR = 0f;
        targets.browSadL = targets.browSadR = 0f;
        targets.eyeSmile = targets.eyeGentleL = targets.eyeGentleR = 0f;
        targets.eyeHalfL = targets.eyeHalfR = 0f;
        targets.eyeSerious = targets.eyeSurprise = targets.eyeShy = 0f;
        targets.eyeWinkL = targets.eyeWinkR = targets.pupilSmall = 0f;
        targets.blush = targets.pale = targets.sweat = 0f;
    }

    public PoseOffsets poseOffsets() {
        return poseOffsets;
    }

    public ResolvedWeights currentWeights() {
        return output;
    }

    public void applyToModel(NativeMorphPort port, long modelHandle, ResolvedMorphs m) {
        if (port == null || modelHandle == 0L || m == null) {
            return;
        }

        Set<Integer> writtenThisFrame = writtenMorphs;
        writtenThisFrame.clear();

        // 1. Vowels
        applySingle(port, modelHandle, m.vowelA(), output.vowelA, writtenThisFrame);
        applySingle(port, modelHandle, m.vowelI(), output.vowelI, writtenThisFrame);
        applySingle(port, modelHandle, m.vowelU(), output.vowelU, writtenThisFrame);
        applySingle(port, modelHandle, m.vowelE(), output.vowelE, writtenThisFrame);
        applySingle(port, modelHandle, m.vowelO(), output.vowelO, writtenThisFrame);

        // 2. Mouth expressions (split L/R smile if available, else symmetric)
        if (m.mouthSmileL() >= 0 && m.mouthSmileR() >= 0 && Math.abs(output.mouthSmileL - output.mouthSmileR) > 0.025f) {
            applySingle(port, modelHandle, m.mouthSmileL(), output.mouthSmileL, writtenThisFrame);
            applySingle(port, modelHandle, m.mouthSmileR(), output.mouthSmileR, writtenThisFrame);
            applySingle(port, modelHandle, m.mouthSmile(), 0.0f, writtenThisFrame);
        } else {
            float smileCombined = Math.max(output.mouthSmile, 0.5f * (output.mouthSmileL + output.mouthSmileR));
            applySingle(port, modelHandle, m.mouthSmile(), smileCombined, writtenThisFrame);
            if (m.mouthSmileL() >= 0) applySingle(port, modelHandle, m.mouthSmileL(), 0.0f, writtenThisFrame);
            if (m.mouthSmileR() >= 0) applySingle(port, modelHandle, m.mouthSmileR(), 0.0f, writtenThisFrame);
        }
        applySingle(port, modelHandle, m.mouthGrin(), output.mouthGrin, writtenThisFrame);
        applySingle(port, modelHandle, m.mouthCat(), output.mouthCat, writtenThisFrame);
        applySingle(port, modelHandle, m.mouthFrown(), output.mouthFrown, writtenThisFrame);
        applySingle(port, modelHandle, m.mouthPout(), output.mouthPout, writtenThisFrame);

        // 3. Eyebrows
        applySymmetricOrSplit(port, modelHandle, m.browHappy(), m.browHappyL(), m.browHappyR(), output.browHappyL, output.browHappyR, writtenThisFrame);
        applySymmetricOrSplit(port, modelHandle, m.browUp(), m.browUpL(), m.browUpR(), output.browUpL, output.browUpR, writtenThisFrame);
        applySymmetricOrSplit(port, modelHandle, m.browDown(), m.browDownL(), m.browDownR(), output.browDownL, output.browDownR, writtenThisFrame);
        applySymmetricOrSplit(port, modelHandle, m.browAngry(), m.browAngryL(), m.browAngryR(), output.browAngryL, output.browAngryR, writtenThisFrame);
        applySymmetricOrSplit(port, modelHandle, m.browSad(), m.browSadL(), m.browSadR(), output.browSadL, output.browSadR, writtenThisFrame);

        // 4. Eyes (vivid anime range up to 0.85; Rust auto-blink headroom avoids eyelid crush)
        float eyeSmileOut = Math.min(output.eyeSmile, 0.85f);
        applySingle(port, modelHandle, m.eyeSmile(), eyeSmileOut, writtenThisFrame);
        applySymmetricOrSplit(port, modelHandle, m.eyeGentle(), m.eyeGentleL(), m.eyeGentleR(), output.eyeGentleL, output.eyeGentleR, writtenThisFrame);
        applySymmetricOrSplit(port, modelHandle, m.eyeHalf(), m.eyeHalfL(), m.eyeHalfR(), output.eyeHalfL, output.eyeHalfR, writtenThisFrame);
        applySingle(port, modelHandle, m.eyeSerious(), output.eyeSerious, writtenThisFrame);
        applySingle(port, modelHandle, m.eyeSurprise(), output.eyeSurprise, writtenThisFrame);
        applySingle(port, modelHandle, m.eyeShy(), output.eyeShy, writtenThisFrame);
        applySingle(port, modelHandle, m.eyeWinkL(), output.eyeWinkL, writtenThisFrame);
        applySingle(port, modelHandle, m.eyeWinkR(), output.eyeWinkR, writtenThisFrame);
        applySingle(port, modelHandle, m.pupilSmall(), output.pupilSmall, writtenThisFrame);

        // 5. Cheek & atmosphere
        applySingle(port, modelHandle, m.blush(), output.blush, writtenThisFrame);
        applySingle(port, modelHandle, m.pale(), output.pale, writtenThisFrame);
        applySingle(port, modelHandle, m.sweat(), output.sweat, writtenThisFrame);

        // 6. Direct raw morph overrides (wins over semantic channels if targeting same morph!)
        for (Map.Entry<String, SpringChannel> entry : rawMorphSprings.entrySet()) {
            int rawIdx = DigitalHumanMorphResolver.resolveRawMorphIndex(modelHandle, entry.getKey());
            if (rawIdx >= 0) {
                float w = clamp01(entry.getValue().value());
                port.setMorphWeight(modelHandle, rawIdx, w < 0.002f ? 0.0f : w);
                touchedMorphs.add(rawIdx);
                writtenThisFrame.add(rawIdx);
            }
        }

        // 7. Zero out any previously touched raw morph that was pruned this frame
        Iterator<Integer> touchedIt = touchedMorphs.iterator();
        while (touchedIt.hasNext()) {
            int idx = touchedIt.next();
            if (!writtenThisFrame.contains(idx)) {
                port.setMorphWeight(modelHandle, idx, 0.0f);
                touchedIt.remove();
            }
        }

        if (!touchedMorphs.isEmpty() || !writtenThisFrame.isEmpty()) {
            port.syncGpuMorphWeights(modelHandle);
        }
    }

    public void releaseAllMorphs(NativeMorphPort port, long modelHandle) {
        if (touchedMorphs.isEmpty() || port == null) {
            return;
        }
        for (int idx : touchedMorphs) {
            port.setMorphWeight(modelHandle, idx, 0.0f);
        }
        port.syncGpuMorphWeights(modelHandle);
        touchedMorphs.clear();
        rawMorphSprings.clear();
    }

    private void applySymmetricOrSplit(NativeMorphPort port, long modelHandle,
                                       int symIdx, int leftIdx, int rightIdx,
                                       float leftWeight, float rightWeight,
                                       Set<Integer> writtenThisFrame) {
        boolean hasBothSides = leftIdx >= 0 && rightIdx >= 0;
        boolean isAsymmetric = Math.abs(leftWeight - rightWeight) > 0.025f;
        if (hasBothSides && (isAsymmetric || symIdx < 0)) {
            applySingle(port, modelHandle, leftIdx, leftWeight, writtenThisFrame);
            applySingle(port, modelHandle, rightIdx, rightWeight, writtenThisFrame);
            if (symIdx >= 0) applySingle(port, modelHandle, symIdx, 0.0f, writtenThisFrame);
        } else if (symIdx >= 0) {
            applySingle(port, modelHandle, symIdx, 0.5f * (leftWeight + rightWeight), writtenThisFrame);
            if (leftIdx >= 0) applySingle(port, modelHandle, leftIdx, 0.0f, writtenThisFrame);
            if (rightIdx >= 0) applySingle(port, modelHandle, rightIdx, 0.0f, writtenThisFrame);
        } else {
            if (leftIdx >= 0) applySingle(port, modelHandle, leftIdx, leftWeight, writtenThisFrame);
            if (rightIdx >= 0) applySingle(port, modelHandle, rightIdx, rightWeight, writtenThisFrame);
        }
    }

    private void applySingle(NativeMorphPort port, long modelHandle, int morphIndex, float weight,
                             Set<Integer> writtenThisFrame) {
        if (morphIndex < 0) {
            return;
        }
        if (weight > 0.002f || touchedMorphs.contains(morphIndex)) {
            port.setMorphWeight(modelHandle, morphIndex, weight < 0.002f ? 0.0f : clamp01(weight));
            touchedMorphs.add(morphIndex);
            writtenThisFrame.add(morphIndex);
        }
    }

    private void updateGlance(float dt, int seedBase, float yawMag, float pitchBias,
                              float minInterval, float intervalSpan, float tiltSign, boolean preferTiltDir) {
        if (glanceDuration > 0.0f) {
            glanceDuration = Math.max(0.0f, glanceDuration - dt);
            return;
        }
        glanceTimer -= dt;
        if (glanceTimer <= 0.0f) {
            int seed = (seedBase * 31) ^ (int) (lifeClock * 17.0f);
            float dir = preferTiltDir ? tiltSign : ((Math.floorMod(seed, 2) == 0) ? 1.0f : -1.0f);
            glanceYaw = dir * (yawMag + 0.012f * (Math.floorMod(seed >>> 3, 10) / 10.0f));
            glancePitch = pitchBias;
            glanceDuration = 0.28f + 0.16f * (Math.floorMod(seed >>> 7, 10) / 10.0f);
            glanceTimer = minInterval + intervalSpan * (Math.floorMod(seed >>> 11, 10) / 10.0f);
        }
    }

    private void updateIdleWander(float dt, int seedBase, float tiltSign) {
        if (idleWanderDuration > 0.0f) {
            idleWanderDuration = Math.max(0.0f, idleWanderDuration - dt);
            return;
        }
        idleWanderTimer -= dt;
        if (idleWanderTimer <= 0.0f) {
            int seed = (seedBase * 73) ^ (int) (lifeClock * 13.0f);
            float dir = (Math.floorMod(seed, 3) == 0) ? tiltSign
                    : ((Math.floorMod(seed, 2) == 0) ? 1.0f : -1.0f);
            idleWanderYaw = dir * (0.055f + 0.050f * (Math.floorMod(seed >>> 3, 10) / 10.0f));
            idleWanderPitch = -0.020f + 0.042f * (Math.floorMod(seed >>> 6, 10) / 10.0f);
            idleWanderDuration = 0.65f + 0.90f * (Math.floorMod(seed >>> 9, 10) / 10.0f);
            idleWanderTimer = 3.2f + 3.6f * (Math.floorMod(seed >>> 13, 10) / 10.0f);
        }
    }

    private static float stepVowel(SpringChannel ch, float target, float dt) {
        float omega = (target > ch.value()) ? VOWEL_OMEGA_OPEN : VOWEL_OMEGA_CLOSE;
        return clamp01(ch.step(target, omega, VOWEL_ZETA, dt));
    }

    private static float clamp01(float v) {
        return clamp(v, 0.0f, 1.0f);
    }

    private static float clamp(float v, float min, float max) {
        return Float.isFinite(v) ? Math.max(min, Math.min(max, v)) : Math.max(min, Math.min(max, 0.0f));
    }
}
