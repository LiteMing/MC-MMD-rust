package com.shiroha.mmdskin.compat.cchat;

import java.util.Locale;

/**
 * Lightweight, allocation-minimal speech mood & vowel analyzer for CreatureChat (cchat) dialogue.
 *
 * <p>Supports 13 composite digital-human moods, Chinese/Japanese/English stage directions
 * ({@code *...*}, {@code （...）}, {@code (...)}), and real-time clause-window streaming mood arcs
 * so facial expressions evolve naturally mid-sentence rather than staying frozen on one static tag.
 */
public final class SpeechEmotionAnalyzer {

    public enum SpeechMood {
        NEUTRAL,
        HAPPY,
        EXCITED,
        PLAYFUL,
        SHY,
        CURIOUS,
        THINKING,
        SKEPTICAL,
        SURPRISED,
        ANGRY,
        SAD,
        RELIEVED,
        FLUSTERED
    }

    public record MoodResult(SpeechMood mood, float intensity) {}

    public record VowelTarget(float a, float i, float u, float e, float o, boolean pause) {
        public static final VowelTarget SILENT = new VowelTarget(0f, 0f, 0f, 0f, 0f, true);
    }

    private static final String[] HAPPY_CUES = {
            "haha", "hehe", "glad", "happy", "wonderful", "awesome", "great", "love", "thank", "yay", "smile", "welcome",
            "哈哈", "嘻嘻", "开心", "高兴", "太好了", "喜欢", "谢谢", "欢迎", "真棒", "微笑", "笑",
            "うれし", "嬉し", "ありがと", "楽し", "たのし", "やった", "よかっ", "えへへ", "ふふ", "にこ"
    };
    private static final String[] EXCITED_CUES = {
            "amazing", "incredible", "woohoo", "can't wait", "let's go", "fantastic", "brilliant", "eureka",
            "太棒了", "好耶", "哇塞", "好厉害", "太赞了", "冲鸭", "期待", "激动", "兴奋", "超棒", "发财了",
            "すごい", "やったー", "わーい", "最高", "楽しみ", "ワクワク"
    };
    private static final String[] PLAYFUL_CUES = {
            "wink", "smirk", "tease", "hehehe", "fufu", "bet you", "secret", "mischief", "kidding", "naughty",
            "嘿嘿", "哼哼", "坏笑", "调皮", "眨眼", "开玩笑", "秘密", "猜猜", "逗你", "得意", "小笨蛋", "笨蛋",
            "ふふん", "ウィンク", "にやり", "秘密", "冗談", "からか", "えへん"
    };
    private static final String[] SHY_CUES = {
            "blush", "shy", "embarrass", "flatter", "um...", "uh...", "aww", "bashful",
            "害羞", "不好意思", "脸红", "讨厌啦", "人家", "别这样", "羞", "腼腆", "红着脸",
            "恥ずかし", "はずかし", "照れ", "てれ", "べ、別に", "その…"
    };
    private static final String[] FLUSTERED_CUES = {
            "panic", "fluster", "w-wait", "h-hey", "n-no", "stutter", "awkward", "sweat",
            "慌", "手忙脚乱", "等等等", "哪、哪有", "不、不是", "汗", "社死", "糟糕", "完蛋", "呜哇",
            "あわわ", "はわわ", "ちょ、ちょっと", "やばい", "焦"
    };
    private static final String[] SURPRISED_CUES = {
            "what?!", "whoa", "wow", "no way", "really?!", "huh?!", "gasp", "shock", "unbelievable",
            "什么", "居然", "竟然", "真的吗", "天哪", "卧槽", "哇", "吓", "震惊", "不会吧", "诶", "哎",
            "えっ", "ええっ", "まさか", "びっくり", "驚", "ほんと", "マジ"
    };
    private static final String[] ANGRY_CUES = {
            "angry", "mad", "furious", "hate", "annoying", "stop!", "shut up", "grr", "idiot", "glare", "scowl",
            "生气", "愤怒", "讨厌", "烦死", "可恶", "住手", "别烦", "哼", "气死", "过分", "皱眉", "瞪",
            "怒", "むかつ", "やめて", "うざい", "許さない", "ぷんぷん"
    };
    private static final String[] SAD_CUES = {
            "sorry", "sad", "cry", "tears", "lonely", "miss you", "hurt", "sigh", "alas", "unfortunately", "depress",
            "对不起", "抱歉", "难过", "伤心", "悲伤", "哭", "孤独", "寂寞", "可惜", "唉", "呜", "失落", "委屈",
            "ごめん", "悲し", "かなし", "寂し", "さみし", "つらい", "泣", "しょんぼり", "はぁ"
    };
    private static final String[] CURIOUS_CUES = {
            "why", "what is", "how ", "wonder", "curious", "interesting", "tilt", "hmm?",
            "为什么", "怎么", "什么意思", "好奇", "有意思", "歪头", "难道", "请问",
            "どうして", "なぜ", "なに", "何", "気になる", "へぇ", "ふーん"
    };
    private static final String[] THINKING_CUES = {
            "let me think", "hmm", "ponder", "consider", "perhaps", "maybe", "probably", "actually", "well...",
            "让我想想", "我想想", "嗯…", "嗯...", "思考", "思索", "或许", "也许", "大概", "其实", "说起来", "总觉得",
            "うーん", "そうだな", "たぶん", "考え", "もしかして", "なるほど"
    };
    private static final String[] SKEPTICAL_CUES = {
            "really...", "doubt", "suspicious", "skeptic", "sure about", "seriously?", "stare", "squint", "yeah right",
            "真的假的", "怀疑", "可疑", "认真吗", "盯", "半信半疑", "敷衍", "骗人", "扯淡", "无语", "翻白眼", "斜眼",
            "じと", "怪しい", "ほんとに", "うそ", "呆れ"
    };
    private static final String[] RELIEVED_CUES = {
            "phew", "relieved", "relief", "thank goodness", "finally", "glad that", "safe now", "exhale", "gentle",
            "松了口气", "还好", "总算", "幸好", "放心", "呼…", "呼...", "安心", "太好了呢", "温柔",
            "ほっ", "安心", "よかった", "一安心"
    };

    private SpeechEmotionAnalyzer() {}

    public static MoodResult analyzeMood(String text) {
        if (text == null || text.isBlank()) {
            return new MoodResult(SpeechMood.NEUTRAL, 0.35f);
        }
        return scoreText(text, false);
    }

    /**
     * Computes the real-time mood for the active phrase being spoken around {@code visibleGlyphs}.
     * Combines inline stage directions (e.g. {@code *smiles*} or {@code （脸红）}) and the recent ~28-char
     * clause window with the sentence's macro baseline so expressions evolve live mid-sentence.
     */
    public static MoodResult analyzeLiveMood(String fullText, int visibleGlyphs, MoodResult macroMood) {
        MoodResult baseline = (macroMood != null) ? macroMood : analyzeMood(fullText);
        if (fullText == null || fullText.isEmpty() || visibleGlyphs <= 0) {
            return baseline;
        }
        int end = Math.min(visibleGlyphs, fullText.length());
        // Only peek ahead when currently inside an open stage direction (*...* or （...）) so we never jump into the next clause
        int lookAheadEnd = end;
        if (end < fullText.length() && isInsideStageDirection(fullText, end - 1)) {
            int limit = Math.min(fullText.length(), end + 12);
            while (lookAheadEnd < limit) {
                char c = fullText.charAt(lookAheadEnd++);
                if (c == ')' || c == '）' || c == '*') {
                    break;
                }
            }
        }
        int windowStart = Math.max(0, end - 28);
        // Prefer starting at the most recent clause boundary if one exists inside the window
        for (int i = end - 1; i > windowStart; i--) {
            char c = fullText.charAt(i);
            if (c == '。' || c == '！' || c == '？' || c == '.' || c == '!' || c == '?' || c == '…' || c == '\n') {
                if (end - i >= 5) {
                    windowStart = i + 1;
                    break;
                }
            }
        }

        String localSlice = fullText.substring(windowStart, lookAheadEnd);
        MoodResult local = scoreText(localSlice, true);
        if (local.mood() != SpeechMood.NEUTRAL) {
            // Local clause emotion takes center stage; boost slightly if it agrees with macro mood
            float boost = (local.mood() == baseline.mood()) ? 0.08f : 0.0f;
            return new MoodResult(local.mood(), Math.min(1.0f, local.intensity() + boost));
        }
        // Keep macro mood at a gentle conversational weight when current clause is neutral
        return new MoodResult(baseline.mood(), Math.max(0.32f, baseline.intensity() * 0.85f));
    }

    /** True when the newly revealed glyph is an expressive punctuation accent (!, ?, ~). */
    public static boolean isEmphaticGlyph(String fullText, int visibleGlyphs) {
        if (fullText == null || fullText.isEmpty() || visibleGlyphs <= 0) {
            return false;
        }
        int idx = Math.min(visibleGlyphs - 1, fullText.length() - 1);
        char ch = fullText.charAt(idx);
        return ch == '!' || ch == '！' || ch == '?' || ch == '？' || ch == '~' || ch == '～';
    }

    private static MoodResult scoreText(String text, boolean isLocalWindow) {
        String lower = text.toLowerCase(Locale.ROOT);

        int shy = score(lower, SHY_CUES);
        int flustered = score(lower, FLUSTERED_CUES);
        int happy = score(lower, HAPPY_CUES);
        int excited = score(lower, EXCITED_CUES);
        int playful = score(lower, PLAYFUL_CUES);
        int surprised = score(lower, SURPRISED_CUES);
        int angry = score(lower, ANGRY_CUES);
        int sad = score(lower, SAD_CUES);
        int curious = score(lower, CURIOUS_CUES);
        int thinking = score(lower, THINKING_CUES);
        int skeptical = score(lower, SKEPTICAL_CUES);
        int relieved = score(lower, RELIEVED_CUES);

        // Punctuation & typographic prosody cues
        boolean hasComboSurprise = lower.contains("?!") || lower.contains("!?")
                || lower.contains("？！") || lower.contains("！？");
        boolean hasDoubleExclaim = lower.contains("!!") || lower.contains("！！");
        boolean hasExclaim = lower.indexOf('!') >= 0 || lower.indexOf('！') >= 0;
        boolean hasQuestion = lower.indexOf('?') >= 0 || lower.indexOf('？') >= 0;
        boolean hasEllipsis = lower.contains("...") || lower.contains("……") || lower.contains("…");
        boolean hasTilde = lower.indexOf('~') >= 0 || lower.indexOf('～') >= 0;

        if (hasComboSurprise) surprised += 2;
        if (hasTilde) {
            if (playful > 0) playful += 1;
            else happy += 1;
        }
        if (hasDoubleExclaim && happy > 0) excited += 1;
        if (hasQuestion) {
            if (skeptical > 0) skeptical += 1;
            else curious += 1;
        }
        if (hasEllipsis && happy == 0 && angry == 0 && excited == 0) {
            if (thinking > 0) thinking += 1;
            else if (shy > 0) shy += 1;
            else if (!isLocalWindow || sad > 0) sad += 1;
            else thinking += 1;
        }

        SpeechMood best = SpeechMood.NEUTRAL;
        int bestScore = 0;

        // Specific high-nuance emotions win ties cleanly over generic buckets
        if (flustered > bestScore) { bestScore = flustered; best = SpeechMood.FLUSTERED; }
        if (shy > bestScore) { bestScore = shy; best = SpeechMood.SHY; }
        if (playful > bestScore) { bestScore = playful; best = SpeechMood.PLAYFUL; }
        if (skeptical > bestScore) { bestScore = skeptical; best = SpeechMood.SKEPTICAL; }
        if (relieved > bestScore) { bestScore = relieved; best = SpeechMood.RELIEVED; }
        if (surprised > bestScore) { bestScore = surprised; best = SpeechMood.SURPRISED; }
        if (angry > bestScore) { bestScore = angry; best = SpeechMood.ANGRY; }
        if (sad > bestScore) { bestScore = sad; best = SpeechMood.SAD; }
        if (excited > bestScore) { bestScore = excited; best = SpeechMood.EXCITED; }
        if (happy > bestScore) { bestScore = happy; best = SpeechMood.HAPPY; }
        if (thinking > bestScore) { bestScore = thinking; best = SpeechMood.THINKING; }
        if (curious > bestScore) { bestScore = curious; best = SpeechMood.CURIOUS; }

        if (best == SpeechMood.NEUTRAL) {
            return new MoodResult(SpeechMood.NEUTRAL, hasExclaim ? 0.55f : 0.38f);
        }
        float intensity = Math.min(1.0f, 0.52f + 0.16f * bestScore + (hasExclaim ? 0.14f : 0.0f));
        return new MoodResult(best, intensity);
    }

    /**
     * Computes a natural A/I/U/E/O vowel target for the glyph currently being spoken.
     * Returns {@link VowelTarget#SILENT} on punctuation, whitespace, and stage-direction brackets.
     */
    public static VowelTarget vowelForGlyph(String fullText, int visibleGlyphs) {
        if (visibleGlyphs <= 0) {
            return VowelTarget.SILENT;
        }
        if (fullText == null || fullText.isEmpty()) {
            return syntheticVowel(visibleGlyphs);
        }
        int idx = Math.min(visibleGlyphs - 1, fullText.length() - 1);
        char ch = fullText.charAt(idx);
        if (isPauseChar(ch)) {
            return VowelTarget.SILENT;
        }
        if (isInsideStageDirection(fullText, idx)) {
            return VowelTarget.SILENT;
        }

        VowelTarget kana = mapJapaneseKana(ch);
        if (kana != null) {
            return kana;
        }

        char lower = Character.toLowerCase(ch);
        if (lower >= 'a' && lower <= 'z') {
            return switch (lower) {
                case 'a' -> new VowelTarget(0.72f, 0.0f, 0.0f, 0.08f, 0.0f, false);
                case 'i', 'y' -> new VowelTarget(0.12f, 0.56f, 0.0f, 0.12f, 0.0f, false);
                case 'u', 'w' -> new VowelTarget(0.08f, 0.0f, 0.54f, 0.0f, 0.14f, false);
                case 'e' -> new VowelTarget(0.20f, 0.12f, 0.0f, 0.54f, 0.0f, false);
                case 'o' -> new VowelTarget(0.16f, 0.0f, 0.12f, 0.0f, 0.58f, false);
                case 'm', 'b', 'p' -> new VowelTarget(0.06f, 0.0f, 0.12f, 0.0f, 0.0f, false);
                default -> new VowelTarget(0.32f, 0.10f, 0.08f, 0.14f, 0.08f, false);
            };
        }

        return syntheticVowel(ch * 31 + idx);
    }

    public static boolean isPauseChar(char ch) {
        return Character.isWhitespace(ch)
                || ",.!?;:，。！？；：、…·—-()（）[]【】「」『』\"'“”‘’*".indexOf(ch) >= 0;
    }

    private static boolean isInsideStageDirection(String text, int index) {
        int parens = 0;
        boolean inStar = false;
        for (int i = 0; i <= index && i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '（') parens++;
            else if (c == ')' || c == '）') parens = Math.max(0, parens - 1);
            else if (c == '*') inStar = !inStar;
        }
        return parens > 0 || inStar;
    }

    private static VowelTarget syntheticVowel(int seed) {
        int bucket = Math.floorMod(seed, 10);
        return switch (bucket) {
            case 0, 1, 2 -> new VowelTarget(0.68f, 0.0f, 0.0f, 0.10f, 0.0f, false);
            case 3, 4 -> new VowelTarget(0.16f, 0.0f, 0.10f, 0.0f, 0.56f, false);
            case 5, 6 -> new VowelTarget(0.22f, 0.14f, 0.0f, 0.52f, 0.0f, false);
            case 7, 8 -> new VowelTarget(0.10f, 0.52f, 0.0f, 0.12f, 0.0f, false);
            default -> new VowelTarget(0.08f, 0.0f, 0.50f, 0.0f, 0.14f, false);
        };
    }

    private static VowelTarget mapJapaneseKana(char ch) {
        char h = (ch >= '\u30A1' && ch <= '\u30F6') ? (char) (ch - 0x60) : ch;
        if (h < '\u3041' || h > '\u3096') {
            return null;
        }
        if ("ぁあかがさざただなはばぱまゃやらわ".indexOf(h) >= 0) {
            return new VowelTarget(0.72f, 0.0f, 0.0f, 0.06f, 0.0f, false);
        }
        if ("ぃいきぎしじちぢにひびぴみり".indexOf(h) >= 0) {
            return new VowelTarget(0.10f, 0.56f, 0.0f, 0.10f, 0.0f, false);
        }
        if ("ぅうくぐすずつづぬふぶぷむゅゆるん".indexOf(h) >= 0) {
            return new VowelTarget(0.08f, 0.0f, 0.54f, 0.0f, 0.10f, false);
        }
        if ("ぇえけげせぜてでねへべぺめれ".indexOf(h) >= 0) {
            return new VowelTarget(0.18f, 0.10f, 0.0f, 0.54f, 0.0f, false);
        }
        if ("ぉおこごそぞとどのほぼぽもょよろを".indexOf(h) >= 0) {
            return new VowelTarget(0.14f, 0.0f, 0.10f, 0.0f, 0.58f, false);
        }
        return new VowelTarget(0.45f, 0.0f, 0.0f, 0.10f, 0.0f, false);
    }

    private static int score(String lowerText, String[] cues) {
        int hits = 0;
        for (String cue : cues) {
            if (lowerText.contains(cue)) {
                hits++;
            }
        }
        return hits;
    }
}
