package com.shiroha.mmdskin.config;

import java.util.Locale;

/**
 * 三渲二（Toon）着色风格倾向预设。
 */
public enum ToonStyle {
    /** 硬边赛璐璐：干脆的番剧/原神风格明暗二分或三分色块，强平滑脸部法线。 */
    ANIME_CEL(0, "gui.mmdskin.mod_settings.toon_style.anime_cel",
            0.018f, 0.052f, 0.68f, 0.15f, 0.36f, 0.12f, 0.96f, 0.90f, 0.06f),
    /** 柔和日式卡通：类似 LilToon / UTS2 的日式 MMD 风格，清晰分界带轻微柔边。 */
    JAPANESE_TOON(1, "gui.mmdskin.mod_settings.toon_style.japanese_toon",
            0.055f, 0.115f, 0.70f, 0.10f, 0.55f, 0.24f, 0.86f, 0.80f, 0.15f),
    /** 厚涂柔光：较宽的平滑明暗过渡，同时保留平滑脸部法线与统一光影深度。 */
    SOFT_ILLUSTRATION(2, "gui.mmdskin.mod_settings.toon_style.soft_illustration",
            0.110f, 0.185f, 0.72f, 0.00f, 0.68f, 0.35f, 0.78f, 0.74f, 0.24f);

    private final int shaderId;
    private final String translationKey;
    private final float minEdgeWidth;
    private final float maxEdgeWidth;
    private final float multiBandThreshold;
    private final float multiBandDepth;
    private final float pmxToonBlend;
    private final float pmxToonBlurScale;
    private final float faceSmoothNormalWeight;
    private final float faceShadowStrength;
    private final float irisShadowFloorNdotL;

    ToonStyle(int shaderId, String translationKey,
              float minEdgeWidth, float maxEdgeWidth,
              float multiBandThreshold, float multiBandDepth,
              float pmxToonBlend, float pmxToonBlurScale,
              float faceSmoothNormalWeight, float faceShadowStrength,
              float irisShadowFloorNdotL) {
        this.shaderId = shaderId;
        this.translationKey = translationKey;
        this.minEdgeWidth = minEdgeWidth;
        this.maxEdgeWidth = maxEdgeWidth;
        this.multiBandThreshold = multiBandThreshold;
        this.multiBandDepth = multiBandDepth;
        this.pmxToonBlend = pmxToonBlend;
        this.pmxToonBlurScale = pmxToonBlurScale;
        this.faceSmoothNormalWeight = faceSmoothNormalWeight;
        this.faceShadowStrength = faceShadowStrength;
        this.irisShadowFloorNdotL = irisShadowFloorNdotL;
    }

    public int shaderId() { return shaderId; }
    public String translationKey() { return translationKey; }
    public float multiBandThreshold() { return multiBandThreshold; }
    public float multiBandDepth(int toonLevels) { return toonLevels >= 4 ? multiBandDepth : 0.0f; }
    public float pmxToonBlend() { return pmxToonBlend; }
    public float pmxToonBlurScale() { return pmxToonBlurScale; }
    public float faceSmoothNormalWeight() { return faceSmoothNormalWeight; }
    public float faceShadowStrength() { return faceShadowStrength; }
    public float irisShadowFloorNdotL() { return irisShadowFloorNdotL; }

    public float celEdgeWidth(int toonLevels) {
        float t = Math.max(0.0f, Math.min(1.0f, (toonLevels - 2.0f) / 3.0f));
        return minEdgeWidth + (maxEdgeWidth - minEdgeWidth) * t;
    }

    public static ToonStyle fromName(String value) {
        if (value == null || value.isBlank()) {
            return ANIME_CEL;
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        for (ToonStyle style : values()) {
            if (style.name().equals(normalized)) {
                return style;
            }
        }
        return ANIME_CEL;
    }
}
