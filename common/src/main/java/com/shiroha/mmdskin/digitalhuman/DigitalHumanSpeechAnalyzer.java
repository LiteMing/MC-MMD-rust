package com.shiroha.mmdskin.digitalhuman;

import java.util.Locale;

/**
 * Pure-Java helper that derives lip-sync visemes and optional fallback mood hints from text.
 * When an external controller (such as KubeJS/JEV or an audio TTS bridge) supplies explicit
 * mood or visemes, this analyzer is bypassed cleanly.
 */
public final class DigitalHumanSpeechAnalyzer {
    public record MoodResult(DigitalHumanMood mood, float intensity) {
        public static final MoodResult NEUTRAL = new MoodResult(DigitalHumanMood.NEUTRAL, 0.45f);
    }

    public record VowelTarget(float a, float i, float u, float e, float o, boolean pause) {
        public static final VowelTarget SILENT = new VowelTarget(0f, 0f, 0f, 0f, 0f, true);
    }

    private static final String[] EXCITED_CUES = {
            "太好了", "太棒了", "万岁", "好耶", "哇塞", "绝了", "超级开心", "超开心",
            "awesome", "amazing", "yay", "woohoo", "hurray", "fantastic", "incredible"
    };
    private static final String[] HAPPY_CUES = {
            "哈哈", "呵呵", "嘻嘻", "开心", "高兴", "谢谢", "感谢", "喜欢", "欢迎", "真好",
            "当然", "没问题", "微笑", "轻笑", "笑道", "笑眯眯", "愉快", "乐意", "很棒",
            "haha", "hehe", "happy", "glad", "thanks", "thank you", "welcome", "great", "wonderful", "love", "smile"
    };
    private static final String[] PLAYFUL_CUES = {
            "嘿嘿", "哼哼", "才不是", "笨蛋", "坏笑", "眨眼", "开玩笑", "逗你", "调皮", "偷偷", "得意", "略略",
            "hehehe", "tease", "wink", "smirk", "silly", "kidding", "joking", "playful"
    };
    private static final String[] SHY_CUES = {
            "害羞", "脸红", "不好意思", "别看", "讨厌", "人家", "羞", "唔…", "唔...", "小声", "红着脸",
            "blush", "shy", "embarrass", "bashful", "flatter"
    };
    private static final String[] FLUSTERED_CUES = {
            "等等", "等一下", "糟糕", "完了", "慌", "急死", "救命", "别别别", "不是那样", "手忙脚乱", "额啊",
            "wait wait", "uh oh", "oh no", "panic", "flustered", "whoa wait"
    };
    private static final String[] ANGRY_CUES = {
            "可恶", "混蛋", "闭嘴", "滚", "生气", "愤怒", "烦死了", "住手", "胡说", "竟敢", "哼!", "哼！", "皱眉", "瞪",
            "angry", "mad", "shut up", "stop it", "idiot", "annoying", "hate", "furious", "how dare", "glare"
    };
    private static final String[] SURPRISED_CUES = {
            "什么?!", "什么？！", "不会吧", "真的吗", "竟然", "居然", "天哪", "卧槽", "哇!", "哇！", "哎?!", "哎？！", "吓", "瞪大",
            "what?!", "what!?", "really?!", "no way", "whoa", "gasp", "shocked", "surprised", "huh?!"
    };
    private static final String[] SAD_CUES = {
            "抱歉", "对不起", "难过", "伤心", "可惜", "遗憾", "叹气", "委屈", "呜", "哭", "孤独", "累了", "失望", "低头",
            "sorry", "apolog", "sad", "unfortunately", "sigh", "cry", "lonely", "miss you", "tired", "regret"
    };
    private static final String[] CURIOUS_CUES = {
            "为什么", "怎么回事", "难道", "好奇", "这是什么", "什么意思", "歪头", "歪了歪头", "咦", "嗯？", "嗯?", "吗？", "吗?",
            "why", "how come", "curious", "wonder", "what is this", "hmm?", "tilt"
    };
    private static final String[] THINKING_CUES = {
            "嗯…", "嗯...", "让我想想", "我想想", "思考", "也许", "或许", "可能吧", "按理说", "说起来", "沉思",
            "hmm", "let me think", "thinking", "perhaps", "maybe", "probably", "suppose"
    };
    private static final String[] SKEPTICAL_CUES = {
            "真的假的", "认真的吗", "无语", "怀疑", "半信半疑", "你确定", "不太像", "斜眼", "翻白眼", "切", "啧",
            "seriously?", "really?", "doubt", "skeptical", "are you sure", "suspicious", "uh-huh"
    };
    private static final String[] RELIEVED_CUES = {
            "还好", "总算", "放心", "安心", "松了口气", "太好啦", "没事就好", "那就好", "温柔",
            "phew", "relieved", "thank goodness", "glad to hear", "calm down", "safe now"
    };

    private static final String PAUSE_CHARS = " ,.!?;:，。！？；：、…—-()（）[]【】\"'“”‘’\n\r\t";
    private static final String EMPHATIC_CHARS = "！？!?";

    private DigitalHumanSpeechAnalyzer() {
    }

    public static MoodResult analyzeMood(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return MoodResult.NEUTRAL;
        }
        String text = rawText.trim();
        String lower = text.toLowerCase(Locale.ROOT);

        float excited = score(lower, EXCITED_CUES, 0.72f);
        float happy = score(lower, HAPPY_CUES, 0.52f);
        float playful = score(lower, PLAYFUL_CUES, 0.60f);
        float shy = score(lower, SHY_CUES, 0.65f);
        float flustered = score(lower, FLUSTERED_CUES, 0.65f);
        float angry = score(lower, ANGRY_CUES, 0.62f);
        float surprised = score(lower, SURPRISED_CUES, 0.64f);
        float sad = score(lower, SAD_CUES, 0.56f);
        float curious = score(lower, CURIOUS_CUES, 0.50f);
        float thinking = score(lower, THINKING_CUES, 0.52f);
        float skeptical = score(lower, SKEPTICAL_CUES, 0.58f);
        float relieved = score(lower, RELIEVED_CUES, 0.55f);

        int exclamations = countChar(text, '!') + countChar(text, '！');
        int questions = countChar(text, '?') + countChar(text, '？');
        int tildes = countChar(text, '~') + countChar(text, '～');
        boolean ellipsis = text.contains("...") || text.contains("……") || text.contains("…");

        if (exclamations > 0 && questions > 0) {
            surprised += 0.55f;
        } else if (questions >= 2) {
            curious += 0.40f;
            skeptical += 0.25f;
        } else if (questions == 1) {
            curious += 0.34f;
        }
        if (exclamations >= 2) {
            if (angry > 0.1f) angry += 0.30f;
            else if (flustered > 0.1f) flustered += 0.30f;
            else excited += 0.35f;
        } else if (exclamations == 1) {
            if (happy > 0.1f) happy += 0.22f;
            else if (angry > 0.1f) angry += 0.22f;
            else if (surprised > 0.1f) surprised += 0.22f;
            else happy += 0.16f;
        }
        if (tildes > 0) {
            if (playful > 0.1f) playful += 0.28f;
            else if (shy > 0.1f) shy += 0.25f;
            else happy += 0.28f;
        }
        if (ellipsis) {
            if (sad > 0.1f) sad += 0.22f;
            else if (shy > 0.1f) shy += 0.22f;
            else thinking += 0.28f;
        }

        DigitalHumanMood best = DigitalHumanMood.NEUTRAL;
        float bestScore = 0.28f;
        if (excited > bestScore) { bestScore = excited; best = DigitalHumanMood.EXCITED; }
        if (happy > bestScore) { bestScore = happy; best = DigitalHumanMood.HAPPY; }
        if (playful > bestScore) { bestScore = playful; best = DigitalHumanMood.PLAYFUL; }
        if (shy > bestScore) { bestScore = shy; best = DigitalHumanMood.SHY; }
        if (flustered > bestScore) { bestScore = flustered; best = DigitalHumanMood.FLUSTERED; }
        if (surprised > bestScore) { bestScore = surprised; best = DigitalHumanMood.SURPRISED; }
        if (angry > bestScore) { bestScore = angry; best = DigitalHumanMood.ANGRY; }
        if (sad > bestScore) { bestScore = sad; best = DigitalHumanMood.SAD; }
        if (skeptical > bestScore) { bestScore = skeptical; best = DigitalHumanMood.SKEPTICAL; }
        if (curious > bestScore) { bestScore = curious; best = DigitalHumanMood.CURIOUS; }
        if (relieved > bestScore) { bestScore = relieved; best = DigitalHumanMood.RELIEVED; }
        if (thinking > bestScore) { bestScore = thinking; best = DigitalHumanMood.THINKING; }

        if (best == DigitalHumanMood.NEUTRAL) {
            return MoodResult.NEUTRAL;
        }
        float intensity = Math.min(1.0f, Math.max(0.55f, bestScore));
        return new MoodResult(best, intensity);
    }

    /** Clause-aware live mood analysis for streaming typewriter dialogue. */
    public static MoodResult analyzeLiveMood(String fullText, int visibleGlyphs, MoodResult macroFallback) {
        MoodResult fallback = macroFallback != null ? macroFallback : MoodResult.NEUTRAL;
        if (fullText == null || fullText.isBlank() || visibleGlyphs <= 0) {
            return fallback;
        }
        int len = fullText.length();
        int end = Math.min(len, visibleGlyphs);
        int cursor = Math.min(len, end);
        boolean insideAction = false;
        for (int i = 0; i < end; i++) {
            char c = fullText.charAt(i);
            if (c == '(' || c == '（' || c == '*') insideAction = !insideAction || c != '*';
            else if (c == ')' || c == '）') insideAction = false;
        }
        if (insideAction) {
            int peekLimit = Math.min(len, end + 6);
            while (cursor < peekLimit) {
                char c = fullText.charAt(cursor);
                cursor++;
                if (c == ')' || c == '）' || c == '*') break;
            }
        }
        int clauseStart = 0;
        for (int i = Math.max(0, end - 1); i >= 0; i--) {
            char c = fullText.charAt(i);
            if (c == '。' || c == '！' || c == '？' || c == '!' || c == '?' || c == '\n') {
                if (end - i >= 5) {
                    clauseStart = i + 1;
                    break;
                }
            }
        }
        String activeClause = fullText.substring(clauseStart, cursor).trim();
        if (activeClause.length() < 2) {
            return fallback;
        }
        MoodResult local = analyzeMood(activeClause);
        if (local.mood() != DigitalHumanMood.NEUTRAL) {
            return local;
        }
        return fallback;
    }

    public static boolean isEmphaticGlyph(String text, int visibleGlyphs) {
        if (text == null || text.isEmpty() || visibleGlyphs <= 0) {
            return false;
        }
        int idx = Math.min(text.length() - 1, visibleGlyphs - 1);
        char ch = text.charAt(idx);
        return EMPHATIC_CHARS.indexOf(ch) >= 0;
    }

    public static VowelTarget vowelForGlyph(String text, int visibleGlyphs) {
        if (text == null || text.isEmpty() || visibleGlyphs <= 0) {
            return VowelTarget.SILENT;
        }
        int idx = Math.min(text.length() - 1, visibleGlyphs - 1);
        char ch = text.charAt(idx);
        if (PAUSE_CHARS.indexOf(ch) >= 0 || Character.isWhitespace(ch)) {
            return VowelTarget.SILENT;
        }

        char lower = Character.toLowerCase(ch);
        if (lower >= 'a' && lower <= 'z') {
            return switch (lower) {
                case 'a' -> new VowelTarget(0.92f, 0f, 0f, 0f, 0f, false);
                case 'i', 'y' -> new VowelTarget(0f, 0.82f, 0f, 0.16f, 0f, false);
                case 'u', 'w', 'q' -> new VowelTarget(0f, 0f, 0.86f, 0f, 0.16f, false);
                case 'e' -> new VowelTarget(0.20f, 0.18f, 0f, 0.84f, 0f, false);
                case 'o' -> new VowelTarget(0.16f, 0f, 0.18f, 0f, 0.88f, false);
                case 'm', 'b', 'p' -> new VowelTarget(0.14f, 0f, 0.24f, 0f, 0f, false);
                case 'f', 'v', 's', 'z', 'c', 'x' -> new VowelTarget(0.14f, 0.42f, 0f, 0.34f, 0f, false);
                default -> new VowelTarget(0.56f, 0.12f, 0.12f, 0.24f, 0.18f, false);
            };
        }

        if ((ch >= '\u3041' && ch <= '\u3096') || (ch >= '\u30A1' && ch <= '\u30FA')) {
            int offset = (ch >= '\u30A1') ? (ch - '\u30A1') : (ch - '\u3041');
            return switch (offset % 5) {
                case 0 -> new VowelTarget(0.92f, 0f, 0f, 0f, 0f, false);
                case 1 -> new VowelTarget(0f, 0.84f, 0f, 0.14f, 0f, false);
                case 2 -> new VowelTarget(0f, 0f, 0.88f, 0f, 0.14f, false);
                case 3 -> new VowelTarget(0.18f, 0.18f, 0f, 0.84f, 0f, false);
                default -> new VowelTarget(0.14f, 0f, 0.16f, 0f, 0.88f, false);
            };
        }

        int bucket = Math.floorMod(ch * 31 + idx * 7, 7);
        return switch (bucket) {
            case 0 -> new VowelTarget(0.90f, 0f, 0f, 0.14f, 0f, false);
            case 1 -> new VowelTarget(0.16f, 0.78f, 0f, 0.24f, 0f, false);
            case 2 -> new VowelTarget(0.12f, 0f, 0.82f, 0f, 0.24f, false);
            case 3 -> new VowelTarget(0.24f, 0.20f, 0f, 0.80f, 0f, false);
            case 4 -> new VowelTarget(0.18f, 0f, 0.18f, 0f, 0.84f, false);
            case 5 -> new VowelTarget(0.76f, 0f, 0f, 0f, 0.30f, false);
            default -> new VowelTarget(0.42f, 0.28f, 0.14f, 0.42f, 0f, false);
        };
    }

    private static float score(String lowerText, String[] cues, float weight) {
        float total = 0.0f;
        for (String cue : cues) {
            if (lowerText.contains(cue)) {
                total += weight;
            }
        }
        return total;
    }

    private static int countChar(String text, char target) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == target) {
                count++;
            }
        }
        return count;
    }
}
