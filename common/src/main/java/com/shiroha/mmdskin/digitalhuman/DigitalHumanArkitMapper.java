package com.shiroha.mmdskin.digitalhuman;

/**
 * Pure-math universal mapper converting standard Apple ARKit 52 (and NeuroSync 68-dim)
 * blendshape frames into MMD/VRM anime facial channels.
 *
 * Enables zero-coupling integration from:
 * - {@code cchat_voicechat_bridge} + local NeuroSync ({@code POST /audio_to_blendshapes} -> 60fps x 68 floats)
 * - LiveLink / VTubeStudio / OpenSeeFace / MediaPipe webcam tracking bridges
 * - Any external TTS audio-to-face engine
 *
 * Standard ARKit 52 index layout (matching Apple ARKit & NeuroSync indices 0..51):
 *  0 eyeBlinkLeft, 1 eyeLookDownLeft, 2 eyeLookInLeft, 3 eyeLookOutLeft, 4 eyeLookUpLeft,
 *  5 eyeSquintLeft, 6 eyeWideLeft, 7 eyeBlinkRight, 8 eyeLookDownRight, 9 eyeLookInRight,
 * 10 eyeLookOutRight, 11 eyeLookUpRight, 12 eyeSquintRight, 13 eyeWideRight,
 * 14 jawForward, 15 jawLeft, 16 jawRight, 17 jawOpen, 18 mouthClose, 19 mouthFunnel,
 * 20 mouthPucker, 21 mouthLeft, 22 mouthRight, 23 mouthSmileLeft, 24 mouthSmileRight,
 * 25 mouthFrownLeft, 26 mouthFrownRight, 27 mouthDimpleLeft, 28 mouthDimpleRight,
 * 29 mouthStretchLeft, 30 mouthStretchRight, 31 mouthRollLower, 32 mouthRollUpper,
 * 33 mouthShrugLower, 34 mouthShrugUpper, 35 mouthPressLeft, 36 mouthPressRight,
 * 37 mouthLowerDownLeft, 38 mouthLowerDownRight, 39 mouthUpperUpLeft, 40 mouthUpperUpRight,
 * 41 browDownLeft, 42 browDownRight, 43 browInnerUp, 44 browOuterUpLeft, 45 browOuterUpRight,
 * 46 cheekPuff, 47 cheekSquintLeft, 48 cheekSquintRight, 49 noseSneerLeft, 50 noseSneerRight,
 * 51 tongueOut.
 */
public final class DigitalHumanArkitMapper {
    public static final int ARKIT_COUNT = 52;

    public static final int EYE_BLINK_L = 0;
    public static final int EYE_SQUINT_L = 5;
    public static final int EYE_WIDE_L = 6;
    public static final int EYE_BLINK_R = 7;
    public static final int EYE_SQUINT_R = 12;
    public static final int EYE_WIDE_R = 13;
    public static final int JAW_OPEN = 17;
    public static final int MOUTH_CLOSE = 18;
    public static final int MOUTH_FUNNEL = 19;
    public static final int MOUTH_PUCKER = 20;
    public static final int MOUTH_SMILE_L = 23;
    public static final int MOUTH_SMILE_R = 24;
    public static final int MOUTH_FROWN_L = 25;
    public static final int MOUTH_FROWN_R = 26;
    public static final int MOUTH_STRETCH_L = 29;
    public static final int MOUTH_STRETCH_R = 30;
    public static final int MOUTH_LOWER_DOWN_L = 37;
    public static final int MOUTH_LOWER_DOWN_R = 38;
    public static final int MOUTH_UPPER_UP_L = 39;
    public static final int MOUTH_UPPER_UP_R = 40;
    public static final int BROW_DOWN_L = 41;
    public static final int BROW_DOWN_R = 42;
    public static final int BROW_INNER_UP = 43;
    public static final int BROW_OUTER_UP_L = 44;
    public static final int BROW_OUTER_UP_R = 45;
    public static final int CHEEK_PUFF = 46;
    public static final int CHEEK_SQUINT_L = 47;
    public static final int CHEEK_SQUINT_R = 48;
    // NeuroSync 68-dim emotion tail (indices 61..67; zero when 52-dim ARKit is passed)
    public static final int EMO_ANGRY = 61;
    public static final int EMO_DISGUSTED = 62;
    public static final int EMO_FEARFUL = 63;
    public static final int EMO_HAPPY = 64;
    public static final int EMO_SAD = 65;
    public static final int EMO_SURPRISED = 66;
    public static final int EMO_NEUTRAL = 67;

    public static final class MappedFrame {
        private float vowelA, vowelI, vowelU, vowelE, vowelO;
        private float mouthSmileL, mouthSmileR, mouthFrown, mouthPout;
        private float browUpL, browUpR, browDownL, browDownR, browSadL, browSadR;
        private float eyeSmile, eyeSurprise, eyeWinkL, eyeWinkR, eyeHalfL, eyeHalfR;
        private float blushBoost;

        public MappedFrame(float vowelA, float vowelI, float vowelU, float vowelE, float vowelO,
                           float mouthSmileL, float mouthSmileR, float mouthFrown, float mouthPout,
                           float browUpL, float browUpR, float browDownL, float browDownR,
                           float browSadL, float browSadR, float eyeSmile, float eyeSurprise,
                           float eyeWinkL, float eyeWinkR, float eyeHalfL, float eyeHalfR, float blushBoost) {
            set(vowelA, vowelI, vowelU, vowelE, vowelO, mouthSmileL, mouthSmileR, mouthFrown, mouthPout,
                    browUpL, browUpR, browDownL, browDownR, browSadL, browSadR, eyeSmile, eyeSurprise,
                    eyeWinkL, eyeWinkR, eyeHalfL, eyeHalfR, blushBoost);
        }

        private void set(float vowelA, float vowelI, float vowelU, float vowelE, float vowelO,
                         float mouthSmileL, float mouthSmileR, float mouthFrown, float mouthPout,
                         float browUpL, float browUpR, float browDownL, float browDownR,
                         float browSadL, float browSadR, float eyeSmile, float eyeSurprise,
                         float eyeWinkL, float eyeWinkR, float eyeHalfL, float eyeHalfR, float blushBoost) {
            this.vowelA = vowelA; this.vowelI = vowelI; this.vowelU = vowelU; this.vowelE = vowelE; this.vowelO = vowelO;
            this.mouthSmileL = mouthSmileL; this.mouthSmileR = mouthSmileR; this.mouthFrown = mouthFrown; this.mouthPout = mouthPout;
            this.browUpL = browUpL; this.browUpR = browUpR; this.browDownL = browDownL; this.browDownR = browDownR;
            this.browSadL = browSadL; this.browSadR = browSadR; this.eyeSmile = eyeSmile; this.eyeSurprise = eyeSurprise;
            this.eyeWinkL = eyeWinkL; this.eyeWinkR = eyeWinkR; this.eyeHalfL = eyeHalfL; this.eyeHalfR = eyeHalfR;
            this.blushBoost = blushBoost;
        }

        public float vowelA() { return vowelA; } public float vowelI() { return vowelI; }
        public float vowelU() { return vowelU; } public float vowelE() { return vowelE; }
        public float vowelO() { return vowelO; } public float mouthSmileL() { return mouthSmileL; }
        public float mouthSmileR() { return mouthSmileR; } public float mouthFrown() { return mouthFrown; }
        public float mouthPout() { return mouthPout; } public float browUpL() { return browUpL; }
        public float browUpR() { return browUpR; } public float browDownL() { return browDownL; }
        public float browDownR() { return browDownR; } public float browSadL() { return browSadL; }
        public float browSadR() { return browSadR; } public float eyeSmile() { return eyeSmile; }
        public float eyeSurprise() { return eyeSurprise; } public float eyeWinkL() { return eyeWinkL; }
        public float eyeWinkR() { return eyeWinkR; } public float eyeHalfL() { return eyeHalfL; }
        public float eyeHalfR() { return eyeHalfR; } public float blushBoost() { return blushBoost; }
    }

    private DigitalHumanArkitMapper() {
    }

    /**
     * Maps an ARKit 52 (or NeuroSync 68) float array into stylized MMD anime channels.
     * Safe for arrays shorter or longer than 52 floats (missing indices default to 0).
     */
    public static MappedFrame map(float[] w) {
        return map(w, null);
    }

    /** Maps into a caller-owned frame when supplied, avoiding a per-frame allocation. */
    public static MappedFrame map(float[] w, MappedFrame reusable) {
        MappedFrame result = reusable;
        if (w == null || w.length == 0) {
            if (result == null) return new MappedFrame(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
            result.set(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
            return result;
        }

        // Keep speech mouth motion close to the source signal. Large sub-linear gains make
        // ordinary Claire/NeuroSync weights look like emphatic anime poses.
        float jawOpen = animeExpand(get(w, JAW_OPEN), 0.025f, 1.05f, 1.40f);
        float mouthClose = get(w, MOUTH_CLOSE);
        float funnel = animeExpand(get(w, MOUTH_FUNNEL), 0.03f, 1.05f, 1.20f);
        float pucker = animeExpand(get(w, MOUTH_PUCKER), 0.03f, 1.05f, 1.20f);
        float smileL = animeExpand(get(w, MOUTH_SMILE_L), 0.04f, 1.10f, 1.45f);
        float smileR = animeExpand(get(w, MOUTH_SMILE_R), 0.04f, 1.10f, 1.45f);
        float smileAvg = 0.5f * (smileL + smileR);
        float stretchAvg = animeExpand(0.5f * (get(w, MOUTH_STRETCH_L) + get(w, MOUTH_STRETCH_R)), 0.03f, 1.05f, 1.30f);
        float frownAvg = animeExpand(0.5f * (get(w, MOUTH_FROWN_L) + get(w, MOUTH_FROWN_R)), 0.04f, 1.05f, 1.45f);
        float cheekPuff = animeExpand(get(w, CHEEK_PUFF), 0.04f, 1.05f, 1.25f);
        float cheekSquint = animeExpand(0.5f * (get(w, CHEEK_SQUINT_L) + get(w, CHEEK_SQUINT_R)), 0.03f, 0.65f, 2.30f);

        float lowerDownAvg = animeExpand(0.5f * (get(w, MOUTH_LOWER_DOWN_L) + get(w, MOUTH_LOWER_DOWN_R)), 0.08f, 1.05f, 1.15f);
        float upperUpAvg = animeExpand(0.5f * (get(w, MOUTH_UPPER_UP_L) + get(w, MOUTH_UPPER_UP_R)), 0.06f, 1.05f, 1.15f);

        // 1. Vowels (A/I/U/E/O) calibrated for crisp anime lip-sync (supports both jaw-driven NeuroSync and lip-driven LAM-A2E)
        float openDrive = Math.max(jawOpen, Math.max(lowerDownAvg * 0.88f, upperUpAvg * 0.55f));
        float effectiveOpen = clamp01(openDrive * (1.0f - 0.60f * mouthClose));
        float roundedDrive = clamp01(0.55f * funnel + 0.45f * pucker);
        float vowelO = clamp01(effectiveOpen * roundedDrive * 1.30f);
        float vowelU = clamp01((pucker * 0.85f + funnel * 0.35f) * (1.0f - effectiveOpen));
        float vowelI = clamp01((stretchAvg * 0.80f + smileAvg * 0.35f) * (1.0f - 0.45f * effectiveOpen));
        float vowelE = clamp01(effectiveOpen * (0.55f * stretchAvg + 0.40f * smileAvg) * 1.25f);
        float vowelA = clamp01(effectiveOpen * 1.05f * (1.0f - roundedDrive) - 0.30f * vowelE);

        // 2. Mouth expressions
        float mouthSmileL = clamp01(smileL);
        float mouthSmileR = clamp01(smileR);
        float mouthFrown = clamp01(frownAvg);
        float mouthPout = clamp01(Math.max(cheekPuff * 0.85f, pucker * 0.50f * (1.0f - effectiveOpen)));

        // 3. Eyebrows (L/R asymmetric, vividly lifted from MetaHuman micro-motion)
        float innerUp = animeExpand(get(w, BROW_INNER_UP), 0.025f, 0.62f, 2.60f);
        float outerUpL = animeExpand(get(w, BROW_OUTER_UP_L), 0.025f, 0.62f, 2.60f);
        float outerUpR = animeExpand(get(w, BROW_OUTER_UP_R), 0.025f, 0.62f, 2.60f);
        float downL = animeExpand(get(w, BROW_DOWN_L), 0.025f, 0.62f, 2.60f);
        float downR = animeExpand(get(w, BROW_DOWN_R), 0.025f, 0.62f, 2.60f);

        float browUpL = clamp01(Math.max(outerUpL, innerUp * 0.72f));
        float browUpR = clamp01(Math.max(outerUpR, innerUp * 0.72f));
        float browDownL = clamp01(downL);
        float browDownR = clamp01(downR);
        // Classic anime worried/sad brow: high inner brow + low outer brow
        float browSadL = clamp01(innerUp * (1.0f - 0.55f * outerUpL));
        float browSadR = clamp01(innerUp * (1.0f - 0.55f * outerUpR));

        // 4. Eyes & winks
        float blinkL = get(w, EYE_BLINK_L);
        float blinkR = get(w, EYE_BLINK_R);
        float squintL = animeExpand(get(w, EYE_SQUINT_L), 0.03f, 0.68f, 2.20f);
        float squintR = animeExpand(get(w, EYE_SQUINT_R), 0.03f, 0.68f, 2.20f);
        float wideAvg = animeExpand(0.5f * (get(w, EYE_WIDE_L) + get(w, EYE_WIDE_R)), 0.03f, 0.65f, 2.40f);

        float expressionSmile = 0.5f * (animeExpand(get(w, MOUTH_SMILE_L), 0.04f, 0.65f, 2.25f)
                + animeExpand(get(w, MOUTH_SMILE_R), 0.04f, 0.65f, 2.25f));
        float eyeSmile = clamp01(Math.max(cheekSquint * 0.72f, expressionSmile * 0.42f) * (1.0f - 0.65f * wideAvg));
        float eyeSurprise = clamp01(wideAvg);
        float eyeWinkL = clamp01(blinkL);
        float eyeWinkR = clamp01(blinkR);
        float eyeHalfL = clamp01(squintL * 0.85f * (1.0f - eyeSmile));
        float eyeHalfR = clamp01(squintR * 0.85f * (1.0f - eyeSmile));

        float blushBoost = clamp01(cheekSquint * 0.50f * expressionSmile);

        // 5. Optional NeuroSync 68-dim emotion tail (61..67) -> contrast-boosted anime accents
        if (w.length >= 68) {
            float emoNeutral = get(w, EMO_NEUTRAL);
            float baseline = Math.max(0.05f, emoNeutral * 0.80f);
            float emoAngry = animeExpand(Math.max(0f, get(w, EMO_ANGRY) - baseline), 0.02f, 0.68f, 2.40f);
            float emoFearful = animeExpand(Math.max(0f, get(w, EMO_FEARFUL) - baseline), 0.02f, 0.68f, 2.40f);
            float emoHappy = animeExpand(Math.max(0f, get(w, EMO_HAPPY) - baseline), 0.02f, 0.68f, 2.40f);
            float emoSad = animeExpand(Math.max(0f, get(w, EMO_SAD) - baseline), 0.02f, 0.68f, 2.40f);
            float emoSurprised = animeExpand(Math.max(0f, get(w, EMO_SURPRISED) - baseline), 0.02f, 0.68f, 2.40f);
            float emoAngryMouth = animeExpand(Math.max(0f, get(w, EMO_ANGRY) - baseline), 0.02f, 1.05f, 1.25f);
            float emoHappyMouth = animeExpand(Math.max(0f, get(w, EMO_HAPPY) - baseline), 0.02f, 1.05f, 1.25f);
            float emoSadMouth = animeExpand(Math.max(0f, get(w, EMO_SAD) - baseline), 0.02f, 1.05f, 1.25f);
            eyeSmile = clamp01(Math.max(eyeSmile, emoHappy * 0.72f));
            mouthSmileL = clamp01(Math.max(mouthSmileL, emoHappyMouth * 0.55f));
            mouthSmileR = clamp01(Math.max(mouthSmileR, emoHappyMouth * 0.55f));
            blushBoost = clamp01(Math.max(blushBoost, emoHappy * 0.55f));
            eyeSurprise = clamp01(Math.max(eyeSurprise, emoSurprised * 0.78f));
            browUpL = clamp01(Math.max(browUpL, emoSurprised * 0.65f));
            browUpR = clamp01(Math.max(browUpR, emoSurprised * 0.65f));
            browDownL = clamp01(Math.max(browDownL, emoAngry * 0.78f));
            browDownR = clamp01(Math.max(browDownR, emoAngry * 0.78f));
            float sadFear = Math.max(emoSad, emoFearful);
            browSadL = clamp01(Math.max(browSadL, sadFear * 0.75f));
            browSadR = clamp01(Math.max(browSadR, sadFear * 0.75f));
            mouthFrown = clamp01(Math.max(mouthFrown, Math.max(emoAngryMouth, emoSadMouth) * 0.55f));
        }

        if (result == null) return new MappedFrame(vowelA, vowelI, vowelU, vowelE, vowelO,
                mouthSmileL, mouthSmileR, mouthFrown, mouthPout, browUpL, browUpR, browDownL, browDownR,
                browSadL, browSadR, eyeSmile, eyeSurprise, eyeWinkL, eyeWinkR, eyeHalfL, eyeHalfR, blushBoost);
        result.set(vowelA, vowelI, vowelU, vowelE, vowelO, mouthSmileL, mouthSmileR, mouthFrown, mouthPout,
                browUpL, browUpR, browDownL, browDownR, browSadL, browSadR, eyeSmile, eyeSurprise,
                eyeWinkL, eyeWinkR, eyeHalfL, eyeHalfR, blushBoost);
        return result;
    }

    private static float get(float[] arr, int index) {
        if (index < 0 || index >= arr.length) return 0.0f;
        return clamp01(arr[index]);
    }

    private static float animeExpand(float v, float deadzone, float gamma, float gain) {
        if (v <= deadzone) return 0.0f;
        float norm = clamp01((v - deadzone) / (1.0f - deadzone));
        return clamp01((float) Math.pow(norm, gamma) * gain);
    }

    private static float clamp01(float v) {
        return Float.isFinite(v) ? Math.max(0.0f, Math.min(1.0f, v)) : 0.0f;
    }
}
