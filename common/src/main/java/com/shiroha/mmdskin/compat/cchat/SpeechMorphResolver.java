package com.shiroha.mmdskin.compat.cchat;

import com.shiroha.mmdskin.expression.ExpressionMatchRule;
import com.shiroha.mmdskin.expression.ModelMorphCatalog;
import com.shiroha.mmdskin.semantics.MorphChannel;
import com.shiroha.mmdskin.semantics.ModelSemanticsRuntime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves and caches per-model MMD/VRM morph indices for lip-sync and multi-channel digital human expressions.
 *
 * <p>Strictly separates:
 * <ul>
 *   <li>Mouth lip-sync vowels (A/I/U/E/O)</li>
 *   <li>Mouth expression shapes (smile, asymmetric smirk L/R, frown/pout, playful cat-mouth)</li>
 *   <li>Eyebrow morphs with independent Left/Right asymmetric support (happy にこり, up, down, angry, sad)</li>
 *   <li>Eye nuance morphs (smile, gentle なごみ, half-lidded じと目, serious キリッ, surprise, shy はぅ, wink L/R, pupil shrink)</li>
 *   <li>Atmosphere morphs (blush 照れ, pale 青ざめ)</li>
 * </ul>
 *
 * <p>Empirically calibrated against Japanese MMD conventions (e.g. {@code にこり} is a happy eyebrow morph,
 * not a mouth morph; NFKC normalization unifies half-width {@code ｷﾘｯ} / {@code ｳｨﾝｸ２右}).
 */
public final class SpeechMorphResolver {
    private static final Map<Long, ResolvedMorphs> CACHE = new ConcurrentHashMap<>();
    private static final ThreadLocal<Map<ExpressionMatchRule, Integer>> SEMANTIC_INDICES = ThreadLocal.withInitial(Map::of);

    // --- 1. Mouth Lip-Sync Vowels ---
    private static final ExpressionMatchRule RULE_A = ExpressionMatchRule.of(
            List.of("あ", "あ2", "aa", "a", "口開き", "mouthopen", "openmouth", "vrc.v_aa"),
            List.of(List.of("mouth", "open"), List.of("口", "開")));
    private static final ExpressionMatchRule RULE_I = ExpressionMatchRule.of(
            List.of("い", "い1", "ii", "i", "vrc.v_ih"),
            List.of());
    private static final ExpressionMatchRule RULE_U = ExpressionMatchRule.of(
            List.of("う", "uu", "u", "vrc.v_ou"),
            List.of());
    private static final ExpressionMatchRule RULE_E = ExpressionMatchRule.of(
            List.of("え", "ee", "e", "vrc.v_e"),
            List.of());
    private static final ExpressionMatchRule RULE_O = ExpressionMatchRule.of(
            List.of("お", "oo", "o", "vrc.v_oh"),
            List.of());

    // --- 2. Mouth Expression Shapes (distinct from brow にこり and eye 笑い) ---
    private static final ExpressionMatchRule RULE_MOUTH_SMILE = ExpressionMatchRule.of(
            List.of("にやり", "ニカッ", "笑顔口1", "笑顔口2", "口角上げ", "ワ", "にやり2", "ニカッ2",
                    "mouthsmile", "smile", "微笑み", "微笑", "笑顔"),
            List.of(List.of("mouth", "smile"), List.of("口角", "上"), List.of("笑顔", "口")));
    private static final ExpressionMatchRule RULE_MOUTH_SMILE_L = ExpressionMatchRule.of(
            List.of("にやり左", "左口角", "mouthsmileleft", "mouthsmilel"),
            List.of(List.of("にやり", "左"), List.of("mouth", "smile", "left")));
    private static final ExpressionMatchRule RULE_MOUTH_SMILE_R = ExpressionMatchRule.of(
            List.of("にやり右", "右口角", "mouthsmileright", "mouthsmiler"),
            List.of(List.of("にやり", "右"), List.of("mouth", "smile", "right")));
    private static final ExpressionMatchRule RULE_MOUTH_FROWN = ExpressionMatchRule.of(
            List.of("口角下げ", "∧", "▲", "ムッ", "ぷぅ", "くいしばる", "はんっ!", "ふーん", "mouthfrown", "frown"),
            List.of(List.of("mouth", "frown"), List.of("口角", "下")));
    private static final ExpressionMatchRule RULE_MOUTH_CAT = ExpressionMatchRule.of(
            List.of("ω", "ぺろっ", "てへぺろ", "catmouth"),
            List.of());

    // --- 3. Eyebrow Morphs (Symmetric + Independent Left/Right for HAST-SEC asymmetry) ---
    private static final ExpressionMatchRule RULE_BROW_HAPPY = ExpressionMatchRule.of(
            List.of("にこり", "にっこり", "にこり2", "にこり眉", "happybrow", "browhappy", "happy", "joy"),
            List.of(List.of("brow", "happy"), List.of("眉", "笑")));
    private static final ExpressionMatchRule RULE_BROW_HAPPY_L = ExpressionMatchRule.of(
            List.of("にこり左", "にこり2左", "happybrowl", "browhappyleft"),
            List.of(List.of("にこり", "左")));
    private static final ExpressionMatchRule RULE_BROW_HAPPY_R = ExpressionMatchRule.of(
            List.of("にこり右", "にこり2右", "happybrowr", "browhappyright"),
            List.of(List.of("にこり", "右")));

    private static final ExpressionMatchRule RULE_BROW_UP = ExpressionMatchRule.of(
            List.of("上", "驚き", "上眉", "驚き眉", "眉根上げ", "raisebrow", "surprisebrow", "browup", "browinnerup"),
            List.of(List.of("brow", "raise"), List.of("eyebrow", "up"), List.of("眉", "上")));
    private static final ExpressionMatchRule RULE_BROW_UP_L = ExpressionMatchRule.of(
            List.of("上左", "驚き左", "browupl", "browouterupleft", "browupleft"),
            List.of(List.of("驚き", "左"), List.of("brow", "up", "left")));
    private static final ExpressionMatchRule RULE_BROW_UP_R = ExpressionMatchRule.of(
            List.of("上右", "驚き右", "browupr", "browouterupright", "browupright"),
            List.of(List.of("驚き", "右"), List.of("brow", "up", "right")));

    private static final ExpressionMatchRule RULE_BROW_DOWN = ExpressionMatchRule.of(
            List.of("下", "下眉", "browdown"),
            List.of(List.of("eyebrow", "down"), List.of("眉", "下")));
    private static final ExpressionMatchRule RULE_BROW_DOWN_L = ExpressionMatchRule.of(
            List.of("下左", "browdownl", "browdownleft"),
            List.of(List.of("brow", "down", "left")));
    private static final ExpressionMatchRule RULE_BROW_DOWN_R = ExpressionMatchRule.of(
            List.of("下右", "browdownr", "browdownright"),
            List.of(List.of("brow", "down", "right")));

    private static final ExpressionMatchRule RULE_BROW_ANGRY = ExpressionMatchRule.of(
            List.of("怒り", "怒り眉", "真面目", "angrybrow", "browangry", "angry", "ikari"),
            List.of(List.of("brow", "angry"), List.of("eyebrow", "angry"), List.of("眉", "怒")));
    private static final ExpressionMatchRule RULE_BROW_ANGRY_L = ExpressionMatchRule.of(
            List.of("怒り左", "真面目左", "browangryl", "browangryleft"),
            List.of(List.of("怒り", "左"), List.of("真面目", "左")));
    private static final ExpressionMatchRule RULE_BROW_ANGRY_R = ExpressionMatchRule.of(
            List.of("怒り右", "真面目右", "browangryr", "browangryright"),
            List.of(List.of("怒り", "右"), List.of("真面目", "右")));

    private static final ExpressionMatchRule RULE_BROW_SAD = ExpressionMatchRule.of(
            List.of("困る", "困り", "困る2", "悲しい", "悲しみ", "sadbrow", "browsad", "sad", "trouble"),
            List.of(List.of("brow", "sad"), List.of("eyebrow", "sad"), List.of("眉", "困"), List.of("眉", "悲")));
    private static final ExpressionMatchRule RULE_BROW_SAD_L = ExpressionMatchRule.of(
            List.of("困る左", "困る2左", "browsadl", "browsadleft"),
            List.of(List.of("困る", "左")));
    private static final ExpressionMatchRule RULE_BROW_SAD_R = ExpressionMatchRule.of(
            List.of("困る右", "困る2右", "browsadr", "browsadright"),
            List.of(List.of("困る", "右")));

    // --- 4. Eye Nuance Morphs ---
    private static final ExpressionMatchRule RULE_EYE_SMILE = ExpressionMatchRule.of(
            List.of("笑い", "笑い目", "喜び", "laugh", "eyesmile", "smileeye"),
            List.of(List.of("eye", "smile"), List.of("笑", "目")));
    private static final ExpressionMatchRule RULE_EYE_GENTLE = ExpressionMatchRule.of(
            List.of("なごみ", "柔和", "gentleeye", "softeye"),
            List.of());
    private static final ExpressionMatchRule RULE_EYE_GENTLE_L = ExpressionMatchRule.of(
            List.of("なごみ左"),
            List.of());
    private static final ExpressionMatchRule RULE_EYE_GENTLE_R = ExpressionMatchRule.of(
            List.of("なごみ右"),
            List.of());
    private static final ExpressionMatchRule RULE_EYE_HALF = ExpressionMatchRule.of(
            List.of("じと目", "ジト目", "じと目1", "じと目2", "半目", "halfeye", "jito"),
            List.of(List.of("eye", "squint")));
    private static final ExpressionMatchRule RULE_EYE_HALF_L = ExpressionMatchRule.of(
            List.of("じと目左", "ジト目左"),
            List.of());
    private static final ExpressionMatchRule RULE_EYE_HALF_R = ExpressionMatchRule.of(
            List.of("じと目右", "ジト目右"),
            List.of());
    private static final ExpressionMatchRule RULE_EYE_SERIOUS = ExpressionMatchRule.of(
            List.of("キリッ", "キリッ2", "眼力アップ", "怒り目", "serious", "seriouseye"),
            List.of(List.of("eye", "serious")));
    private static final ExpressionMatchRule RULE_EYE_SURPRISE = ExpressionMatchRule.of(
            List.of("びっくり", "見開き", "なぬ!", "なぬ！", "surprise", "surprised", "eyewide"),
            List.of(List.of("eye", "wide"), List.of("eye", "surprise")));
    private static final ExpressionMatchRule RULE_EYE_SHY = ExpressionMatchRule.of(
            List.of("はぅ", "はう", "><", "shyeye"),
            List.of());
    private static final ExpressionMatchRule RULE_EYE_WINK_L = ExpressionMatchRule.of(
            List.of("ウィンク", "ウィンク2", "ウィンク左", "wink", "winkleft", "winkl"),
            List.of(List.of("wink", "left")));
    private static final ExpressionMatchRule RULE_EYE_WINK_R = ExpressionMatchRule.of(
            List.of("ウィンク右", "ウィンク2右", "winkright", "winkr"),
            List.of(List.of("ウィンク", "右"), List.of("wink", "right")));
    private static final ExpressionMatchRule RULE_PUPIL_SMALL = ExpressionMatchRule.of(
            List.of("瞳小", "瞳孔小", "pupilsmall", "smallpupil"),
            List.of(List.of("瞳", "小")));

    // --- 5. Cheek & Atmosphere ---
    private static final ExpressionMatchRule RULE_BLUSH = ExpressionMatchRule.of(
            List.of("照れ", "頬染め", "赤面", "照れ2", "赤面2", "頬赤", "blush", "shy", "cheek"),
            List.of(List.of("cheek", "red"), List.of("頬", "赤")));
    private static final ExpressionMatchRule RULE_PALE = ExpressionMatchRule.of(
            List.of("青ざめ", "暗い顔", "ガーン", "pale", "shock"),
            List.of());

    public record ResolvedMorphs(
            // Mouth lip-sync vowels
            int mouthA,
            int mouthI,
            int mouthU,
            int mouthE,
            int mouthO,
            // Mouth expression shapes
            int mouthSmile,
            int mouthSmileL,
            int mouthSmileR,
            int mouthFrown,
            int mouthCat,
            // Brow symmetric + L/R asymmetric
            int browHappy,
            int browHappyL,
            int browHappyR,
            int browUp,
            int browUpL,
            int browUpR,
            int browDown,
            int browDownL,
            int browDownR,
            int browAngry,
            int browAngryL,
            int browAngryR,
            int browSad,
            int browSadL,
            int browSadR,
            // Eye nuance + wink + pupil
            int eyeSmile,
            int eyeGentle,
            int eyeGentleL,
            int eyeGentleR,
            int eyeHalf,
            int eyeHalfL,
            int eyeHalfR,
            int eyeSerious,
            int eyeSurprise,
            int eyeShy,
            int eyeWinkL,
            int eyeWinkR,
            int pupilSmall,
            // Cheek & atmosphere
            int blush,
            int pale) {

        public boolean hasAnyMouth() {
            return mouthA >= 0 || mouthI >= 0 || mouthU >= 0 || mouthE >= 0 || mouthO >= 0;
        }

        public boolean hasAsymmetricBrows() {
            return (browUpL >= 0 && browUpR >= 0)
                    || (browHappyL >= 0 && browHappyR >= 0)
                    || (browAngryL >= 0 && browAngryR >= 0)
                    || (browSadL >= 0 && browSadR >= 0);
        }

        /** Preferred open-eye soft smile channel (for legacy callers/tests). */
        public int softSmile() {
            if (mouthSmile >= 0) return mouthSmile;
            if (browHappy >= 0) return browHappy;
            return eyeSmile;
        }

        /** True only when the model lacks open-eye smile morphs and falls back to eye-closing 笑い. */
        public boolean smileClosesEyes() {
            return mouthSmile < 0 && browHappy < 0 && eyeSmile >= 0;
        }

        public int seriousEye() {
            return eyeSerious >= 0 ? eyeSerious : eyeHalf;
        }

        public int surpriseEye() {
            return eyeSurprise;
        }
    }

    private SpeechMorphResolver() {}

    public static ResolvedMorphs resolve(long modelHandle) {
        return CACHE.computeIfAbsent(modelHandle, handle -> {
            var semantics = ModelSemanticsRuntime.semanticsForHandle(handle);
            return resolveFromCatalog(ModelMorphCatalog.getOrCreate(handle), semantics == null ? Map.of() : semantics.mergedMorphs());
        });
    }

    public static ResolvedMorphs resolveFromCatalog(ModelMorphCatalog catalog) {
        return resolveFromCatalog(catalog, Map.of());
    }

    public static ResolvedMorphs resolveFromCatalog(ModelMorphCatalog catalog, Map<MorphChannel, String> semanticMorphs) {
        Map<ExpressionMatchRule, Integer> assigned = new java.util.IdentityHashMap<>();
        List<Integer> reserved = new ArrayList<>(40);
        for (var entry : semanticMorphs.entrySet()) {
            ExpressionMatchRule rule = ruleFor(entry.getKey()); int index = catalog.findExactIndex(entry.getValue());
            if (rule != null && index >= 0 && !reserved.contains(index)) { assigned.put(rule, index); reserved.add(index); }
        }
        SEMANTIC_INDICES.set(assigned);
        try { return resolveHeuristics(catalog, reserved); } finally { SEMANTIC_INDICES.remove(); }
    }

    private static ResolvedMorphs resolveHeuristics(ModelMorphCatalog catalog, List<Integer> used) {

        // 1. Reserve lip-sync vowels first so expression morphs never hijack A/I/U/E/O
        int a = findAndReserve(catalog, RULE_A, used);
        int i = findAndReserve(catalog, RULE_I, used);
        int u = findAndReserve(catalog, RULE_U, used);
        int e = findAndReserve(catalog, RULE_E, used);
        int o = findAndReserve(catalog, RULE_O, used);

        // 2. Reserve Brows (Symmetric + L/R) BEFORE mouthSmile so にこり stays in Brow where MMD authors put it
        int browHappy = findAndReserve(catalog, RULE_BROW_HAPPY, used);
        int browHappyL = findAndReserve(catalog, RULE_BROW_HAPPY_L, used);
        int browHappyR = findAndReserve(catalog, RULE_BROW_HAPPY_R, used);

        int browUp = findAndReserve(catalog, RULE_BROW_UP, used);
        int browUpL = findAndReserve(catalog, RULE_BROW_UP_L, used);
        int browUpR = findAndReserve(catalog, RULE_BROW_UP_R, used);

        int browDown = findAndReserve(catalog, RULE_BROW_DOWN, used);
        int browDownL = findAndReserve(catalog, RULE_BROW_DOWN_L, used);
        int browDownR = findAndReserve(catalog, RULE_BROW_DOWN_R, used);

        int browAngry = findAndReserve(catalog, RULE_BROW_ANGRY, used);
        int browAngryL = findAndReserve(catalog, RULE_BROW_ANGRY_L, used);
        int browAngryR = findAndReserve(catalog, RULE_BROW_ANGRY_R, used);

        int browSad = findAndReserve(catalog, RULE_BROW_SAD, used);
        int browSadL = findAndReserve(catalog, RULE_BROW_SAD_L, used);
        int browSadR = findAndReserve(catalog, RULE_BROW_SAD_R, used);

        // 3. Mouth expressions (distinct from vowels and brows)
        int mouthSmile = findAndReserve(catalog, RULE_MOUTH_SMILE, used);
        int mouthSmileL = findAndReserve(catalog, RULE_MOUTH_SMILE_L, used);
        int mouthSmileR = findAndReserve(catalog, RULE_MOUTH_SMILE_R, used);
        int mouthFrown = findAndReserve(catalog, RULE_MOUTH_FROWN, used);
        int mouthCat = findAndReserve(catalog, RULE_MOUTH_CAT, used);

        // 4. Eye nuance + wink + pupil
        int eyeSmile = findAndReserve(catalog, RULE_EYE_SMILE, used);
        int eyeGentle = findAndReserve(catalog, RULE_EYE_GENTLE, used);
        int eyeGentleL = findAndReserve(catalog, RULE_EYE_GENTLE_L, used);
        int eyeGentleR = findAndReserve(catalog, RULE_EYE_GENTLE_R, used);
        int eyeHalf = findAndReserve(catalog, RULE_EYE_HALF, used);
        int eyeHalfL = findAndReserve(catalog, RULE_EYE_HALF_L, used);
        int eyeHalfR = findAndReserve(catalog, RULE_EYE_HALF_R, used);
        int eyeSerious = findAndReserve(catalog, RULE_EYE_SERIOUS, used);
        int eyeSurprise = findAndReserve(catalog, RULE_EYE_SURPRISE, used);
        int eyeShy = findAndReserve(catalog, RULE_EYE_SHY, used);
        int eyeWinkL = findAndReserve(catalog, RULE_EYE_WINK_L, used);
        int eyeWinkR = findAndReserve(catalog, RULE_EYE_WINK_R, used);
        int pupilSmall = findAndReserve(catalog, RULE_PUPIL_SMALL, used);

        // 5. Cheek & atmosphere
        int blush = findAndReserve(catalog, RULE_BLUSH, used);
        int pale = findAndReserve(catalog, RULE_PALE, used);

        return new ResolvedMorphs(
                a, i, u, e, o,
                mouthSmile, mouthSmileL, mouthSmileR, mouthFrown, mouthCat,
                browHappy, browHappyL, browHappyR,
                browUp, browUpL, browUpR,
                browDown, browDownL, browDownR,
                browAngry, browAngryL, browAngryR,
                browSad, browSadL, browSadR,
                eyeSmile,
                eyeGentle, eyeGentleL, eyeGentleR,
                eyeHalf, eyeHalfL, eyeHalfR,
                eyeSerious, eyeSurprise, eyeShy,
                eyeWinkL, eyeWinkR, pupilSmall,
                blush, pale);
    }

    public static void invalidate(long modelHandle) {
        CACHE.remove(modelHandle);
    }

    public static void clear() {
        CACHE.clear();
    }

    private static int findAndReserve(ModelMorphCatalog catalog, ExpressionMatchRule rule, List<Integer> excluded) {
        Integer semantic = SEMANTIC_INDICES.get().get(rule);
        if (semantic != null) { if (!excluded.contains(semantic)) excluded.add(semantic); return semantic; }
        int idx = catalog.findBest(rule, excluded);
        if (idx >= 0) {
            excluded.add(idx);
        }
        return idx;
    }

    private static ExpressionMatchRule ruleFor(MorphChannel channel) {
        return switch (channel) {
            case VOWEL_A -> RULE_A; case VOWEL_I -> RULE_I; case VOWEL_U -> RULE_U; case VOWEL_E -> RULE_E; case VOWEL_O -> RULE_O;
            case MOUTH_SMILE -> RULE_MOUTH_SMILE; case MOUTH_SMILE_L -> RULE_MOUTH_SMILE_L; case MOUTH_SMILE_R -> RULE_MOUTH_SMILE_R; case MOUTH_FROWN -> RULE_MOUTH_FROWN; case MOUTH_CAT -> RULE_MOUTH_CAT;
            case BROW_HAPPY -> RULE_BROW_HAPPY; case BROW_HAPPY_L -> RULE_BROW_HAPPY_L; case BROW_HAPPY_R -> RULE_BROW_HAPPY_R; case BROW_UP -> RULE_BROW_UP; case BROW_UP_L -> RULE_BROW_UP_L; case BROW_UP_R -> RULE_BROW_UP_R;
            case BROW_DOWN -> RULE_BROW_DOWN; case BROW_DOWN_L -> RULE_BROW_DOWN_L; case BROW_DOWN_R -> RULE_BROW_DOWN_R; case BROW_ANGRY -> RULE_BROW_ANGRY; case BROW_ANGRY_L -> RULE_BROW_ANGRY_L; case BROW_ANGRY_R -> RULE_BROW_ANGRY_R; case BROW_SAD -> RULE_BROW_SAD; case BROW_SAD_L -> RULE_BROW_SAD_L; case BROW_SAD_R -> RULE_BROW_SAD_R;
            case EYE_SMILE -> RULE_EYE_SMILE; case EYE_GENTLE -> RULE_EYE_GENTLE; case EYE_GENTLE_L -> RULE_EYE_GENTLE_L; case EYE_GENTLE_R -> RULE_EYE_GENTLE_R; case EYE_HALF -> RULE_EYE_HALF; case EYE_HALF_L -> RULE_EYE_HALF_L; case EYE_HALF_R -> RULE_EYE_HALF_R;
            case EYE_SERIOUS -> RULE_EYE_SERIOUS; case EYE_SURPRISE -> RULE_EYE_SURPRISE; case EYE_SHY -> RULE_EYE_SHY; case EYE_WINK_L -> RULE_EYE_WINK_L; case EYE_WINK_R -> RULE_EYE_WINK_R; case PUPIL_SMALL -> RULE_PUPIL_SMALL; case BLUSH -> RULE_BLUSH; case PALE -> RULE_PALE;
            default -> null;
        };
    }
}
