package com.shiroha.mmdskin.digitalhuman;

import java.util.Locale;

/**
 * Canonical mood vocabulary for the mod-agnostic MMDSkin digital human foundation.
 * Accepts English, Chinese, and common LLM/JEV emotion aliases via {@link #parse(String)}.
 */
public enum DigitalHumanMood {
    NEUTRAL("neutral"),
    HAPPY("happy"),
    EXCITED("excited"),
    PLAYFUL("playful"),
    SHY("shy"),
    CURIOUS("curious"),
    THINKING("thinking"),
    SKEPTICAL("skeptical"),
    SURPRISED("surprised"),
    ANGRY("angry"),
    SAD("sad"),
    RELIEVED("relieved"),
    FLUSTERED("flustered");

    private static final String[] CANONICAL_NAMES;

    static {
        DigitalHumanMood[] values = values();
        CANONICAL_NAMES = new String[values.length];
        for (int i = 0; i < values.length; i++) {
            CANONICAL_NAMES[i] = values[i].id;
        }
    }

    private final String id;

    DigitalHumanMood(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    /** Returns a fresh String[] copy (Rhino/KubeJS-safe). */
    public static String[] canonicalNames() {
        return CANONICAL_NAMES.clone();
    }

    /**
     * Parses a mood name or common synonym (case-insensitive, supports English & Chinese).
     * Returns {@code null} when unrecognized or blank.
     */
    public static DigitalHumanMood parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String key = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        return switch (key) {
            case "neutral", "none", "normal", "default", "idle", "calm", "平淡", "平静", "正常", "默认" -> NEUTRAL;
            case "happy", "joy", "smile", "warm", "glad", "cheerful", "pleased", "开心", "高兴", "微笑", "愉快", "喜悦" -> HAPPY;
            case "excited", "thrilled", "ecstatic", "hype", "delighted", "兴奋", "激动", "太好了", "超开心" -> EXCITED;
            case "playful", "teasing", "smug", "smirk", "mischievous", "cheeky", "wink", "调皮", "坏笑", "得意", "俏皮", "戏谑" -> PLAYFUL;
            case "shy", "bashful", "blush", "embarrassed", "timid", "害羞", "羞涩", "不好意思", "脸红" -> SHY;
            case "curious", "interested", "wonder", "inquisitive", "好奇", "疑惑", "感兴趣" -> CURIOUS;
            case "thinking", "pondering", "thoughtful", "hmm", "contemplative", "思考", "沉思", "思索", "琢磨" -> THINKING;
            case "skeptical", "doubt", "suspicious", "deadpan", "unimpressed", "annoyed", "无语", "怀疑", "鄙视", "半信半疑", "嫌弃", "死鱼眼" -> SKEPTICAL;
            case "surprised", "shocked", "amazed", "astonished", "startled", "wow", "惊讶", "吃惊", "震惊", "吓一跳" -> SURPRISED;
            case "angry", "mad", "furious", "irritated", "stern", "serious", "生气", "愤怒", "生气气", "严肃", "恼火" -> ANGRY;
            case "sad", "sorrow", "unhappy", "depressed", "lonely", "sorry", "apologetic", "难过", "伤心", "委屈", "沮丧", "失落", "抱歉" -> SAD;
            case "relieved", "relaxed", "peaceful", "gentle", "soft", "comforted", "安心", "放心", "温柔", "舒缓", "欣慰" -> RELIEVED;
            case "flustered", "panic", "panicked", "nervous", "awkward", "sweat", "慌张", "紧张", "尴尬", "不知所措", "急了" -> FLUSTERED;
            default -> null;
        };
    }

    public static DigitalHumanMood parseOrDefault(String raw, DigitalHumanMood fallback) {
        DigitalHumanMood parsed = parse(raw);
        return parsed != null ? parsed : fallback;
    }
}
