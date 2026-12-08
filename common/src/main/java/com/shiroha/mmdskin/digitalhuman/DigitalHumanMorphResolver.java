package com.shiroha.mmdskin.digitalhuman;

import com.shiroha.mmdskin.expression.ExpressionMatchRule;
import com.shiroha.mmdskin.expression.ModelMorphCatalog;
import com.shiroha.mmdskin.expression.ModelMorphCatalog.MorphEntry;
import com.shiroha.mmdskin.semantics.MorphChannel;
import com.shiroha.mmdskin.semantics.ModelSemanticsRuntime;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves 37 verified PMX/VRM facial morph channels plus arbitrary raw morph names
 * from a model's {@link ModelMorphCatalog}.
 *
 * Calibrated against real community PMX & VRM-converted PMX rigs (e.g. TDA/WhiteRose Miku,
 * Yuyuko, Keqing, Sakuya, AoReimu VRM->PMX):
 * - {@code にこり} / {@code にこり２} are brow morphs, never mouth morphs.
 * - Supports VRM-converted PMX morphs like {@code 微笑}, {@code 驚き}, {@code 口角下げ},
 *   {@code ニカッ2}, {@code なぬ！}, {@code 汗}, {@code ハイライト消し}.
 */
public final class DigitalHumanMorphResolver {
    private static final Map<Long, ResolvedMorphs> CACHE = new ConcurrentHashMap<>();
    private static final ThreadLocal<Map<ExpressionMatchRule, Integer>> SEMANTIC_INDICES = ThreadLocal.withInitial(Map::of);

    // --- 1. Mouth Vowels (5) ---
    private static final ExpressionMatchRule VOWEL_A = ExpressionMatchRule.of(
            List.of("あ", "あ2", "あ２", "aa", "a", "mouth_a", "口開き", "mouthopen", "openmouth", "vrc.v_aa"),
            List.of(List.of("mouth", "open"), List.of("口", "開")));
    private static final ExpressionMatchRule VOWEL_I = ExpressionMatchRule.of(
            List.of("い", "い1", "い2", "い２", "ii", "i", "ih", "mouth_i", "vrc.v_ih"),
            List.of());
    private static final ExpressionMatchRule VOWEL_U = ExpressionMatchRule.of(
            List.of("う", "う2", "う２", "uu", "u", "ou", "mouth_u", "vrc.v_ou"),
            List.of());
    private static final ExpressionMatchRule VOWEL_E = ExpressionMatchRule.of(
            List.of("え", "え2", "え２", "ee", "e", "eh", "mouth_e", "vrc.v_eh"),
            List.of());
    private static final ExpressionMatchRule VOWEL_O = ExpressionMatchRule.of(
            List.of("お", "お2", "お２", "oo", "o", "oh", "mouth_o", "vrc.v_oh"),
            List.of());

    // --- 2. Mouth Expressions (7) ---
    private static final ExpressionMatchRule MOUTH_SMILE = ExpressionMatchRule.of(
            List.of("にやり", "笑顔＿口＿1", "笑顔＿口＿2", "笑顔口", "口角上げ", "口角広げ", "にやり2", "口笑",
                    "smile", "mouth_smile", "happy_mouth", "fun"),
            List.of(List.of("口角", "上"), List.of("口角", "広"), List.of("笑顔", "口"), List.of("mouth", "smile")));
    private static final ExpressionMatchRule MOUTH_GRIN = ExpressionMatchRule.of(
            List.of("ワ", "ワ2", "ニカッ", "ニカッ2", "ニカッ２", "にやっと", "口大笑", "笑顔＿口＿2", "grin", "happy"),
            List.of(List.of("ニカッ"), List.of("大笑", "口")));
    private static final ExpressionMatchRule MOUTH_CAT = ExpressionMatchRule.of(
            List.of("ω", "ω□", "猫口", "ねこくち", "ぺろっ", "ぺろ", "にやり2", "cat"),
            List.of(List.of("猫口"), List.of("ω")));
    private static final ExpressionMatchRule MOUTH_FROWN = ExpressionMatchRule.of(
            List.of("口角下げ", "▲", "∧", "口角下", "へ", "への字", "む", "むっ", "口怒", "frown", "mouth_sad", "mouth_angry"),
            List.of(List.of("口角", "下"), List.of("への字"), List.of("mouth", "frown")));
    private static final ExpressionMatchRule MOUTH_POUT = ExpressionMatchRule.of(
            List.of("むぅ", "ぷく", "膨れ", "口角狭め", "口すぼめ", "ちゅ", "pout", "口小"),
            List.of(List.of("口角", "狭"), List.of("すぼめ"), List.of("pout")));
    private static final ExpressionMatchRule MOUTH_SMILE_L = ExpressionMatchRule.of(
            List.of("にやり左", "左口角", "口角上げ左", "smile_l", "mouthsmileleft"),
            List.of(List.of("にやり", "左"), List.of("口角", "左")));
    private static final ExpressionMatchRule MOUTH_SMILE_R = ExpressionMatchRule.of(
            List.of("にやり右", "右口角", "口角上げ右", "smile_r", "mouthsmileright"),
            List.of(List.of("にやり", "右"), List.of("口角", "右")));

    // --- 3. Eyebrow Symmetric + Independent L/R (15) ---
    private static final ExpressionMatchRule BROW_HAPPY = ExpressionMatchRule.of(
            List.of("にこり", "にこり２", "にこり2", "真面目", "眉笑", "眉にこり", "brow_happy", "brow_smile", "joy_brow"),
            List.of(List.of("眉", "笑"), List.of("brow", "happy")));
    private static final ExpressionMatchRule BROW_HAPPY_L = ExpressionMatchRule.of(
            List.of("にこり左", "左眉にこり", "眉笑左", "brow_happy_l"),
            List.of(List.of("にこり", "左")));
    private static final ExpressionMatchRule BROW_HAPPY_R = ExpressionMatchRule.of(
            List.of("にこり右", "右眉にこり", "眉笑右", "brow_happy_r"),
            List.of(List.of("にこり", "右")));

    private static final ExpressionMatchRule BROW_UP = ExpressionMatchRule.of(
            List.of("驚き", "上", "眉上", "まゆ上", "びっくり眉", "brow_up", "browup", "surprise_brow"),
            List.of(List.of("眉", "上"), List.of("brow", "up")));
    private static final ExpressionMatchRule BROW_UP_L = ExpressionMatchRule.of(
            List.of("上左", "眉上左", "左眉上", "brow_up_l"),
            List.of(List.of("眉", "上", "左")));
    private static final ExpressionMatchRule BROW_UP_R = ExpressionMatchRule.of(
            List.of("上右", "眉上右", "右眉上", "brow_up_r"),
            List.of(List.of("眉", "上", "右")));

    private static final ExpressionMatchRule BROW_DOWN = ExpressionMatchRule.of(
            List.of("下", "眉下", "まゆ下", "brow_down", "browdown"),
            List.of(List.of("眉", "下"), List.of("brow", "down")));
    private static final ExpressionMatchRule BROW_DOWN_L = ExpressionMatchRule.of(
            List.of("下左", "眉下左", "左眉下", "brow_down_l"),
            List.of(List.of("眉", "下", "左")));
    private static final ExpressionMatchRule BROW_DOWN_R = ExpressionMatchRule.of(
            List.of("下右", "眉下右", "右眉下", "brow_down_r"),
            List.of(List.of("眉", "下", "右")));

    private static final ExpressionMatchRule BROW_ANGRY = ExpressionMatchRule.of(
            List.of("怒り", "怒", "眉怒", "眉怒り", "まゆ怒", "brow_angry", "angry"),
            List.of(List.of("眉", "怒"), List.of("brow", "angry")));
    private static final ExpressionMatchRule BROW_ANGRY_L = ExpressionMatchRule.of(
            List.of("怒り左", "怒左", "眉怒左", "左眉怒", "brow_angry_l"),
            List.of(List.of("怒", "左")));
    private static final ExpressionMatchRule BROW_ANGRY_R = ExpressionMatchRule.of(
            List.of("怒り右", "怒右", "眉怒右", "右眉怒", "brow_angry_r"),
            List.of(List.of("怒", "右")));

    private static final ExpressionMatchRule BROW_SAD = ExpressionMatchRule.of(
            List.of("困る", "困り", "悲しい", "悲しみ", "眉困", "まゆ困", "brow_sad", "sad", "sorrow"),
            List.of(List.of("眉", "困"), List.of("brow", "sad")));
    private static final ExpressionMatchRule BROW_SAD_L = ExpressionMatchRule.of(
            List.of("困る左", "困左", "眉困左", "左眉困", "brow_sad_l"),
            List.of(List.of("困", "左")));
    private static final ExpressionMatchRule BROW_SAD_R = ExpressionMatchRule.of(
            List.of("困る右", "困右", "眉困右", "右眉困", "brow_sad_r"),
            List.of(List.of("困", "右")));

    // --- 4. Eyes (13) ---
    private static final ExpressionMatchRule EYE_SMILE = ExpressionMatchRule.of(
            List.of("笑い", "笑い目", "にっこり", "喜び", "eye_smile", "eye_happy", "smile_eye"),
            List.of(List.of("笑", "目"), List.of("eye", "smile")));
    private static final ExpressionMatchRule EYE_GENTLE = ExpressionMatchRule.of(
            List.of("微笑", "なごみ", "優しみ", "優しい", "穏やか", "eye_gentle", "gentle"),
            List.of(List.of("なごみ"), List.of("微笑")));
    private static final ExpressionMatchRule EYE_GENTLE_L = ExpressionMatchRule.of(
            List.of("なごみ左", "微笑左", "eye_gentle_l"),
            List.of(List.of("なごみ", "左"), List.of("微笑", "左")));
    private static final ExpressionMatchRule EYE_GENTLE_R = ExpressionMatchRule.of(
            List.of("なごみ右", "微笑右", "eye_gentle_r"),
            List.of(List.of("なごみ", "右"), List.of("微笑", "右")));
    private static final ExpressionMatchRule EYE_HALF = ExpressionMatchRule.of(
            List.of("じと目", "ジト目", "半目", "ジト", "じと", "目細め", "eye_half", "jito"),
            List.of(List.of("じと目"), List.of("ジト目"), List.of("半目")));
    private static final ExpressionMatchRule EYE_HALF_L = ExpressionMatchRule.of(
            List.of("じと目左", "ジト目左", "半目左", "eye_half_l"),
            List.of(List.of("じと", "左"), List.of("ジト", "左"), List.of("半目", "左")));
    private static final ExpressionMatchRule EYE_HALF_R = ExpressionMatchRule.of(
            List.of("じと目右", "ジト目右", "半目右", "eye_half_r"),
            List.of(List.of("じと", "右"), List.of("ジト", "右"), List.of("半目", "右")));
    private static final ExpressionMatchRule EYE_SERIOUS = ExpressionMatchRule.of(
            List.of("キリッ", "ｷﾘｯ", "きりっ", "睨み", "鋭い", "serious_eye"),
            List.of(List.of("キリッ"), List.of("睨み")));
    private static final ExpressionMatchRule EYE_SURPRISE = ExpressionMatchRule.of(
            List.of("びっくり", "見開き", "なぬ！", "なぬ", "驚き目", "驚目", "目見開き", "surprise_eye", "wide_eye"),
            List.of(List.of("びっくり"), List.of("見開き"), List.of("なぬ")));
    private static final ExpressionMatchRule EYE_SHY = ExpressionMatchRule.of(
            List.of("はぅ", "はう", "＞＜", "><", "きゃっ", "shy_eye"),
            List.of(List.of("はぅ"), List.of("＞＜")));
    private static final ExpressionMatchRule EYE_WINK_L = ExpressionMatchRule.of(
            List.of("ウィンク", "ウィンク２", "ウィンク2", "ｳｨﾝｸ", "ｳｨﾝｸ２", "ウィンク左", "左ウィンク", "wink", "wink_l"),
            List.of(List.of("ウィンク", "左")));
    private static final ExpressionMatchRule EYE_WINK_R = ExpressionMatchRule.of(
            List.of("ウィンク右", "ウィンク２右", "ウィンク2右", "ｳｨﾝｸ右", "ｳｨﾝｸ２右", "右ウィンク", "wink_r", "wink_right"),
            List.of(List.of("ウィンク", "右")));
    private static final ExpressionMatchRule PUPIL_SMALL = ExpressionMatchRule.of(
            List.of("瞳小", "瞳小2", "瞳縮小", "ハイライト小", "pupil_small"),
            List.of(List.of("瞳", "小"), List.of("瞳", "縮")));

    // --- 5. Cheek & Atmosphere (3) ---
    private static final ExpressionMatchRule BLUSH = ExpressionMatchRule.of(
            List.of("照れ", "頬染め", "赤面", "頬赤", "ほお染め", "blush"),
            List.of(List.of("照れ"), List.of("頬染"), List.of("赤面")));
    private static final ExpressionMatchRule PALE = ExpressionMatchRule.of(
            List.of("青ざめ", "がーん", "ガーン", "青ざめる", "ショック", "pale"),
            List.of(List.of("青ざめ"), List.of("ガーン")));
    private static final ExpressionMatchRule SWEAT = ExpressionMatchRule.of(
            List.of("汗", "あせ", "冷や汗", "sweat"),
            List.of(List.of("冷や汗"), List.of("sweat")));

    private DigitalHumanMorphResolver() {
    }

    public static ResolvedMorphs resolve(long modelHandle) {
        if (modelHandle == 0L) {
            return ResolvedMorphs.EMPTY;
        }
        return CACHE.computeIfAbsent(modelHandle, handle -> {
            var semantics = ModelSemanticsRuntime.semanticsForHandle(handle);
            return resolveFromCatalog(ModelMorphCatalog.getOrCreate(handle), semantics == null ? Map.of() : semantics.mergedMorphs());
        });
    }

    /** Looks up any raw PMX morph by exact or NFKC-normalized name (e.g. "星目", "ハイライト消し", "照れ"). */
    public static int resolveRawMorphIndex(long modelHandle, String morphName) {
        if (modelHandle == 0L || morphName == null || morphName.isBlank()) {
            return -1;
        }
        ModelMorphCatalog catalog = ModelMorphCatalog.getOrCreate(modelHandle);
        return catalog.findExactIndex(morphName);
    }

    /** Returns all morph names on this model handle as a plain String[] (Rhino/KubeJS-safe). */
    public static String[] listMorphNames(long modelHandle) {
        if (modelHandle == 0L) {
            return new String[0];
        }
        ModelMorphCatalog catalog = ModelMorphCatalog.getOrCreate(modelHandle);
        List<MorphEntry> entries = catalog.entries();
        String[] result = new String[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            result[i] = entries.get(i).originalName();
        }
        return result;
    }

    public static void invalidate(long modelHandle) {
        CACHE.remove(modelHandle);
    }

    public static void clear() {
        CACHE.clear();
    }

    private static ResolvedMorphs resolveFresh(long modelHandle) {
        return resolveFromCatalog(ModelMorphCatalog.getOrCreate(modelHandle), Map.of());
    }

    public static ResolvedMorphs resolveFromCatalog(ModelMorphCatalog catalog, Map<MorphChannel, String> semanticMorphs) {
        Map<ExpressionMatchRule, Integer> assigned = new java.util.IdentityHashMap<>();
        List<Integer> reserved = new ArrayList<>();
        for (var entry : semanticMorphs.entrySet()) {
            ExpressionMatchRule rule = ruleFor(entry.getKey());
            int index = catalog.findExactIndex(entry.getValue());
            if (rule != null && index >= 0 && !reserved.contains(index)) { assigned.put(rule, index); reserved.add(index); }
        }
        SEMANTIC_INDICES.set(assigned);
        try { return resolveHeuristics(catalog, reserved); }
        finally { SEMANTIC_INDICES.remove(); }
    }

    public static ResolvedMorphs resolveFromCatalog(ModelMorphCatalog catalog) { return resolveFromCatalog(catalog, Map.of()); }

    private static ResolvedMorphs resolveHeuristics(ModelMorphCatalog catalog, List<Integer> claimed) {

        int a = claim(catalog, VOWEL_A, claimed);
        int i = claim(catalog, VOWEL_I, claimed);
        int u = claim(catalog, VOWEL_U, claimed);
        int e = claim(catalog, VOWEL_E, claimed);
        int o = claim(catalog, VOWEL_O, claimed);

        int mouthSmile = claim(catalog, MOUTH_SMILE, claimed);
        int mouthGrin = claim(catalog, MOUTH_GRIN, claimed);
        int mouthCat = claim(catalog, MOUTH_CAT, claimed);
        int mouthFrown = claim(catalog, MOUTH_FROWN, claimed);
        int mouthPout = claim(catalog, MOUTH_POUT, claimed);
        int mouthSmileL = claim(catalog, MOUTH_SMILE_L, claimed);
        int mouthSmileR = claim(catalog, MOUTH_SMILE_R, claimed);

        int browHappy = claim(catalog, BROW_HAPPY, claimed);
        int browHappyL = claim(catalog, BROW_HAPPY_L, claimed);
        int browHappyR = claim(catalog, BROW_HAPPY_R, claimed);
        int browUp = claim(catalog, BROW_UP, claimed);
        int browUpL = claim(catalog, BROW_UP_L, claimed);
        int browUpR = claim(catalog, BROW_UP_R, claimed);
        int browDown = claim(catalog, BROW_DOWN, claimed);
        int browDownL = claim(catalog, BROW_DOWN_L, claimed);
        int browDownR = claim(catalog, BROW_DOWN_R, claimed);
        int browAngry = claim(catalog, BROW_ANGRY, claimed);
        int browAngryL = claim(catalog, BROW_ANGRY_L, claimed);
        int browAngryR = claim(catalog, BROW_ANGRY_R, claimed);
        int browSad = claim(catalog, BROW_SAD, claimed);
        int browSadL = claim(catalog, BROW_SAD_L, claimed);
        int browSadR = claim(catalog, BROW_SAD_R, claimed);

        int eyeSmile = claim(catalog, EYE_SMILE, claimed);
        int eyeGentle = claim(catalog, EYE_GENTLE, claimed);
        int eyeGentleL = claim(catalog, EYE_GENTLE_L, claimed);
        int eyeGentleR = claim(catalog, EYE_GENTLE_R, claimed);
        int eyeHalf = claim(catalog, EYE_HALF, claimed);
        int eyeHalfL = claim(catalog, EYE_HALF_L, claimed);
        int eyeHalfR = claim(catalog, EYE_HALF_R, claimed);
        int eyeSerious = claim(catalog, EYE_SERIOUS, claimed);
        int eyeSurprise = claim(catalog, EYE_SURPRISE, claimed);
        int eyeShy = claim(catalog, EYE_SHY, claimed);
        int eyeWinkL = claim(catalog, EYE_WINK_L, claimed);
        int eyeWinkR = claim(catalog, EYE_WINK_R, claimed);
        int pupilSmall = claim(catalog, PUPIL_SMALL, claimed);

        int blush = claim(catalog, BLUSH, claimed);
        int pale = claim(catalog, PALE, claimed);
        int sweat = claim(catalog, SWEAT, claimed);

        return new ResolvedMorphs(
                a, i, u, e, o,
                mouthSmile, mouthGrin, mouthCat, mouthFrown, mouthPout, mouthSmileL, mouthSmileR,
                browHappy, browHappyL, browHappyR,
                browUp, browUpL, browUpR,
                browDown, browDownL, browDownR,
                browAngry, browAngryL, browAngryR,
                browSad, browSadL, browSadR,
                eyeSmile, eyeGentle, eyeGentleL, eyeGentleR,
                eyeHalf, eyeHalfL, eyeHalfR,
                eyeSerious, eyeSurprise, eyeShy,
                eyeWinkL, eyeWinkR, pupilSmall,
                blush, pale, sweat);
    }

    private static int claim(ModelMorphCatalog catalog, ExpressionMatchRule rule, List<Integer> claimed) {
        Integer semantic = SEMANTIC_INDICES.get().get(rule);
        if (semantic != null) { if (!claimed.contains(semantic)) claimed.add(semantic); return semantic; }
        int idx = catalog.findBest(rule, claimed);
        if (idx >= 0) {
            claimed.add(idx);
        }
        return idx;
    }

    private static ExpressionMatchRule ruleFor(MorphChannel channel) {
        return switch (channel) {
            case VOWEL_A -> VOWEL_A; case VOWEL_I -> VOWEL_I; case VOWEL_U -> VOWEL_U; case VOWEL_E -> VOWEL_E; case VOWEL_O -> VOWEL_O;
            case MOUTH_SMILE -> MOUTH_SMILE; case MOUTH_GRIN -> MOUTH_GRIN; case MOUTH_CAT -> MOUTH_CAT; case MOUTH_FROWN -> MOUTH_FROWN; case MOUTH_POUT -> MOUTH_POUT; case MOUTH_SMILE_L -> MOUTH_SMILE_L; case MOUTH_SMILE_R -> MOUTH_SMILE_R;
            case BROW_HAPPY -> BROW_HAPPY; case BROW_HAPPY_L -> BROW_HAPPY_L; case BROW_HAPPY_R -> BROW_HAPPY_R; case BROW_UP -> BROW_UP; case BROW_UP_L -> BROW_UP_L; case BROW_UP_R -> BROW_UP_R;
            case BROW_DOWN -> BROW_DOWN; case BROW_DOWN_L -> BROW_DOWN_L; case BROW_DOWN_R -> BROW_DOWN_R; case BROW_ANGRY -> BROW_ANGRY; case BROW_ANGRY_L -> BROW_ANGRY_L; case BROW_ANGRY_R -> BROW_ANGRY_R; case BROW_SAD -> BROW_SAD; case BROW_SAD_L -> BROW_SAD_L; case BROW_SAD_R -> BROW_SAD_R;
            case EYE_SMILE -> EYE_SMILE; case EYE_GENTLE -> EYE_GENTLE; case EYE_GENTLE_L -> EYE_GENTLE_L; case EYE_GENTLE_R -> EYE_GENTLE_R; case EYE_HALF -> EYE_HALF; case EYE_HALF_L -> EYE_HALF_L; case EYE_HALF_R -> EYE_HALF_R;
            case EYE_SERIOUS -> EYE_SERIOUS; case EYE_SURPRISE -> EYE_SURPRISE; case EYE_SHY -> EYE_SHY; case EYE_WINK_L -> EYE_WINK_L; case EYE_WINK_R -> EYE_WINK_R; case PUPIL_SMALL -> PUPIL_SMALL;
            case BLUSH -> BLUSH; case PALE -> PALE; case SWEAT -> SWEAT;
        };
    }

    public record ResolvedMorphs(
            int vowelA, int vowelI, int vowelU, int vowelE, int vowelO,
            int mouthSmile, int mouthGrin, int mouthCat, int mouthFrown, int mouthPout,
            int mouthSmileL, int mouthSmileR,
            int browHappy, int browHappyL, int browHappyR,
            int browUp, int browUpL, int browUpR,
            int browDown, int browDownL, int browDownR,
            int browAngry, int browAngryL, int browAngryR,
            int browSad, int browSadL, int browSadR,
            int eyeSmile, int eyeGentle, int eyeGentleL, int eyeGentleR,
            int eyeHalf, int eyeHalfL, int eyeHalfR,
            int eyeSerious, int eyeSurprise, int eyeShy,
            int eyeWinkL, int eyeWinkR, int pupilSmall,
            int blush, int pale, int sweat) {

        public static final ResolvedMorphs EMPTY = new ResolvedMorphs(
                -1, -1, -1, -1, -1,
                -1, -1, -1, -1, -1, -1, -1,
                -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
                -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1,
                -1, -1, -1);

        public boolean hasAnyVowel() {
            return vowelA >= 0 || vowelI >= 0 || vowelU >= 0 || vowelE >= 0 || vowelO >= 0;
        }

        public boolean hasSplitBrows() {
            return (browHappyL >= 0 && browHappyR >= 0)
                    || (browUpL >= 0 && browUpR >= 0)
                    || (browDownL >= 0 && browDownR >= 0)
                    || (browAngryL >= 0 && browAngryR >= 0)
                    || (browSadL >= 0 && browSadR >= 0);
        }
    }
}
