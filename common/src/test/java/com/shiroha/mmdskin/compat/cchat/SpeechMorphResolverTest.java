package com.shiroha.mmdskin.compat.cchat;

import com.shiroha.mmdskin.bridge.runtime.NativeModelQueryPort;
import com.shiroha.mmdskin.compat.cchat.SpeechMorphResolver.ResolvedMorphs;
import com.shiroha.mmdskin.expression.ModelMorphCatalog;
import com.shiroha.mmdskin.semantics.MorphChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SpeechMorphResolverTest {

    private static final long HANDLE_FULL = 90001L;
    private static final long HANDLE_CLOSED_ONLY = 90002L;

    @AfterEach
    void cleanup() {
        ModelMorphCatalog.invalidate(HANDLE_FULL);
        ModelMorphCatalog.invalidate(HANDLE_CLOSED_ONLY);
        ModelMorphCatalog.configureRuntimeCollaborators(NativeModelQueryPort.noop());
        SpeechMorphResolver.clear();
    }

    @Test
    void resolvesStandardJapaneseMorphsAndPrefersOpenEyeSmile() {
        List<String> morphNames = List.of(
                "まばたき", // 0
                "笑い",     // 1 (eye-closing)
                "あ",       // 2
                "い",       // 3
                "う",       // 4
                "え",       // 5
                "お",       // 6
                "にこり",   // 7 (open-eye soft smile)
                "照れ",     // 8
                "上",       // 9
                "怒り",     // 10
                "困る",     // 11
                "ジト目",   // 12
                "びっくり"  // 13
        );
        installStubQueryPort(HANDLE_FULL, morphNames);

        ResolvedMorphs m = SpeechMorphResolver.resolve(HANDLE_FULL);
        assertTrue(m.hasAnyMouth());
        assertEquals(2, m.mouthA());
        assertEquals(3, m.mouthI());
        assertEquals(4, m.mouthU());
        assertEquals(5, m.mouthE());
        assertEquals(6, m.mouthO());
        assertEquals(7, m.softSmile());
        assertFalse(m.smileClosesEyes());
        assertEquals(8, m.blush());
        assertEquals(9, m.browUp());
        assertEquals(10, m.browAngry());
        assertEquals(11, m.browSad());
        assertEquals(12, m.seriousEye());
        assertEquals(13, m.surpriseEye());

        // Mouth morphs must be completely disjoint from expression morphs
        Set<Integer> mouthSet = Set.of(m.mouthA(), m.mouthI(), m.mouthU(), m.mouthE(), m.mouthO());
        assertFalse(mouthSet.contains(m.softSmile()));
        assertFalse(mouthSet.contains(m.blush()));
        assertFalse(mouthSet.contains(m.browUp()));
        assertFalse(mouthSet.contains(m.browAngry()));
        assertFalse(mouthSet.contains(m.browSad()));
        assertFalse(mouthSet.contains(m.seriousEye()));
        assertFalse(mouthSet.contains(m.surpriseEye()));
    }

    @Test
    void flagsClosedEyeSmileWhenOnlyWaraiExists() {
        List<String> morphNames = List.of("vrc.v_aa", "vrc.v_oh", "笑い", "blush");
        installStubQueryPort(HANDLE_CLOSED_ONLY, morphNames);

        ResolvedMorphs m = SpeechMorphResolver.resolve(HANDLE_CLOSED_ONLY);
        assertEquals(0, m.mouthA());
        assertEquals(1, m.mouthO());
        assertEquals(2, m.softSmile());
        assertTrue(m.smileClosesEyes());
        assertEquals(3, m.blush());
    }

    @Test
    void semanticEyeSmileIsReservedBeforeBrowHeuristics() {
        long handle = 90003L;
        installStubQueryPort(handle, List.of("にっこり", "にこり"));
        var result = SpeechMorphResolver.resolveFromCatalog(ModelMorphCatalog.getOrCreate(handle),
                java.util.Map.of(MorphChannel.EYE_SMILE, "にっこり"));
        assertEquals(0, result.eyeSmile());
        assertNotEquals(0, result.browHappy());
        ModelMorphCatalog.invalidate(handle);
    }

    private static void installStubQueryPort(long expectedHandle, List<String> names) {
        NativeModelQueryPort noop = NativeModelQueryPort.noop();
        NativeModelQueryPort stub = (NativeModelQueryPort) Proxy.newProxyInstance(
                NativeModelQueryPort.class.getClassLoader(),
                new Class<?>[]{NativeModelQueryPort.class},
                (proxy, method, args) -> {
                    if ("getMorphCount".equals(method.getName()) && args != null && args.length == 1) {
                        long handle = (Long) args[0];
                        return handle == expectedHandle ? names.size() : 0;
                    }
                    if ("getMorphName".equals(method.getName()) && args != null && args.length == 2) {
                        long handle = (Long) args[0];
                        int idx = (Integer) args[1];
                        return (handle == expectedHandle && idx >= 0 && idx < names.size()) ? names.get(idx) : "";
                    }
                    return method.invoke(noop, args);
                }
        );
        ModelMorphCatalog.configureRuntimeCollaborators(stub);
    }
}
