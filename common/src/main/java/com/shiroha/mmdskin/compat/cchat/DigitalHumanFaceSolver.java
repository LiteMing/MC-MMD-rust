package com.shiroha.mmdskin.compat.cchat;

import com.shiroha.mmdskin.bridge.runtime.NativeMorphPort;
import com.shiroha.mmdskin.compat.cchat.SpeechEmotionAnalyzer.MoodResult;
import com.shiroha.mmdskin.compat.cchat.SpeechEmotionAnalyzer.SpeechMood;
import com.shiroha.mmdskin.compat.cchat.SpeechEmotionAnalyzer.VowelTarget;
import com.shiroha.mmdskin.compat.cchat.SpeechMorphResolver.ResolvedMorphs;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * HAST-SEC-inspired 2nd-order spring facial micro-expression & arbitration engine for MMD digital humans.
 *
 * <p>Pure-math solver with zero Minecraft rendering dependencies so it can be thoroughly unit-tested:
 * <ul>
 *   <li>Critically/lightly-under-damped 2nd-order springs ({@link SpringChannel}) for organic muscle motion</li>
 *   <li>13 composite expressions with asymmetric Left/Right eyebrows, mouth smirks, eye nuance, and winks</li>
 *   <li>4-phase lifecycle: {@code IDLE} (living presence) -> {@code THINKING} (LLM pending) -> {@code SPEAKING} -> {@code AFTERGLOW}</li>
 *   <li>Mouth-vs-emotion budget arbitration so lip-sync never double-stretches smiling/frowning jaws</li>
 *   <li>Per-side brow & eyelid simplex mutual-exclusion projection so opposing morphs never collide</li>
 * </ul>
 */
public final class DigitalHumanFaceSolver {

    public enum Phase {
        IDLE,
        THINKING,
        SPEAKING,
        AFTERGLOW
    }

    public record PoseOffsets(
            float headPitchRad,
            float headYawRad,
            float headRollRad,
            float eyePitchRad,
            float eyeYawRad) {
        public static final PoseOffsets ZERO = new PoseOffsets(0f, 0f, 0f, 0f, 0f);
    }

    public record FrameInput(
            Phase phase,
            MoodResult mood,
            VowelTarget vowel,
            float syllablePulse,
            float emphasisPulse,
            float afterglowFactor,
            float proximityWarmth,
            boolean hurtActive,
            boolean sleeping,
            boolean dead,
            int moodSeed) {}

    /**
     * Final arbitrated facial weights in [0, 1] after spring integration and mutual-exclusion projection.
     */
    public static final class ArbitratedWeights {
        public float mouthA, mouthI, mouthU, mouthE, mouthO;
        public float mouthSmile, mouthSmileL, mouthSmileR, mouthFrown, mouthCat;
        public float browHappyL, browHappyR;
        public float browUpL, browUpR;
        public float browDownL, browDownR;
        public float browAngryL, browAngryR;
        public float browSadL, browSadR;
        public float eyeSmile, eyeGentleL, eyeGentleR, eyeHalfL, eyeHalfR;
        public float eyeSerious, eyeSurprise, eyeShy, eyeWinkL, eyeWinkR, pupilSmall;
        public float blush, pale;
    }

    /** Unconditionally stable sub-stepped 2nd-order damped harmonic oscillator. */
    public static final class SpringChannel {
        private static final float MAX_SUBSTEP = 1.0f / 60.0f;
        private float value;
        private float velocity;

        public float step(float target, float omega, float zeta, float dt) {
            if (dt <= 0.0f) {
                return value;
            }
            float remaining = Math.min(dt, 0.10f);
            while (remaining > 1e-6f) {
                float h = Math.min(remaining, MAX_SUBSTEP);
                float accel = omega * omega * (target - value) - 2.0f * zeta * omega * velocity;
                velocity += accel * h;
                value += velocity * h;
                remaining -= h;
            }
            if (Math.abs(value) < 1e-5f && Math.abs(velocity) < 1e-5f && Math.abs(target) < 1e-5f) {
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

    // Spring parameters (biological time constants)
    private static final float VOWEL_OMEGA_OPEN = 28.0f;
    private static final float VOWEL_OMEGA_CLOSE = 18.0f;
    private static final float VOWEL_ZETA = 0.94f;
    private static final float BROW_OMEGA = 11.5f;
    private static final float BROW_ZETA = 0.85f;
    private static final float EYE_OMEGA = 14.5f;
    private static final float EYE_ZETA = 0.88f;
    private static final float MOUTH_EXPR_OMEGA = 12.0f;
    private static final float MOUTH_EXPR_ZETA = 0.88f;
    private static final float BLUSH_OMEGA = 3.2f;
    private static final float BLUSH_ZETA = 1.0f;
    private static final float HEAD_OMEGA = 7.2f;
    private static final float HEAD_ZETA = 0.92f;
    private static final float GAZE_OMEGA = 16.5f;
    private static final float GAZE_ZETA = 0.90f;

    private final float phaseOffsetA;
    private final float phaseOffsetB;
    private final float preferredTiltSign;
    private float lifeClock;

    // Micro-event state (glances, playful winks, hurt pulse)
    private float glanceTimer;
    private float glanceDuration;
    private float glanceYaw;
    private float glancePitch;
    private float winkCooldown = 2.0f;
    private float winkRemaining;
    private boolean winkRightSide = true;
    private float hurtEnvelope;

    // 2nd-order spring bank - Vowels
    private final SpringChannel spA = new SpringChannel();
    private final SpringChannel spI = new SpringChannel();
    private final SpringChannel spU = new SpringChannel();
    private final SpringChannel spE = new SpringChannel();
    private final SpringChannel spO = new SpringChannel();

    // Mouth expressions
    private final SpringChannel spMouthSmile = new SpringChannel();
    private final SpringChannel spMouthSmileL = new SpringChannel();
    private final SpringChannel spMouthSmileR = new SpringChannel();
    private final SpringChannel spMouthFrown = new SpringChannel();
    private final SpringChannel spMouthCat = new SpringChannel();

    // Brows (independent L/R)
    private final SpringChannel spBrowHappyL = new SpringChannel();
    private final SpringChannel spBrowHappyR = new SpringChannel();
    private final SpringChannel spBrowUpL = new SpringChannel();
    private final SpringChannel spBrowUpR = new SpringChannel();
    private final SpringChannel spBrowDownL = new SpringChannel();
    private final SpringChannel spBrowDownR = new SpringChannel();
    private final SpringChannel spBrowAngryL = new SpringChannel();
    private final SpringChannel spBrowAngryR = new SpringChannel();
    private final SpringChannel spBrowSadL = new SpringChannel();
    private final SpringChannel spBrowSadR = new SpringChannel();

    // Eyes & atmosphere
    private final SpringChannel spEyeSmile = new SpringChannel();
    private final SpringChannel spEyeGentleL = new SpringChannel();
    private final SpringChannel spEyeGentleR = new SpringChannel();
    private final SpringChannel spEyeHalfL = new SpringChannel();
    private final SpringChannel spEyeHalfR = new SpringChannel();
    private final SpringChannel spEyeSerious = new SpringChannel();
    private final SpringChannel spEyeSurprise = new SpringChannel();
    private final SpringChannel spEyeShy = new SpringChannel();
    private final SpringChannel spEyeWinkL = new SpringChannel();
    private final SpringChannel spEyeWinkR = new SpringChannel();
    private final SpringChannel spPupilSmall = new SpringChannel();
    private final SpringChannel spBlush = new SpringChannel();
    private final SpringChannel spPale = new SpringChannel();

    // Head & eye micro-pose springs
    private final SpringChannel spHeadPitch = new SpringChannel();
    private final SpringChannel spHeadYaw = new SpringChannel();
    private final SpringChannel spHeadRoll = new SpringChannel();
    private final SpringChannel spEyePitch = new SpringChannel();
    private final SpringChannel spEyeYaw = new SpringChannel();

    private final ArbitratedWeights output = new ArbitratedWeights();
    private volatile PoseOffsets poseOffsets = PoseOffsets.ZERO;
    private final Set<Integer> touchedMorphs = new HashSet<>();

    public DigitalHumanFaceSolver(UUID entityId) {
        int h = entityId != null ? entityId.hashCode() : 0x51F3A1;
        this.phaseOffsetA = (Math.floorMod(h, 628) / 100.0f);
        this.phaseOffsetB = (Math.floorMod(h >>> 9, 628) / 100.0f);
        this.preferredTiltSign = (Math.floorMod(h >>> 17, 2) == 0) ? 1.0f : -1.0f;
        this.glanceTimer = 3.2f + (Math.floorMod(h >>> 5, 30) / 10.0f);
    }

    public PoseOffsets poseOffsets() {
        return poseOffsets;
    }

    public ArbitratedWeights weights() {
        return output;
    }

    public void step(float dt, FrameInput input) {
        if (dt <= 0.0f) {
            return;
        }
        float clampedDt = Math.min(dt, 0.10f);
        lifeClock += clampedDt;
        winkCooldown = Math.max(0.0f, winkCooldown - clampedDt);

        if (input.hurtActive()) {
            hurtEnvelope = 1.0f;
        } else {
            hurtEnvelope = Math.max(0.0f, hurtEnvelope - clampedDt * 2.8f);
        }

        // Target registers (all zero-initialized)
        float tA = 0f, tI = 0f, tU = 0f, tE = 0f, tO = 0f;
        float tSmile = 0f, tSmileL = 0f, tSmileR = 0f, tFrown = 0f, tCat = 0f;
        float tBrowHappyL = 0f, tBrowHappyR = 0f;
        float tBrowUpL = 0f, tBrowUpR = 0f;
        float tBrowDownL = 0f, tBrowDownR = 0f;
        float tBrowAngryL = 0f, tBrowAngryR = 0f;
        float tBrowSadL = 0f, tBrowSadR = 0f;
        float tEyeSmile = 0f, tEyeGentleL = 0f, tEyeGentleR = 0f;
        float tEyeHalfL = 0f, tEyeHalfR = 0f;
        float tEyeSerious = 0f, tEyeSurprise = 0f, tEyeShy = 0f;
        float tWinkL = 0f, tWinkR = 0f, tPupilSmall = 0f;
        float tBlush = 0f, tPale = 0f;

        float tHeadPitch = 0f, tHeadYaw = 0f, tHeadRoll = 0f;
        float tEyePitch = 0f, tEyeYaw = 0f;

        // Multi-harmonic organic micro-drift (never a rigid mechanical single sine)
        float breathWave = (float) Math.sin(lifeClock * 1.45f + phaseOffsetA);
        float microDriftA = (float) (0.55 * Math.sin(lifeClock * 0.61f + phaseOffsetA)
                + 0.45 * Math.sin(lifeClock * 1.13f + phaseOffsetB));
        float microDriftB = (float) (0.60 * Math.sin(lifeClock * 0.43f + phaseOffsetB)
                + 0.40 * Math.cos(lifeClock * 0.89f + phaseOffsetA));

        float tiltSign = (Math.floorMod(input.moodSeed(), 2) == 0) ? preferredTiltSign : -preferredTiltSign;

        if (input.dead()) {
            tEyeGentleL = 0.75f;
            tEyeGentleR = 0.75f;
        } else if (input.sleeping()) {
            tEyeGentleL = 0.85f;
            tEyeGentleR = 0.85f;
            tEyeSmile = 0.30f;
            tBrowHappyL = 0.22f;
            tBrowHappyR = 0.22f;
            tHeadPitch = 0.03f + breathWave * 0.012f;
        } else {
            // 1. Lip-sync vowel targets
            if (input.phase() == Phase.SPEAKING && input.vowel() != null && !input.vowel().pause()) {
                float openScale = 0.34f + 0.66f * clamp01(input.syllablePulse());
                tA = input.vowel().a() * openScale;
                tI = input.vowel().i() * openScale;
                tU = input.vowel().u() * openScale;
                tE = input.vowel().e() * openScale;
                tO = input.vowel().o() * openScale;
            }

            // 2. Composite facial & pose recipes by phase
            float prox = clamp01(input.proximityWarmth());
            if (input.phase() == Phase.IDLE) {
                tHeadPitch = breathWave * 0.014f;
                tHeadYaw = microDriftB * 0.014f;
                tHeadRoll = microDriftA * 0.016f;

                float warm = 0.05f + 0.13f * prox;
                tBrowHappyL = warm + Math.max(0f, microDriftA) * 0.05f;
                tBrowHappyR = warm + Math.max(0f, -microDriftA) * 0.04f;
                tBrowUpL = Math.max(0f, microDriftB) * 0.06f;
                tBrowUpR = Math.max(0f, microDriftB) * 0.04f;
                tEyeGentleL = 0.04f + 0.09f * prox;
                tEyeGentleR = 0.04f + 0.09f * prox;
                tSmile = 0.06f + 0.14f * prox;

                updateGlance(clampedDt, input.moodSeed(), 0.024f, -0.006f, 6.0f, 3.8f, tiltSign, false);
                if (glanceDuration > 0.0f) {
                    tEyeYaw += glanceYaw;
                    tEyePitch += glancePitch;
                }
            } else if (input.phase() == Phase.THINKING) {
                float k = 0.78f;
                tBrowSadL = 0.24f * k;
                tBrowUpR = 0.30f * k;
                tEyeHalfL = 0.14f * k;
                tEyeHalfR = 0.14f * k;
                tU = 0.12f * k;
                tHeadPitch = -0.022f + breathWave * 0.012f;
                tHeadRoll = tiltSign * 0.062f + microDriftA * 0.015f;
                tHeadYaw = tiltSign * 0.025f;
                tEyeYaw = tiltSign * 0.042f;
                tEyePitch = -0.024f;
            } else {
                MoodResult mood = input.mood() != null ? input.mood() : new MoodResult(SpeechMood.NEUTRAL, 0.40f);
                float phaseGain = (input.phase() == Phase.AFTERGLOW)
                        ? 0.68f * clamp01(input.afterglowFactor())
                        : 1.0f;
                float k = clamp(mood.intensity(), 0.35f, 1.0f) * phaseGain;
                float beat = (input.phase() == Phase.SPEAKING)
                        ? clamp01(input.emphasisPulse())
                        : 0.0f;
                float phraseNod = (input.phase() == Phase.SPEAKING)
                        ? (float) Math.sin(lifeClock * 2.15f + phaseOffsetA) * (0.25f + 0.75f * input.syllablePulse())
                        : breathWave * 0.45f;

                tHeadPitch = phraseNod * 0.020f * k + beat * 0.028f;
                tHeadYaw = microDriftB * 0.018f * k;
                tHeadRoll = microDriftA * 0.020f * k;

                switch (mood.mood()) {
                    case NEUTRAL -> {
                        tBrowHappyL = 0.18f * k + beat * 0.12f;
                        tBrowHappyR = 0.18f * k + beat * 0.10f;
                        tBrowUpL = 0.06f * k + beat * 0.14f;
                        tBrowUpR = 0.06f * k + beat * 0.12f;
                        tEyeGentleL = 0.12f * k;
                        tEyeGentleR = 0.12f * k;
                        tSmile = 0.22f * k;
                    }
                    case HAPPY -> {
                        tBrowHappyL = 0.50f * k + beat * 0.10f;
                        tBrowHappyR = 0.50f * k + beat * 0.10f;
                        tBrowUpL = 0.12f * k;
                        tBrowUpR = 0.12f * k;
                        tEyeGentleL = 0.34f * k;
                        tEyeGentleR = 0.34f * k;
                        tEyeSmile = 0.20f * k;
                        tSmile = 0.52f * k;
                        tBlush = 0.18f * k;
                        tHeadPitch += phraseNod * 0.014f;
                        tHeadRoll += tiltSign * 0.028f * k;
                    }
                    case EXCITED -> {
                        tBrowUpL = 0.40f * k + beat * 0.16f;
                        tBrowUpR = 0.40f * k + beat * 0.16f;
                        tBrowHappyL = 0.42f * k;
                        tBrowHappyR = 0.42f * k;
                        tEyeGentleL = 0.20f * k;
                        tEyeGentleR = 0.20f * k;
                        tEyeSmile = 0.16f * k;
                        tSmile = 0.62f * k;
                        tBlush = 0.26f * k;
                        tHeadPitch += phraseNod * 0.024f - 0.018f * k;
                        tHeadRoll += tiltSign * 0.036f * k;
                    }
                    case PLAYFUL -> {
                        tBrowUpL = (tiltSign > 0 ? 0.42f : 0.12f) * k + beat * 0.10f;
                        tBrowUpR = (tiltSign > 0 ? 0.12f : 0.42f) * k + beat * 0.10f;
                        tBrowHappyL = 0.32f * k;
                        tBrowHappyR = 0.32f * k;
                        tEyeGentleL = 0.20f * k;
                        tEyeGentleR = 0.20f * k;
                        tSmile = 0.34f * k;
                        tSmileL = (tiltSign > 0 ? 0.48f : 0.14f) * k;
                        tSmileR = (tiltSign > 0 ? 0.14f : 0.48f) * k;
                        tCat = 0.30f * k;
                        tBlush = 0.14f * k;
                        tHeadRoll += tiltSign * 0.068f * k;
                        if (input.phase() == Phase.SPEAKING && winkRemaining <= 0.0f && winkCooldown <= 0.0f) {
                            winkRemaining = 0.26f;
                            winkRightSide = (tiltSign > 0);
                            winkCooldown = 5.5f;
                        }
                    }
                    case SHY -> {
                        tBlush = 0.64f * k;
                        tBrowSadL = 0.30f * k;
                        tBrowSadR = 0.34f * k;
                        tEyeShy = 0.20f * k;
                        tEyeGentleL = 0.26f * k;
                        tEyeGentleR = 0.26f * k;
                        tSmile = 0.18f * k;
                        tHeadPitch += 0.036f * k;
                        tHeadRoll += tiltSign * 0.048f * k;
                    }
                    case FLUSTERED -> {
                        tBlush = 0.60f * k;
                        tPale = 0.18f * k;
                        tBrowSadL = 0.48f * k;
                        tBrowSadR = 0.44f * k;
                        tEyeSurprise = 0.34f * k;
                        tPupilSmall = 0.30f * k;
                        tHeadPitch -= 0.016f * k;
                        tHeadYaw += (float) Math.sin(lifeClock * 9.5f) * 0.020f * k;
                        tHeadRoll += tiltSign * 0.035f * k;
                    }
                    case CURIOUS -> {
                        tBrowUpL = (tiltSign > 0 ? 0.44f : 0.18f) * k + beat * 0.12f;
                        tBrowUpR = (tiltSign > 0 ? 0.18f : 0.44f) * k + beat * 0.12f;
                        tBrowHappyL = 0.16f * k;
                        tBrowHappyR = 0.16f * k;
                        tSmile = 0.16f * k;
                        tHeadRoll += tiltSign * 0.074f * k;
                        tHeadPitch -= 0.016f * k;
                    }
                    case THINKING -> {
                        tBrowSadL = 0.26f * k;
                        tBrowUpR = 0.32f * k;
                        tEyeHalfL = 0.16f * k;
                        tEyeHalfR = 0.16f * k;
                        tHeadRoll += tiltSign * 0.056f * k;
                        tHeadPitch -= 0.018f * k;
                        tEyeYaw += tiltSign * 0.040f * k;
                        tEyePitch -= 0.020f * k;
                    }
                    case SKEPTICAL -> {
                        tBrowAngryL = (tiltSign > 0 ? 0.44f : 0.16f) * k;
                        tBrowAngryR = (tiltSign > 0 ? 0.16f : 0.44f) * k;
                        tBrowUpL = (tiltSign > 0 ? 0.08f : 0.34f) * k;
                        tBrowUpR = (tiltSign > 0 ? 0.34f : 0.08f) * k;
                        tEyeHalfL = 0.48f * k;
                        tEyeHalfR = 0.48f * k;
                        tFrown = 0.26f * k;
                        tHeadRoll -= tiltSign * 0.034f * k;
                        tHeadPitch += 0.016f * k;
                    }
                    case SURPRISED -> {
                        tBrowUpL = 0.62f * k;
                        tBrowUpR = 0.62f * k;
                        tEyeSurprise = 0.56f * k;
                        tPupilSmall = 0.36f * k;
                        tHeadPitch -= 0.038f * k;
                    }
                    case ANGRY -> {
                        tBrowAngryL = 0.62f * k + beat * 0.12f;
                        tBrowAngryR = 0.62f * k + beat * 0.12f;
                        tEyeSerious = 0.46f * k;
                        tEyeHalfL = 0.20f * k;
                        tEyeHalfR = 0.20f * k;
                        tFrown = 0.44f * k;
                        tHeadPitch += 0.022f * k;
                    }
                    case SAD -> {
                        tBrowSadL = 0.58f * k;
                        tBrowSadR = 0.58f * k;
                        tEyeGentleL = 0.28f * k;
                        tEyeGentleR = 0.28f * k;
                        tFrown = 0.34f * k;
                        tHeadPitch += 0.048f * k;
                        tEyePitch += 0.018f * k;
                    }
                    case RELIEVED -> {
                        tBrowHappyL = 0.40f * k;
                        tBrowHappyR = 0.40f * k;
                        tEyeGentleL = 0.48f * k;
                        tEyeGentleR = 0.48f * k;
                        tSmile = 0.34f * k;
                        tHeadPitch += 0.026f * k + breathWave * 0.014f;
                    }
                }

                if (winkRemaining > 0.0f) {
                    winkRemaining = Math.max(0.0f, winkRemaining - clampedDt);
                    float w = (winkRemaining > 0.04f) ? 0.88f : 0.0f;
                    if (winkRightSide) tWinkR = Math.max(tWinkR, w);
                    else tWinkL = Math.max(tWinkL, w);
                }

                if (mood.mood() != SpeechMood.ANGRY
                        && mood.mood() != SpeechMood.SURPRISED
                        && mood.mood() != SpeechMood.SKEPTICAL) {
                    float yawMag = (mood.mood() == SpeechMood.SHY) ? 0.040f : 0.026f;
                    float pitchBias = (mood.mood() == SpeechMood.CURIOUS || mood.mood() == SpeechMood.THINKING)
                            ? -0.020f
                            : (mood.mood() == SpeechMood.SHY || mood.mood() == SpeechMood.SAD ? 0.018f : -0.006f);
                    updateGlance(clampedDt, input.moodSeed(), yawMag, pitchBias, 4.8f, 3.2f, tiltSign,
                            mood.mood() == SpeechMood.SHY);
                    if (glanceDuration > 0.0f) {
                        tEyeYaw += glanceYaw;
                        tEyePitch += glancePitch;
                    }
                }
            }

            // 3. Involuntary Hurt Wince Overlay
            if (hurtEnvelope > 0.01f) {
                float h = hurtEnvelope;
                tEyeShy = Math.max(tEyeShy, 0.72f * h);
                tBrowSadL = Math.max(tBrowSadL, 0.56f * h);
                tBrowSadR = Math.max(tBrowSadR, 0.56f * h);
                tFrown = Math.max(tFrown, 0.45f * h);
                tHeadPitch += 0.075f * h;
                tHeadRoll += preferredTiltSign * 0.055f * h;
            }
        }

        // 4. Integrate 2nd-Order Springs
        output.mouthA = stepVowel(spA, tA, clampedDt);
        output.mouthI = stepVowel(spI, tI, clampedDt);
        output.mouthU = stepVowel(spU, tU, clampedDt);
        output.mouthE = stepVowel(spE, tE, clampedDt);
        output.mouthO = stepVowel(spO, tO, clampedDt);

        output.mouthSmile = clamp01(spMouthSmile.step(tSmile, MOUTH_EXPR_OMEGA, MOUTH_EXPR_ZETA, clampedDt));
        output.mouthSmileL = clamp01(spMouthSmileL.step(tSmileL, MOUTH_EXPR_OMEGA, MOUTH_EXPR_ZETA, clampedDt));
        output.mouthSmileR = clamp01(spMouthSmileR.step(tSmileR, MOUTH_EXPR_OMEGA, MOUTH_EXPR_ZETA, clampedDt));
        output.mouthFrown = clamp01(spMouthFrown.step(tFrown, MOUTH_EXPR_OMEGA, MOUTH_EXPR_ZETA, clampedDt));
        output.mouthCat = clamp01(spMouthCat.step(tCat, MOUTH_EXPR_OMEGA, MOUTH_EXPR_ZETA, clampedDt));

        output.browHappyL = clamp01(spBrowHappyL.step(tBrowHappyL, BROW_OMEGA, BROW_ZETA, clampedDt));
        output.browHappyR = clamp01(spBrowHappyR.step(tBrowHappyR, BROW_OMEGA, BROW_ZETA, clampedDt));
        output.browUpL = clamp01(spBrowUpL.step(tBrowUpL, BROW_OMEGA, BROW_ZETA, clampedDt));
        output.browUpR = clamp01(spBrowUpR.step(tBrowUpR, BROW_OMEGA, BROW_ZETA, clampedDt));
        output.browDownL = clamp01(spBrowDownL.step(tBrowDownL, BROW_OMEGA, BROW_ZETA, clampedDt));
        output.browDownR = clamp01(spBrowDownR.step(tBrowDownR, BROW_OMEGA, BROW_ZETA, clampedDt));
        output.browAngryL = clamp01(spBrowAngryL.step(tBrowAngryL, BROW_OMEGA, BROW_ZETA, clampedDt));
        output.browAngryR = clamp01(spBrowAngryR.step(tBrowAngryR, BROW_OMEGA, BROW_ZETA, clampedDt));
        output.browSadL = clamp01(spBrowSadL.step(tBrowSadL, BROW_OMEGA, BROW_ZETA, clampedDt));
        output.browSadR = clamp01(spBrowSadR.step(tBrowSadR, BROW_OMEGA, BROW_ZETA, clampedDt));

        output.eyeSmile = clamp01(spEyeSmile.step(tEyeSmile, EYE_OMEGA, EYE_ZETA, clampedDt));
        output.eyeGentleL = clamp01(spEyeGentleL.step(tEyeGentleL, EYE_OMEGA, EYE_ZETA, clampedDt));
        output.eyeGentleR = clamp01(spEyeGentleR.step(tEyeGentleR, EYE_OMEGA, EYE_ZETA, clampedDt));
        output.eyeHalfL = clamp01(spEyeHalfL.step(tEyeHalfL, EYE_OMEGA, EYE_ZETA, clampedDt));
        output.eyeHalfR = clamp01(spEyeHalfR.step(tEyeHalfR, EYE_OMEGA, EYE_ZETA, clampedDt));
        output.eyeSerious = clamp01(spEyeSerious.step(tEyeSerious, EYE_OMEGA, EYE_ZETA, clampedDt));
        output.eyeSurprise = clamp01(spEyeSurprise.step(tEyeSurprise, EYE_OMEGA, EYE_ZETA, clampedDt));
        output.eyeShy = clamp01(spEyeShy.step(tEyeShy, EYE_OMEGA, EYE_ZETA, clampedDt));
        output.eyeWinkL = clamp01(spEyeWinkL.step(tWinkL, 20.0f, 0.90f, clampedDt));
        output.eyeWinkR = clamp01(spEyeWinkR.step(tWinkR, 20.0f, 0.90f, clampedDt));
        output.pupilSmall = clamp01(spPupilSmall.step(tPupilSmall, EYE_OMEGA, EYE_ZETA, clampedDt));
        output.blush = clamp01(spBlush.step(tBlush, BLUSH_OMEGA, BLUSH_ZETA, clampedDt));
        output.pale = clamp01(spPale.step(tPale, BLUSH_OMEGA, BLUSH_ZETA, clampedDt));

        // 5. HAST-SEC Anti-Distortion Arbitration
        arbitrate(output);

        // 6. Head & Eye Micro-Pose Springs
        float hp = spHeadPitch.step(tHeadPitch, HEAD_OMEGA, HEAD_ZETA, clampedDt);
        float hy = spHeadYaw.step(tHeadYaw, HEAD_OMEGA, HEAD_ZETA, clampedDt);
        float hr = spHeadRoll.step(tHeadRoll, HEAD_OMEGA, HEAD_ZETA, clampedDt);
        float ep = spEyePitch.step(tEyePitch, GAZE_OMEGA, GAZE_ZETA, clampedDt);
        float ey = spEyeYaw.step(tEyeYaw, GAZE_OMEGA, GAZE_ZETA, clampedDt);
        poseOffsets = new PoseOffsets(hp, hy, hr, ep, ey);
    }

    /**
     * HAST-SEC-inspired arbitration pass:
     * <ol>
     *   <li>Mouth-vs-Emotion Budget Arbitration: attenuates mouth emotion shapes proportionally to active lip-sync openness</li>
     *   <li>Independent L/R Brow Simplex Mutual-Exclusion: caps total conflicting brow deformation at 1.0 per side</li>
     *   <li>Eye-Lid Simplex Mutual-Exclusion: prevents opposing open/close eyelid morphs from stacking</li>
     * </ol>
     */
    public static void arbitrate(ArbitratedWeights w) {
        // 1. Mouth-vs-Emotion Budget Arbitration
        float maxVowel = Math.max(w.mouthA, Math.max(w.mouthI, Math.max(w.mouthU, Math.max(w.mouthE, w.mouthO))));
        float sumVowel = w.mouthA + w.mouthI + w.mouthU + w.mouthE + w.mouthO;
        float mouthOpenness = clamp01(maxVowel + 0.30f * Math.max(0.0f, sumVowel - maxVowel));
        float mouthExprScale = 1.0f - 0.72f * mouthOpenness;

        w.mouthSmile *= mouthExprScale;
        w.mouthSmileL *= mouthExprScale;
        w.mouthSmileR *= mouthExprScale;
        w.mouthFrown *= mouthExprScale;
        w.mouthCat *= mouthExprScale;

        float mouthMoodSum = Math.max(w.mouthSmile, Math.max(w.mouthSmileL, w.mouthSmileR)) + w.mouthFrown + w.mouthCat;
        if (mouthMoodSum > 1.0f) {
            float inv = 1.0f / mouthMoodSum;
            w.mouthSmile *= inv;
            w.mouthSmileL *= inv;
            w.mouthSmileR *= inv;
            w.mouthFrown *= inv;
            w.mouthCat *= inv;
        }

        // 2. Per-side Brow Simplex Projection (sum <= 1.0 independently on Left and Right)
        float sumBrowL = w.browHappyL + w.browUpL + w.browDownL + w.browAngryL + w.browSadL;
        if (sumBrowL > 1.0f) {
            float inv = 1.0f / sumBrowL;
            w.browHappyL *= inv;
            w.browUpL *= inv;
            w.browDownL *= inv;
            w.browAngryL *= inv;
            w.browSadL *= inv;
        }
        float sumBrowR = w.browHappyR + w.browUpR + w.browDownR + w.browAngryR + w.browSadR;
        if (sumBrowR > 1.0f) {
            float inv = 1.0f / sumBrowR;
            w.browHappyR *= inv;
            w.browUpR *= inv;
            w.browDownR *= inv;
            w.browAngryR *= inv;
            w.browSadR *= inv;
        }

        // 3. Eye-Lid Simplex Mutual-Exclusion
        float eyeGentleMax = Math.max(w.eyeGentleL, w.eyeGentleR);
        float eyeHalfMax = Math.max(w.eyeHalfL, w.eyeHalfR);
        float winkMax = Math.max(w.eyeWinkL, w.eyeWinkR);
        float closingForce = Math.max(w.eyeSmile, Math.max(w.eyeShy, Math.max(eyeHalfMax, winkMax)));

        w.eyeSurprise *= clamp01(1.0f - closingForce * 0.85f);

        float eyeSum = w.eyeSmile + eyeGentleMax + eyeHalfMax + w.eyeSurprise + w.eyeShy + winkMax;
        if (eyeSum > 1.0f) {
            float inv = 1.0f / eyeSum;
            w.eyeSmile *= inv;
            w.eyeGentleL *= inv;
            w.eyeGentleR *= inv;
            w.eyeHalfL *= inv;
            w.eyeHalfR *= inv;
            w.eyeSurprise *= inv;
            w.eyeShy *= inv;
            w.eyeWinkL *= inv;
            w.eyeWinkR *= inv;
        }
    }

    /**
     * Applies the arbitrated weights to the native model with automatic symmetric/asymmetric morph dispatch.
     */
    public void applyToModel(NativeMorphPort port, long modelHandle, ResolvedMorphs m) {
        if (port == null || m == null) {
            return;
        }

        // 1. Lip-sync vowels
        float outA = output.mouthA;
        if (m.mouthI() < 0) outA = Math.max(outA, output.mouthI * 0.60f);
        if (m.mouthU() < 0) outA = Math.max(outA, output.mouthU * 0.55f);
        if (m.mouthE() < 0) outA = Math.max(outA, output.mouthE * 0.72f);
        if (m.mouthO() < 0) outA = Math.max(outA, output.mouthO * 0.80f);
        applySingle(port, modelHandle, m.mouthA(), clamp(outA, 0.0f, 0.76f));
        applySingle(port, modelHandle, m.mouthI(), clamp(output.mouthI, 0.0f, 0.54f));
        applySingle(port, modelHandle, m.mouthU(), clamp(output.mouthU, 0.0f, 0.54f));
        applySingle(port, modelHandle, m.mouthE(), clamp(output.mouthE, 0.0f, 0.54f));
        applySingle(port, modelHandle, m.mouthO(), clamp(output.mouthO, 0.0f, 0.58f));

        // 2. Mouth expressions
        if (m.mouthSmileL() >= 0 && m.mouthSmileR() >= 0 && (output.mouthSmileL > 0.01f || output.mouthSmileR > 0.01f)) {
            applySingle(port, modelHandle, m.mouthSmileL(), output.mouthSmileL);
            applySingle(port, modelHandle, m.mouthSmileR(), output.mouthSmileR);
            applySingle(port, modelHandle, m.mouthSmile(), output.mouthSmile * 0.45f);
        } else {
            float combinedSmile = Math.max(output.mouthSmile, 0.5f * (output.mouthSmileL + output.mouthSmileR));
            applySingle(port, modelHandle, m.mouthSmile(), combinedSmile);
            applySingle(port, modelHandle, m.mouthSmileL(), 0.0f);
            applySingle(port, modelHandle, m.mouthSmileR(), 0.0f);
        }
        applySingle(port, modelHandle, m.mouthFrown(), output.mouthFrown);
        applySingle(port, modelHandle, m.mouthCat(), output.mouthCat);

        // 3. Brows (asymmetric L/R when split morphs exist, else clean symmetric average)
        applySymmetricOrSplit(port, modelHandle, m.browHappy(), m.browHappyL(), m.browHappyR(), output.browHappyL, output.browHappyR);
        applySymmetricOrSplit(port, modelHandle, m.browUp(), m.browUpL(), m.browUpR(), output.browUpL, output.browUpR);
        applySymmetricOrSplit(port, modelHandle, m.browDown(), m.browDownL(), m.browDownR(), output.browDownL, output.browDownR);
        applySymmetricOrSplit(port, modelHandle, m.browAngry(), m.browAngryL(), m.browAngryR(), output.browAngryL, output.browAngryR);
        applySymmetricOrSplit(port, modelHandle, m.browSad(), m.browSadL(), m.browSadR(), output.browSadL, output.browSadR);

        // 4. Eyes
        float eyeSmileOut = Math.min(output.eyeSmile, 0.30f);
        applySingle(port, modelHandle, m.eyeSmile(), eyeSmileOut);
        applySymmetricOrSplit(port, modelHandle, m.eyeGentle(), m.eyeGentleL(), m.eyeGentleR(), output.eyeGentleL, output.eyeGentleR);
        applySymmetricOrSplit(port, modelHandle, m.eyeHalf(), m.eyeHalfL(), m.eyeHalfR(), output.eyeHalfL, output.eyeHalfR);
        applySingle(port, modelHandle, m.eyeSerious(), output.eyeSerious);
        applySingle(port, modelHandle, m.eyeSurprise(), output.eyeSurprise);
        applySingle(port, modelHandle, m.eyeShy(), output.eyeShy);
        applySingle(port, modelHandle, m.eyeWinkL(), output.eyeWinkL);
        applySingle(port, modelHandle, m.eyeWinkR(), output.eyeWinkR);
        applySingle(port, modelHandle, m.pupilSmall(), output.pupilSmall);

        // 5. Cheek & atmosphere
        applySingle(port, modelHandle, m.blush(), output.blush);
        applySingle(port, modelHandle, m.pale(), output.pale);

        if (!touchedMorphs.isEmpty()) {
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
    }

    private void applySymmetricOrSplit(NativeMorphPort port, long modelHandle,
                                       int symIdx, int leftIdx, int rightIdx,
                                       float leftWeight, float rightWeight) {
        boolean hasBothSides = leftIdx >= 0 && rightIdx >= 0;
        boolean isAsymmetric = Math.abs(leftWeight - rightWeight) > 0.025f;
        if (hasBothSides && (isAsymmetric || symIdx < 0)) {
            applySingle(port, modelHandle, leftIdx, leftWeight);
            applySingle(port, modelHandle, rightIdx, rightWeight);
            if (symIdx >= 0) {
                applySingle(port, modelHandle, symIdx, 0.0f);
            }
        } else if (symIdx >= 0) {
            applySingle(port, modelHandle, symIdx, 0.5f * (leftWeight + rightWeight));
            if (leftIdx >= 0) applySingle(port, modelHandle, leftIdx, 0.0f);
            if (rightIdx >= 0) applySingle(port, modelHandle, rightIdx, 0.0f);
        } else {
            if (leftIdx >= 0) applySingle(port, modelHandle, leftIdx, leftWeight);
            if (rightIdx >= 0) applySingle(port, modelHandle, rightIdx, rightWeight);
        }
    }

    private void applySingle(NativeMorphPort port, long modelHandle, int morphIndex, float weight) {
        if (morphIndex < 0) {
            return;
        }
        if (weight > 0.002f || touchedMorphs.contains(morphIndex)) {
            port.setMorphWeight(modelHandle, morphIndex, weight < 0.002f ? 0.0f : clamp01(weight));
            touchedMorphs.add(morphIndex);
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
            glanceYaw = dir * (yawMag + 0.010f * (Math.floorMod(seed >>> 3, 10) / 10.0f));
            glancePitch = pitchBias;
            glanceDuration = 0.28f + 0.16f * (Math.floorMod(seed >>> 7, 10) / 10.0f);
            glanceTimer = minInterval + intervalSpan * (Math.floorMod(seed >>> 11, 10) / 10.0f);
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
        return Math.max(min, Math.min(max, v));
    }
}
