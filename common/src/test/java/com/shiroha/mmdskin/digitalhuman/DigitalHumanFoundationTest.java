package com.shiroha.mmdskin.digitalhuman;

import com.shiroha.mmdskin.api.DigitalHumanApi;
import com.shiroha.mmdskin.bridge.runtime.NativeModelQueryPort;
import com.shiroha.mmdskin.bridge.runtime.NativeMorphPort;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanFaceSolver.FrameInput;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanFaceSolver.Phase;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanFaceSolver.ResolvedWeights;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanMorphResolver.ResolvedMorphs;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanSpeechAnalyzer.MoodResult;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanSpeechAnalyzer.VowelTarget;
import com.shiroha.mmdskin.expression.ModelMorphCatalog;
import com.shiroha.mmdskin.semantics.MorphChannel;
import com.shiroha.mmdskin.semantics.ModelSemantics;
import com.shiroha.mmdskin.semantics.ModelSemanticsRuntime;
import com.shiroha.mmdskin.semantics.ModelSemanticsStore;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.nio.file.Path;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class DigitalHumanFoundationTest {

    @TempDir Path temp;

    private static final long HANDLE_AO_REIMU = 99001L;

    /** Exact morph list from the user's real VRM->PMX AoReimu model (55 morphs). */
    private static final List<String> AO_REIMU_MORPHS = List.of(
            "怒り", "にこり", "にこり２", "困る", "驚き",
            "まばたき", "ウィンク２", "ｳｨﾝｸ２右", "笑い", "ウィンク右", "ウィンク",
            "ｷﾘｯ", "微笑", "じと目", "びっくり", "見開き", "白目", "ハイライト消し",
            "口上2", "口下2", "にやり", "口角下げ", "ニカッ2", "口角狭め", "口角広げ",
            "ω", "▲", "ワ", "ワ2", "肌八重歯", "肌八重歯右", "肌八重歯左",
            "あ", "い", "い2", "う", "え", "え2", "お",
            "牙", "牙下", "牙上", "歯消し", "歯消し2",
            "瞳小", "瞳小2", "なぬ！", "なごみ", "はぅ",
            "頬染め", "照れ", "青ざめ", "汗", "瞳発光", "ハイライト発光"
    );

    @BeforeEach
    void setupCatalog() {
        NativeModelQueryPort stub = (NativeModelQueryPort) Proxy.newProxyInstance(
                NativeModelQueryPort.class.getClassLoader(),
                new Class<?>[]{NativeModelQueryPort.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMorphCount" -> ((Long) args[0]) == HANDLE_AO_REIMU ? AO_REIMU_MORPHS.size() : 0;
                    case "getMorphName" -> ((Long) args[0]) == HANDLE_AO_REIMU ? AO_REIMU_MORPHS.get((Integer) args[1]) : "";
                    default -> method.getReturnType().equals(boolean.class) ? false
                            : (method.getReturnType().equals(int.class) ? 0
                            : (method.getReturnType().equals(long.class) ? 0L
                            : (method.getReturnType().equals(float.class) ? 0.0f : null)));
                });
        ModelMorphCatalog.configureRuntimeCollaborators(stub);
        ModelMorphCatalog.invalidate(HANDLE_AO_REIMU);
        DigitalHumanMorphResolver.clear();
    }

    @AfterEach
    void cleanup() {
        ModelSemanticsRuntime.unbindHandle(HANDLE_AO_REIMU);
        ModelSemanticsRuntime.configureStore(null);
        ModelMorphCatalog.invalidate(HANDLE_AO_REIMU);
        ModelMorphCatalog.configureRuntimeCollaborators(NativeModelQueryPort.noop());
        DigitalHumanMorphResolver.clear();
    }

    @Test
    void resolvesAoReimuVrmPmxMorphChannelsAndRawNames() {
        ResolvedMorphs m = DigitalHumanMorphResolver.resolve(HANDLE_AO_REIMU);
        assertEquals(AO_REIMU_MORPHS.indexOf("あ"), m.vowelA());
        assertEquals(AO_REIMU_MORPHS.indexOf("い"), m.vowelI());
        assertEquals(AO_REIMU_MORPHS.indexOf("う"), m.vowelU());
        assertEquals(AO_REIMU_MORPHS.indexOf("え"), m.vowelE());
        assertEquals(AO_REIMU_MORPHS.indexOf("お"), m.vowelO());

        assertEquals(AO_REIMU_MORPHS.indexOf("にこり"), m.browHappy());
        assertEquals(AO_REIMU_MORPHS.indexOf("驚き"), m.browUp());
        assertEquals(AO_REIMU_MORPHS.indexOf("怒り"), m.browAngry());
        assertEquals(AO_REIMU_MORPHS.indexOf("困る"), m.browSad());

        assertEquals(AO_REIMU_MORPHS.indexOf("笑い"), m.eyeSmile());
        assertEquals(AO_REIMU_MORPHS.indexOf("微笑"), m.eyeGentle());
        assertEquals(AO_REIMU_MORPHS.indexOf("じと目"), m.eyeHalf());
        assertEquals(AO_REIMU_MORPHS.indexOf("ｷﾘｯ"), m.eyeSerious());
        assertEquals(AO_REIMU_MORPHS.indexOf("びっくり"), m.eyeSurprise());
        assertEquals(AO_REIMU_MORPHS.indexOf("はぅ"), m.eyeShy());
        assertEquals(AO_REIMU_MORPHS.indexOf("瞳小"), m.pupilSmall());

        assertEquals(AO_REIMU_MORPHS.indexOf("にやり"), m.mouthSmile());
        assertEquals(AO_REIMU_MORPHS.indexOf("ワ"), m.mouthGrin());
        assertEquals(AO_REIMU_MORPHS.indexOf("ω"), m.mouthCat());
        assertEquals(AO_REIMU_MORPHS.indexOf("口角下げ"), m.mouthFrown());

        assertEquals(AO_REIMU_MORPHS.indexOf("照れ"), m.blush());
        assertEquals(AO_REIMU_MORPHS.indexOf("青ざめ"), m.pale());
        assertEquals(AO_REIMU_MORPHS.indexOf("汗"), m.sweat());

        // Raw morph lookup for arbitrary model-specific morphs
        assertEquals(AO_REIMU_MORPHS.indexOf("ハイライト消し"),
                DigitalHumanMorphResolver.resolveRawMorphIndex(HANDLE_AO_REIMU, "ハイライト消し"));
        assertEquals(AO_REIMU_MORPHS.indexOf("白目"),
                DigitalHumanMorphResolver.resolveRawMorphIndex(HANDLE_AO_REIMU, "白目"));
        assertEquals(AO_REIMU_MORPHS.size(), DigitalHumanMorphResolver.listMorphNames(HANDLE_AO_REIMU).length);
    }

    @Test
    void semanticMorphNameIsReservedBeforeHeuristics() {
        var catalog = ModelMorphCatalog.getOrCreate(HANDLE_AO_REIMU);
        var mapped = DigitalHumanMorphResolver.resolveFromCatalog(catalog, Map.of(MorphChannel.EYE_SMILE, "にこり"));
        assertEquals(AO_REIMU_MORPHS.indexOf("にこり"), mapped.eyeSmile());
        assertNotEquals(mapped.eyeSmile(), mapped.browHappy());
        var invalid = DigitalHumanMorphResolver.resolveFromCatalog(catalog, Map.of(MorphChannel.EYE_SMILE, "absent"));
        assertEquals(AO_REIMU_MORPHS.indexOf("笑い"), invalid.eyeSmile());
    }

    @Test
    void semanticsChangedInvalidatesHandleMorphCache() throws Exception {
        String hash = "b".repeat(64);
        var store = new ModelSemanticsStore(temp.resolve("cache"));
        ModelSemanticsRuntime.configureStore(store);
        ModelSemanticsRuntime.bindHandle(HANDLE_AO_REIMU, "ao", hash, temp);
        store.save(new ModelSemantics(1, hash, "ao", "test", "", Map.of(),
                Map.of(MorphChannel.EYE_SMILE, "にこり"), Map.of(), Map.of(), List.of(), null));
        assertEquals(AO_REIMU_MORPHS.indexOf("にこり"), DigitalHumanMorphResolver.resolve(HANDLE_AO_REIMU).eyeSmile());
        store.save(new ModelSemantics(1, hash, "ao", "test", "", Map.of(),
                Map.of(MorphChannel.EYE_SMILE, "笑い"), Map.of(), Map.of(), List.of(), null));
        ModelSemanticsRuntime.onSemanticsChanged(hash);
        assertEquals(AO_REIMU_MORPHS.indexOf("笑い"), DigitalHumanMorphResolver.resolve(HANDLE_AO_REIMU).eyeSmile());
        ModelSemanticsRuntime.unbindHandle(HANDLE_AO_REIMU);
        ModelSemanticsRuntime.configureStore(null);
    }

    @Test
    void vividAnimeExpressionsReadClearlyWhileRespectingArbitration() {
        DigitalHumanFaceSolver solver = new DigitalHumanFaceSolver();
        // Explicit HAPPY mood even while IDLE (e.g. commanded by JEV or /mmdskin dh)
        FrameInput happyIdle = new FrameInput(
                Phase.IDLE,
                new MoodResult(DigitalHumanMood.HAPPY, 0.90f),
                true,
                VowelTarget.SILENT,
                false,
                0f, 0f, 0f, 0f,
                false, false, false,
                42, 1.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, Map.of());

        ResolvedWeights w = null;
        for (int i = 0; i < 60; i++) {
            w = solver.step(1.0f / 60.0f, happyIdle);
        }
        assertNotNull(w);
        assertTrue(w.eyeSmile >= 0.55f, "Happy eyeSmile should be vivid for anime models, got " + w.eyeSmile);
        assertTrue(w.browHappyL >= 0.55f, "Happy browHappy should be vivid, got " + w.browHappyL);
        assertTrue(w.mouthSmile >= 0.55f, "Happy mouthSmile should be vivid, got " + w.mouthSmile);

        // Arbitration holds on FLUSTERED + hurt
        FrameInput flustered = new FrameInput(
                Phase.SPEAKING,
                new MoodResult(DigitalHumanMood.FLUSTERED, 1.0f),
                true,
                new VowelTarget(0.85f, 0f, 0f, 0f, 0f, false),
                false,
                1.0f, 0.8f, 0f, 0f,
                true, false, false,
                42, 1.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, Map.of());
        for (int i = 0; i < 40; i++) {
            w = solver.step(1.0f / 60.0f, flustered);
        }
        assertTrue(w.blush >= 0.65f, "Flustered blush should be strong, got " + w.blush);
        assertTrue(w.sweat >= 0.65f, "Flustered sweat should be strong, got " + w.sweat);
        float browSumL = w.browHappyL + w.browUpL + w.browDownL + w.browAngryL + w.browSadL;
        assertTrue(browSumL <= 1.12f, "Left brow sum must stay bounded, got " + browSumL);
    }

    @Test
    void rawMorphOverridesApplySmoothlyAndReleaseToZero() {
        DigitalHumanFaceSolver solver = new DigitalHumanFaceSolver();
        ResolvedMorphs resolved = DigitalHumanMorphResolver.resolve(HANDLE_AO_REIMU);
        Map<Integer, Float> appliedWeights = new HashMap<>();
        NativeMorphPort capturePort = new NativeMorphPort() {
            @Override public void setMorphWeight(long modelHandle, int morphIndex, float weight) {
                appliedWeights.put(morphIndex, weight);
            }
            @Override public void resetAllMorphs(long modelHandle) { appliedWeights.clear(); }
            @Override public void syncGpuMorphWeights(long modelHandle) {}
            @Override public int applyVpdMorph(long modelHandle, String filePath) { return 0; }
        };

        int highlightOffIdx = AO_REIMU_MORPHS.indexOf("ハイライト消し");
        FrameInput withRaw = new FrameInput(
                Phase.IDLE, MoodResult.NEUTRAL, false, VowelTarget.SILENT, false,
                0f, 0f, 0f, 0f, false, false, false, 7, 1.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
                Map.of("ハイライト消し", 0.95f));
        for (int i = 0; i < 45; i++) {
            solver.step(1.0f / 60.0f, withRaw);
            solver.applyToModel(capturePort, HANDLE_AO_REIMU, resolved);
        }
        assertTrue(appliedWeights.getOrDefault(highlightOffIdx, 0f) > 0.85f,
                "Raw morph override should drive ハイライト消し near target");

        FrameInput cleared = new FrameInput(
                Phase.IDLE, MoodResult.NEUTRAL, false, VowelTarget.SILENT, false,
                0f, 0f, 0f, 0f, false, false, false, 7, 1.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
                Map.of());
        for (int i = 0; i < 80; i++) {
            solver.step(1.0f / 60.0f, cleared);
            solver.applyToModel(capturePort, HANDLE_AO_REIMU, resolved);
        }
        assertEquals(0.0f, appliedWeights.getOrDefault(highlightOffIdx, 0f), 0.01f,
                "Cleared raw morph override must return cleanly to 0");
    }

    @Test
    void moodAliasesAndRhinoSafeApiContracts() {
        assertEquals(DigitalHumanMood.HAPPY, DigitalHumanMood.parse("joy"));
        assertEquals(DigitalHumanMood.HAPPY, DigitalHumanMood.parse("开心"));
        assertEquals(DigitalHumanMood.SKEPTICAL, DigitalHumanMood.parse("无语"));
        assertEquals(DigitalHumanMood.PLAYFUL, DigitalHumanMood.parse("smug"));
        assertEquals(DigitalHumanMood.FLUSTERED, DigitalHumanMood.parse("慌张"));
        assertNull(DigitalHumanMood.parse("unknown_mood_xyz"));

        String[] names = DigitalHumanApi.getMoodNames();
        assertEquals(13, names.length);
        assertEquals("neutral", names[0]);

        String catalog = DigitalHumanApi.catalogJson(null);
        assertTrue(catalog.contains("\"moods\":["));
        assertTrue(catalog.contains("\"supports_gesture_weight\":true"));
    }

    @Test
    void realtimePerformanceChannelsBlendInIdleAndRespectExplicitMoodPriority() {
        DigitalHumanFaceSolver.ContinuousChannels continuous = new DigitalHumanFaceSolver.ContinuousChannels();
        continuous.active = true;
        continuous.mouthSmileL = 0.92f;
        continuous.mouthSmileR = 0.68f;
        continuous.eyeShy = 0.88f;
        continuous.browUpL = 0.74f;
        continuous.headPitchDeg = 45f;
        float[] arkitWeights = new float[52];
        arkitWeights[17] = 0.92f;
        DigitalHumanArkitMapper.MappedFrame arkit = DigitalHumanArkitMapper.map(arkitWeights);
        FrameInput realtimeIdle = new FrameInput(Phase.IDLE, MoodResult.NEUTRAL, false,
                VowelTarget.SILENT, false, 0f, 0f, 0f, 0f, false, false, false, 11, 1f,
                0f, 0f, 0f, 0f, 0f, 0f, 0f, Map.of(), arkit, 0f, 0f, false, continuous);
        DigitalHumanFaceSolver solver = new DigitalHumanFaceSolver();
        ResolvedWeights output = null;
        for (int i = 0; i < 60; i++) output = solver.step(1f / 60f, realtimeIdle);
        assertNotNull(output);
        assertTrue(output.eyeShy > 0.75f, "A non-speaking realtime frame must keep driving continuous emotion channels");
        assertTrue(output.mouthSmileL > 0.2f, "ARKit mouth opening shares the existing expression budget");
        assertTrue(output.vowelA > 0.1f, "ARKit mouth motion remains active during an IDLE emotion afterglow");
        assertTrue(output.mouthSmileL <= 1f && output.eyeShy <= 1f,
                "Continuous channels still pass through anatomical arbitration");
        assertTrue(Math.abs(solver.poseOffsets().headPitchRad()) < 0.5f,
                "Semantic degree offsets are clamped before entering the pose spring");

        DigitalHumanFaceSolver.ContinuousChannels overridden = new DigitalHumanFaceSolver.ContinuousChannels();
        overridden.active = true;
        overridden.eyeShy = 1f;
        FrameInput explicitMood = new FrameInput(Phase.IDLE, new MoodResult(DigitalHumanMood.HAPPY, 0.9f), true,
                VowelTarget.SILENT, false, 0f, 0f, 0f, 0f, false, false, false, 12, 1f,
                0f, 0f, 0f, 0f, 0f, 0f, 0f, Map.of(), null, 0f, 0f, false, overridden);
        DigitalHumanFaceSolver explicitSolver = new DigitalHumanFaceSolver();
        for (int i = 0; i < 60; i++) output = explicitSolver.step(1f / 60f, explicitMood);
        assertEquals(0f, output.eyeShy, 0.01f, "Explicit moods retain priority over realtime channels");

        float[] malformedArkit = new float[52];
        malformedArkit[17] = Float.NaN;
        assertEquals(0f, DigitalHumanArkitMapper.map(malformedArkit).vowelA(), 0f,
                "Non-finite external weights are sanitized before they reach face springs");
    }

    @Test
    void automaticMoodRestoresEyesAndHeadWithoutChangingRealtimeMouth() {
        var realtime = new DigitalHumanFaceSolver.ContinuousChannels();
        realtime.active = true;
        realtime.speaking = true;
        float[] weights = new float[52];
        weights[17] = 0.95f;
        weights[19] = 1f;
        weights[20] = 1f;
        var arkit = DigitalHumanArkitMapper.map(weights);
        var neutral = new DigitalHumanFaceSolver();
        var curious = new DigitalHumanFaceSolver();
        var neutralInput = new FrameInput(Phase.SPEAKING, MoodResult.NEUTRAL, false,
                VowelTarget.SILENT, false, 0f, 0f, 0f, 0f, false, false, false, 11, 1f,
                0f, 0f, 0f, 0f, 0f, 0f, 0f, Map.of(), arkit, 0f, 0f, false, realtime);
        var curiousInput = new FrameInput(Phase.SPEAKING, new MoodResult(DigitalHumanMood.CURIOUS, 0.9f), false,
                VowelTarget.SILENT, false, 0f, 0f, 0f, 0f, false, false, false, 11, 1f,
                0f, 0f, 0f, 0f, 0f, 0f, 0f, Map.of(), arkit, 0f, 0f, false, realtime);
        for (int i = 0; i < 60; i++) {
            neutral.step(1f / 60f, neutralInput);
            curious.step(1f / 60f, curiousInput);
        }
        var baseline = neutral.currentWeights();
        var expression = curious.currentWeights();
        assertTrue(expression.browUpR > baseline.browUpR + 0.2f);
        assertTrue(expression.eyeSurprise > baseline.eyeSurprise + 0.2f);
        assertTrue(Math.abs(curious.poseOffsets().headRollRad() - neutral.poseOffsets().headRollRad()) > 0.015f);
        assertEquals(baseline.vowelO, expression.vowelO);
        assertEquals(baseline.vowelU, expression.vowelU);
        assertEquals(baseline.vowelA, expression.vowelA);
        assertEquals(baseline.mouthSmile, expression.mouthSmile);
        assertTrue(expression.vowelO > 0.85f);
    }

    @Test
    void vocalAccentRequiresAnActiveTaggedMood() {
        DigitalHumanFaceSolver.ContinuousChannels neutral = new DigitalHumanFaceSolver.ContinuousChannels();
        neutral.active = true;
        neutral.speaking = true;
        neutral.vocalEnergy = 1f;
        DigitalHumanFaceSolver neutralSolver = new DigitalHumanFaceSolver();
        ResolvedWeights output = null;
        FrameInput neutralSpeech = new FrameInput(Phase.IDLE, MoodResult.NEUTRAL, false,
                VowelTarget.SILENT, false, 0f, 0f, 0f, 0f, false, false, false, 13, 1f,
                0f, 0f, 0f, 0f, 0f, 0f, 0f, Map.of(), null, 0f, 0f, false, neutral);
        for (int i = 0; i < 60; i++) output = neutralSolver.step(1f / 60f, neutralSpeech);
        assertEquals(0f, output.eyeSurprise, 0.001f);
        assertEquals(0f, output.browUpL, 0.001f);

        neutral.moodIntensity = 0.8f;
        DigitalHumanFaceSolver taggedSolver = new DigitalHumanFaceSolver();
        for (int i = 0; i < 60; i++) output = taggedSolver.step(1f / 60f, neutralSpeech);
        assertTrue(output.eyeSurprise > 0.05f);
        assertTrue(output.browUpL > 0.05f);
    }

    @Test
    void silentRealtimeAfterglowStaysIdleAndTtlExpiresWithoutSpeechFallback() {
        assertFalse(DigitalHumanClientController.resolveSpeaking(true, false, true, true, true, true),
                "An active silent afterglow must hold IDLE even if stale speech or ARKit sources exist");
        assertTrue(DigitalHumanClientController.resolveSpeaking(true, true, false, false, false, false));
        assertTrue(DigitalHumanClientController.resolveSpeaking(false, false, false, true, false, false),
                "Legacy callers retain their speaking sources without a realtime frame");
        assertEquals(0f, DigitalHumanClientController.decrementRealtimeTtl(0.03f, 0.05f));
        assertEquals(0.15f, DigitalHumanClientController.decrementRealtimeTtl(0.20f, 0.05f), 0.0001f);
        assertFalse(DigitalHumanClientController.shouldUseIdleAmbient(true, false, false, false, true),
                "Realtime afterglow must not acquire proximity warmth or environmental smiles");
        assertTrue(DigitalHumanClientController.shouldUseIdleAmbient(true, false, false, false, false));
        assertEquals(0.82f, DigitalHumanClientController.resolveRealtimeSpeechEnergy(true, true, 0.82f, 0f));
        assertEquals(0f, DigitalHumanClientController.resolveRealtimeSpeechEnergy(true, false, 0.82f, 0f));
    }

    @Test
    void continuousChannelsRespectExpressionScaleAndMouthArbitrationIncludesSplitSmiles() {
        DigitalHumanFaceSolver.ContinuousChannels continuous = new DigitalHumanFaceSolver.ContinuousChannels();
        continuous.active = true;
        continuous.mouthSmileL = 0.8f;
        continuous.mouthSmileR = 0.8f;
        continuous.mouthGrin = 0.75f;
        continuous.mouthFrown = 0.75f;
        continuous.browHappyL = 0.8f;
        FrameInput scaled = new FrameInput(Phase.IDLE, MoodResult.NEUTRAL, false, VowelTarget.SILENT,
                false, 0f, 0f, 0f, 0f, false, false, false, 13, 0.5f, 0f, 0f,
                0f, 0f, 0f, 0f, 0f, Map.of(), null, 0f, 0f, false, continuous);
        DigitalHumanFaceSolver solver = new DigitalHumanFaceSolver();
        ResolvedWeights weights = null;
        for (int i = 0; i < 60; i++) weights = solver.step(1f / 60f, scaled);
        assertNotNull(weights);
        assertTrue(weights.browHappyL <= 0.51f, "Continuous expressions follow expressionScale");
        assertTrue(Math.max(weights.mouthSmile, (weights.mouthSmileL + weights.mouthSmileR) * 0.5f)
                + weights.mouthGrin + weights.mouthCat + weights.mouthFrown + weights.mouthPout <= 1.06f);

        ResolvedWeights direct = new ResolvedWeights();
        direct.mouthSmileL = 0.9f; direct.mouthSmileR = 0.9f;
        direct.mouthGrin = 0.7f; direct.mouthFrown = 0.7f;
        DigitalHumanFaceSolver.arbitrate(direct);
        assertTrue(Math.max(direct.mouthSmile, (direct.mouthSmileL + direct.mouthSmileR) * 0.5f)
                + direct.mouthGrin + direct.mouthCat + direct.mouthFrown + direct.mouthPout <= 1.051f);
    }

    @Test
    void digitalHumanActionNetworkRoundTrip() {
        UUID id = UUID.randomUUID();
        DigitalHumanAction original = DigitalHumanAction.playGesture(id, "挥手", 0.55f, true, 0.25f, 4.5f, "jev:turn1");
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        original.encode(buf);
        DigitalHumanAction decoded = DigitalHumanAction.decode(buf);
        assertEquals(original, decoded);
    }

    @Test
    void moodTimelineParsesDemoAndAdvancesKeyframes() {
        DigitalHumanMoodTimeline tl = DigitalHumanMoodTimeline.parse("demo", 0f);
        assertNotNull(tl);
        assertEquals(4, tl.keyframes().size());
        assertEquals(DigitalHumanMood.SURPRISED, tl.keyframeAt(tl.activeIndexAt(0.1f)).mood());
        var second = tl.keyframeAt(tl.activeIndexAt(2.0f));
        assertEquals(DigitalHumanMood.SHY, second.mood());
        assertEquals(1, second.extraMorphs().size());
        assertEquals("照れ", second.extraMorphs().get(0).name());
        var third = tl.keyframeAt(tl.activeIndexAt(3.8f));
        assertEquals(DigitalHumanMood.PLAYFUL, third.mood());
        assertTrue(third.triggerWinkRight());
        assertEquals(DigitalHumanMood.HAPPY, tl.keyframeAt(tl.activeIndexAt(5.5f)).mood());
    }

    @Test
    void neuroSyncArkit68MapsToCrispMmdVowelsAndExpressions() {
        float[] frame68 = new float[68];
        frame68[DigitalHumanArkitMapper.JAW_OPEN] = 0.85f;
        frame68[DigitalHumanArkitMapper.MOUTH_SMILE_L] = 0.70f;
        frame68[DigitalHumanArkitMapper.MOUTH_SMILE_R] = 0.70f;
        frame68[DigitalHumanArkitMapper.BROW_INNER_UP] = 0.75f;
        frame68[DigitalHumanArkitMapper.EYE_WIDE_L] = 0.80f;
        frame68[DigitalHumanArkitMapper.EYE_WIDE_R] = 0.80f;
        frame68[DigitalHumanArkitMapper.CHEEK_SQUINT_L] = 0.65f;
        frame68[DigitalHumanArkitMapper.CHEEK_SQUINT_R] = 0.65f;

        DigitalHumanArkitMapper.MappedFrame mapped = DigitalHumanArkitMapper.map(frame68);
        assertTrue(mapped.vowelA() > 0.50f, "jawOpen should open vowelA, got " + mapped.vowelA());
        assertTrue(mapped.mouthSmileL() > 0.65f);
        assertTrue(mapped.browSadL() > 0.65f, "inner brow up should raise worried/sad brow");
        assertTrue(mapped.eyeSurprise() > 0.75f, "eyeWide should drive eyeSurprise");

        DigitalHumanFaceSolver solver = new DigitalHumanFaceSolver();
        FrameInput fi = new FrameInput(
                Phase.IDLE, MoodResult.NEUTRAL, false, VowelTarget.SILENT, false,
                0f, 0f, 0f, 0f, false, false, false, 11, 1.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
                java.util.Map.of(), mapped);
        ResolvedWeights out = null;
        for (int i = 0; i < 30; i++) {
            out = solver.step(1.0f / 60.0f, fi);
        }
        assertNotNull(out);
        assertTrue(out.vowelA > 0.45f, "ARKit frame should drive solver vowelA, got " + out.vowelA);
        assertTrue(out.eyeSurprise > 0.40f, "ARKit frame should drive solver eyeSurprise, got " + out.eyeSurprise);
    }

    @Test
    void moderateArkitMouthWeightsStayNaturalAndRespectExpressionScale() {
        float[] moderateFrame = new float[52];
        moderateFrame[DigitalHumanArkitMapper.JAW_OPEN] = 0.20f;
        moderateFrame[DigitalHumanArkitMapper.MOUTH_SMILE_L] = 0.20f;
        moderateFrame[DigitalHumanArkitMapper.MOUTH_SMILE_R] = 0.20f;
        DigitalHumanArkitMapper.MappedFrame mapped = DigitalHumanArkitMapper.map(moderateFrame);

        assertTrue(mapped.vowelA() < 0.30f, "Moderate jaw input must not become a wide-open vowel");
        assertTrue(mapped.mouthSmileL() < 0.25f && mapped.mouthSmileR() < 0.25f,
                "Moderate smile input must remain a subtle mouth-corner motion");

        FrameInput fullScale = new FrameInput(Phase.IDLE, MoodResult.NEUTRAL, false, VowelTarget.SILENT,
                false, 0f, 0f, 0f, 0f, false, false, false, 17, 1.0f, 0f, 0f,
                0f, 0f, 0f, 0f, 0f, java.util.Map.of(), mapped);
        FrameInput halfScale = new FrameInput(Phase.IDLE, MoodResult.NEUTRAL, false, VowelTarget.SILENT,
                false, 0f, 0f, 0f, 0f, false, false, false, 17, 0.5f, 0f, 0f,
                0f, 0f, 0f, 0f, 0f, java.util.Map.of(), mapped);
        DigitalHumanFaceSolver fullSolver = new DigitalHumanFaceSolver();
        DigitalHumanFaceSolver halfSolver = new DigitalHumanFaceSolver();
        ResolvedWeights full = null;
        ResolvedWeights half = null;
        for (int i = 0; i < 90; i++) {
            full = fullSolver.step(1f / 60f, fullScale);
            half = halfSolver.step(1f / 60f, halfScale);
        }
        assertNotNull(full);
        assertNotNull(half);
        assertEquals(full.vowelA * 0.5f, half.vowelA, 0.015f,
                "ARKit vowel motion must respect expressionScale");
    }

    @Test
    void roundedArkitMouthSelectsOpenOOverClosedUAndCapsCombinedVowels() {
        float[] roundedFrame = new float[52];
        roundedFrame[DigitalHumanArkitMapper.JAW_OPEN] = 0.80f;
        roundedFrame[DigitalHumanArkitMapper.MOUTH_FUNNEL] = 0.80f;
        roundedFrame[DigitalHumanArkitMapper.MOUTH_PUCKER] = 0.80f;
        DigitalHumanArkitMapper.MappedFrame mapped = DigitalHumanArkitMapper.map(roundedFrame);
        assertTrue(mapped.vowelO() > 0.75f, "An open rounded source should select vowelO");
        assertTrue(mapped.vowelO() > mapped.vowelU(), "Open O should not stack with closed U");
        assertTrue(mapped.vowelU() < 0.05f, "Closed U should fade as jaw opening reaches its maximum");
        assertTrue(mapped.vowelA() < 0.15f, "Rounded articulation should suppress the wide A shape");

        DigitalHumanFaceSolver.ResolvedWeights weights = new DigitalHumanFaceSolver.ResolvedWeights();
        weights.vowelA = 0.72f;
        weights.vowelI = 0.48f;
        weights.vowelU = 0.64f;
        weights.vowelE = 0.52f;
        weights.vowelO = 0.82f;
        DigitalHumanFaceSolver.arbitrate(weights);
        float total = weights.vowelA + weights.vowelI + weights.vowelU + weights.vowelE + weights.vowelO;
        assertEquals(1.15f, total, 0.001f, "Vowel morphs share a bounded mouth-motion budget");
    }

    @Test
    void neuroSyncEmotionTailAndMouthClosureOverrideTextFallback() {
        float[] happyClosed = new float[68];
        happyClosed[DigitalHumanArkitMapper.EMO_HAPPY] = 0.90f;
        DigitalHumanArkitMapper.MappedFrame mapped = DigitalHumanArkitMapper.map(happyClosed);
        assertTrue(mapped.eyeSmile() > 0.45f, "NeuroSync Happy emotion should boost eyeSmile");
        assertTrue(mapped.blushBoost() > 0.30f, "NeuroSync Happy emotion should boost blush");
        assertEquals(0.0f, mapped.vowelA(), 1e-4f);

        // Even if text speech analyzer thinks a loud vowel 'A' is active, closed NeuroSync frame must close mouth!
        DigitalHumanFaceSolver solver = new DigitalHumanFaceSolver();
        VowelTarget loudTextA = new VowelTarget(0.95f, 0f, 0f, 0f, 0f, false);
        FrameInput fi = new FrameInput(
                Phase.SPEAKING, MoodResult.NEUTRAL, false, loudTextA, false,
                1.0f, 0.5f, 0f, 0f, false, false, false, 11, 1.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
                java.util.Map.of(), mapped);
        ResolvedWeights out = null;
        for (int i = 0; i < 30; i++) {
            out = solver.step(1.0f / 60.0f, fi);
        }
        assertNotNull(out);
        assertTrue(out.vowelA < 0.05f, "Closed NeuroSync mouth must override text vowel fallback, got " + out.vowelA);
        assertTrue(out.eyeSmile > 0.35f, "NeuroSync Happy emotion should appear on solver eyeSmile, got " + out.eyeSmile);
    }

    @Test
    void selectsBuiltInDefaultAnimTalkGesturesAndRespectsVoicePacing() {
        var defaultAnims = java.util.Set.of(
                "talk_explain", "talk_left", "talk_both", "talk_think", "talk_emphatic", "wave");

        String neutralFirst = DigitalHumanClientController.selectAutoGestureClip(
                false, MoodResult.NEUTRAL, 0.2f, 100, 0, "", defaultAnims::contains);
        assertNotNull(neutralFirst);
        assertTrue(defaultAnims.contains(neutralFirst), "Must resolve real DefaultAnim clip, got " + neutralFirst);

        String neutralSecond = DigitalHumanClientController.selectAutoGestureClip(
                false, MoodResult.NEUTRAL, 0.2f, 100, 1, neutralFirst, defaultAnims::contains);
        assertNotNull(neutralSecond);
        assertNotEquals(neutralFirst, neutralSecond, "Consecutive cycle should vary gesture clip");

        String thinkingClip = DigitalHumanClientController.selectAutoGestureClip(
                true, MoodResult.NEUTRAL, 0.0f, 7, 0, "", defaultAnims::contains);
        assertTrue("talk_think".equals(thinkingClip) || "talk_left".equals(thinkingClip),
                "Thinking should pick talk_think/talk_left, got " + thinkingClip);

        // High vocal emphasis steers neutral speech into emphatic pool
        String emphaticClip = DigitalHumanClientController.selectAutoGestureClip(
                false, MoodResult.NEUTRAL, 0.85f, 0, 0, "", defaultAnims::contains);
        assertEquals("talk_emphatic", emphaticClip);

        // Wave should not trigger on mid-conversation cycles (cycle > 0)
        for (int seed = 0; seed < 12; seed++) {
            String midHappy = DigitalHumanClientController.selectAutoGestureClip(
                    false, new MoodResult(DigitalHumanMood.HAPPY, 0.9f), 0.2f, seed, 2, "", defaultAnims::contains);
            assertNotEquals("wave", midHappy, "Mid-conversation happy cycle should not replay wave");
        }

        // Voice-paced weights relax during pauses and boost on emphatic vocalization
        float activeEmph = DigitalHumanClientController.computeTargetGestureWeight(false, 0.9f, 0.8f, 0.0f, 1.0f);
        float activeCalm = DigitalHumanClientController.computeTargetGestureWeight(false, 0.2f, 0.0f, 0.0f, 1.0f);
        float paused = DigitalHumanClientController.computeTargetGestureWeight(false, 0.02f, 0.0f, 0.45f, 1.0f);
        float thinking = DigitalHumanClientController.computeTargetGestureWeight(true, 0.0f, 0.0f, 0.0f, 1.0f);
        assertTrue(activeEmph > activeCalm && activeCalm > paused,
                "Expected activeEmph > activeCalm > paused, got " + activeEmph + ", " + activeCalm + ", " + paused);
        assertEquals(0.36f, paused, 1e-4f);
        assertEquals(0.62f, thinking, 1e-4f);
    }

    @Test
    void idleLivingPresenceProducesSubtleBoundedMotionAndAmbientExpressions() {
        DigitalHumanFaceSolver solverA = new DigitalHumanFaceSolver();
        DigitalHumanFaceSolver solverB = new DigitalHumanFaceSolver();

        FrameInput idleRain = new FrameInput(
                Phase.IDLE, MoodResult.NEUTRAL, false, VowelTarget.SILENT, false,
                0f, 0f, 0f, 0f, false, false, false, 17, 1.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
                Map.of(), null, 1.0f, 0.0f, false);
        FrameInput idleOtherSeed = new FrameInput(
                Phase.IDLE, MoodResult.NEUTRAL, false, VowelTarget.SILENT, false,
                0f, 0f, 0f, 0f, false, false, false, 99, 1.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
                Map.of(), null, 0.0f, 0.85f, false);

        float maxEyeYawAbs = 0f;
        float maxHeadRollAbs = 0f;
        ResolvedWeights rainOut = null;
        ResolvedWeights nightOut = null;
        for (int i = 0; i < 360; i++) { // 6 seconds at 60fps
            rainOut = solverA.step(1.0f / 60.0f, idleRain);
            nightOut = solverB.step(1.0f / 60.0f, idleOtherSeed);
            maxEyeYawAbs = Math.max(maxEyeYawAbs, Math.abs(solverA.poseOffsets().eyeYawRad()));
            maxHeadRollAbs = Math.max(maxHeadRollAbs, Math.abs(solverA.poseOffsets().headRollRad()));
        }
        assertNotNull(rainOut);
        assertNotNull(nightOut);
        assertTrue(maxEyeYawAbs > 0.02f && maxEyeYawAbs < 0.16f,
                "Idle gaze wander should be visible yet subtle, got " + maxEyeYawAbs);
        assertTrue(maxHeadRollAbs > 0.01f && maxHeadRollAbs < 0.12f,
                "Idle poise roll should be subtle, got " + maxHeadRollAbs);
        assertTrue(rainOut.browSadL > 0.10f && rainOut.browSadL < 0.30f,
                "Rain outdoors should add subtle browSad, got " + rainOut.browSadL);
        assertTrue(nightOut.eyeHalfL > 0.10f && nightOut.eyeHalfL < 0.30f,
                "Late-night calm idle should add subtle relaxed eyeHalf, got " + nightOut.eyeHalfL);

        // Eating/using item adds gentle content smile
        DigitalHumanFaceSolver eatingSolver = new DigitalHumanFaceSolver();
        FrameInput eating = new FrameInput(
                Phase.IDLE, MoodResult.NEUTRAL, false, VowelTarget.SILENT, false,
                0f, 0f, 0f, 0f, false, false, false, 5, 1.0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
                Map.of(), null, 0.0f, 0.0f, true);
        ResolvedWeights eatOut = null;
        for (int i = 0; i < 45; i++) {
            eatOut = eatingSolver.step(1.0f / 60.0f, eating);
        }
        assertNotNull(eatOut);
        assertTrue(eatOut.eyeGentleL > 0.20f && eatOut.mouthSmile > 0.18f,
                "Using/eating item should show gentle content expression");
    }
}
