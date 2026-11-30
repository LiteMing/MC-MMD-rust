package com.shiroha.mmdskin.compat.cchat;

import com.shiroha.mmdskin.bridge.runtime.NativeModelQueryPort;
import com.shiroha.mmdskin.bridge.runtime.NativeMorphPort;
import com.shiroha.mmdskin.compat.cchat.DigitalHumanFaceSolver.ArbitratedWeights;
import com.shiroha.mmdskin.compat.cchat.DigitalHumanFaceSolver.FrameInput;
import com.shiroha.mmdskin.compat.cchat.DigitalHumanFaceSolver.Phase;
import com.shiroha.mmdskin.compat.cchat.SpeechEmotionAnalyzer.MoodResult;
import com.shiroha.mmdskin.compat.cchat.SpeechEmotionAnalyzer.SpeechMood;
import com.shiroha.mmdskin.compat.cchat.SpeechEmotionAnalyzer.VowelTarget;
import com.shiroha.mmdskin.compat.cchat.SpeechMorphResolver.ResolvedMorphs;
import com.shiroha.mmdskin.expression.ModelMorphCatalog;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DigitalHumanFaceSolverTest {

    private static final long HANDLE_MIKU = 91001L;
    private static final long HANDLE_YUYUKO = 91002L;

    @AfterEach
    void cleanup() {
        ModelMorphCatalog.invalidate(HANDLE_MIKU);
        ModelMorphCatalog.invalidate(HANDLE_YUYUKO);
        ModelMorphCatalog.configureRuntimeCollaborators(NativeModelQueryPort.noop());
        SpeechMorphResolver.clear();
    }

    @Test
    void realMikuCatalogSeparatesNikoriBrowFromMouthSmileAndMatchesHalfWidthNfkc() {
        // Exact morph subset from user's WhiteRose Miku PMX
        List<String> mikuMorphs = List.of(
                "にこり", "にこり右", "にこり左", "困る", "困る右", "困る左",
                "怒り", "怒り右", "怒り左", "驚き", "驚き右", "驚き左",
                "まばたき", "ウィンク２", "ｳｨﾝｸ２右", "笑い", "ｷﾘｯ", "じと目",
                "びっくり", "はぅ", "なごみ", "瞳小",
                "あ", "い", "う", "え", "お",
                "にやり", "にやり右", "にやり左", "口角下げ", "ω",
                "頬染め", "照れ", "青ざめ"
        );
        installStubQueryPort(HANDLE_MIKU, mikuMorphs);

        ResolvedMorphs m = SpeechMorphResolver.resolve(HANDLE_MIKU);
        assertTrue(m.hasAsymmetricBrows());
        assertEquals(0, m.browHappy(), "にこり must bind to browHappy, not mouthSmile");
        assertEquals(2, m.browHappyL());
        assertEquals(1, m.browHappyR());
        assertEquals(9, m.browUp());
        assertEquals(11, m.browUpL());
        assertEquals(10, m.browUpR());
        assertEquals(27, m.mouthSmile(), "にやり should bind to mouthSmile");
        assertEquals(29, m.mouthSmileL());
        assertEquals(28, m.mouthSmileR());
        assertEquals(16, m.eyeSerious(), "NFKC must match half-width ｷﾘｯ");
        assertEquals(14, m.eyeWinkR(), "NFKC must match half-width ｳｨﾝｸ２右");
        assertEquals(20, m.eyeGentle());
        assertEquals(21, m.pupilSmall());
        assertEquals(33, m.blush());
        assertEquals(34, m.pale());
    }

    @Test
    void mouthBudgetArbitrationAttenuatesSmileDuringWideOpenVowel() {
        ArbitratedWeights w = new ArbitratedWeights();
        w.mouthA = 0.80f;
        w.mouthSmile = 0.60f;
        w.mouthSmileL = 0.50f;
        w.mouthFrown = 0.10f;

        DigitalHumanFaceSolver.arbitrate(w);

        assertTrue(w.mouthSmile < 0.30f, "Smile must be attenuated during wide 'A' vowel, got " + w.mouthSmile);
        assertTrue(w.mouthSmileL < 0.25f);
        assertEquals(0.80f, w.mouthA, 1e-4f);
    }

    @Test
    void simplexProjectionPreventsConflictingBrowsAndOpposingEyelidsFromStacking() {
        ArbitratedWeights w = new ArbitratedWeights();
        w.browAngryL = 0.70f;
        w.browUpL = 0.65f;
        w.browSadL = 0.50f;
        w.browHappyR = 0.30f; // Right side under budget, must remain untouched

        w.eyeSmile = 0.65f;
        w.eyeSurprise = 0.75f;
        w.eyeHalfL = 0.45f;
        w.eyeHalfR = 0.45f;

        DigitalHumanFaceSolver.arbitrate(w);

        float sumBrowL = w.browHappyL + w.browUpL + w.browDownL + w.browAngryL + w.browSadL;
        assertTrue(sumBrowL <= 1.001f, "Left brow sum must be <= 1.0, got " + sumBrowL);
        assertEquals(0.30f, w.browHappyR, 1e-4f, "Independent right brow should stay untouched");
        assertTrue(w.eyeSurprise < 0.35f, "eyeSurprise must yield when closing morphs are active");
        float eyeSum = w.eyeSmile + Math.max(w.eyeGentleL, w.eyeGentleR)
                + Math.max(w.eyeHalfL, w.eyeHalfR) + w.eyeSurprise + w.eyeShy
                + Math.max(w.eyeWinkL, w.eyeWinkR);
        assertTrue(eyeSum <= 1.001f, "Eyelid simplex sum must be <= 1.0, got " + eyeSum);
    }

    @Test
    void drivesAsymmetricBrowsOnSplitModelAndFoldsGracefullyOnSymmetricModel() {
        // Model A: Miku with L/R split brows
        installStubQueryPort(HANDLE_MIKU, List.of("あ", "上", "上左", "上右", "怒り", "怒り左", "怒り右", "じと目"));
        ResolvedMorphs miku = SpeechMorphResolver.resolve(HANDLE_MIKU);

        // Model B: Yuyuko with symmetric brows only
        installStubQueryPort(HANDLE_YUYUKO, List.of("あ", "上", "怒り", "じと目"));
        ResolvedMorphs yuyuko = SpeechMorphResolver.resolve(HANDLE_YUYUKO);

        DigitalHumanFaceSolver solver = new DigitalHumanFaceSolver(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        FrameInput skeptical = new FrameInput(
                Phase.SPEAKING,
                new MoodResult(SpeechMood.SKEPTICAL, 0.90f),
                VowelTarget.SILENT,
                0.0f, 0.0f, 0.0f, 0.0f,
                false, false, false, 42);
        for (int i = 0; i < 40; i++) {
            solver.step(1.0f / 60.0f, skeptical);
        }

        Map<Integer, Float> mikuWeights = new HashMap<>();
        solver.applyToModel(recordingPort(mikuWeights), HANDLE_MIKU, miku);
        float upL = mikuWeights.getOrDefault(miku.browUpL(), 0f);
        float upR = mikuWeights.getOrDefault(miku.browUpR(), 0f);
        assertTrue(Math.abs(upL - upR) > 0.10f, "Split-brow model should receive asymmetric L/R brow weights");
        assertTrue(mikuWeights.getOrDefault(miku.eyeHalf(), 0f) > 0.25f, "SKEPTICAL should engage じと目");

        Map<Integer, Float> yuyukoWeights = new HashMap<>();
        DigitalHumanFaceSolver solver2 = new DigitalHumanFaceSolver(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        for (int i = 0; i < 40; i++) {
            solver2.step(1.0f / 60.0f, skeptical);
        }
        solver2.applyToModel(recordingPort(yuyukoWeights), HANDLE_YUYUKO, yuyuko);
        assertTrue(yuyukoWeights.getOrDefault(yuyuko.browUp(), 0f) > 0.10f,
                "Symmetric-only model must gracefully fold asymmetric brow targets to symmetric morph");
    }

    @Test
    void liveStreamingMoodTransitionsMidSentenceAndIdleWarmthRespondsToProximity() {
        String multiClause = "诶？！真的吗……嘿嘿，太好了~";
        MoodResult macro = SpeechEmotionAnalyzer.analyzeMood(multiClause);

        MoodResult early = SpeechEmotionAnalyzer.analyzeLiveMood(multiClause, 5, macro);
        assertEquals(SpeechMood.SURPRISED, early.mood(), "Opening clause should register SURPRISED");

        MoodResult late = SpeechEmotionAnalyzer.analyzeLiveMood(multiClause, multiClause.length(), macro);
        assertTrue(late.mood() == SpeechMood.HAPPY || late.mood() == SpeechMood.PLAYFUL,
                "Closing clause should shift to HAPPY/PLAYFUL, got " + late.mood());

        // Proximity warmth in IDLE phase gently warms face without opening mouth
        DigitalHumanFaceSolver solver = new DigitalHumanFaceSolver(UUID.randomUUID());
        FrameInput idleClose = new FrameInput(
                Phase.IDLE, null, VowelTarget.SILENT,
                0f, 0f, 0f, 1.0f, false, false, false, 7);
        for (int i = 0; i < 45; i++) {
            solver.step(1.0f / 60.0f, idleClose);
        }
        assertTrue(solver.weights().browHappyL > 0.10f);
        assertTrue(solver.weights().mouthSmile > 0.12f);
        assertEquals(0.0f, solver.weights().mouthA, 1e-4f);

        // THINKING (CChat PENDING) creates pensive asymmetric brow & thoughtful head tilt
        FrameInput thinking = new FrameInput(
                Phase.THINKING, null, VowelTarget.SILENT,
                0f, 0f, 0f, 0f, false, false, false, 7);
        for (int i = 0; i < 45; i++) {
            solver.step(1.0f / 60.0f, thinking);
        }
        assertTrue(solver.weights().browSadL > 0.10f && solver.weights().browUpR > 0.15f);
        assertTrue(Math.abs(solver.poseOffsets().headRollRad()) > 0.03f);
    }

    private static NativeMorphPort recordingPort(Map<Integer, Float> sink) {
        return new NativeMorphPort() {
            @Override
            public void resetAllMorphs(long modelHandle) { sink.clear(); }
            @Override
            public void setMorphWeight(long modelHandle, int morphIndex, float weight) { sink.put(morphIndex, weight); }
            @Override
            public void syncGpuMorphWeights(long modelHandle) {}
            @Override
            public int applyVpdMorph(long modelHandle, String filePath) { return 0; }
        };
    }

    private static void installStubQueryPort(long expectedHandle, List<String> names) {
        NativeModelQueryPort noop = NativeModelQueryPort.noop();
        NativeModelQueryPort stub = (NativeModelQueryPort) Proxy.newProxyInstance(
                NativeModelQueryPort.class.getClassLoader(),
                new Class<?>[]{NativeModelQueryPort.class},
                (proxy, method, args) -> {
                    if ("getMorphCount".equals(method.getName()) && args != null && args.length == 1) {
                        return ((Long) args[0]) == expectedHandle ? names.size() : 0;
                    }
                    if ("getMorphName".equals(method.getName()) && args != null && args.length == 2) {
                        int idx = (Integer) args[1];
                        return (((Long) args[0]) == expectedHandle && idx >= 0 && idx < names.size()) ? names.get(idx) : "";
                    }
                    return method.invoke(noop, args);
                }
        );
        ModelMorphCatalog.configureRuntimeCollaborators(stub);
    }
}
