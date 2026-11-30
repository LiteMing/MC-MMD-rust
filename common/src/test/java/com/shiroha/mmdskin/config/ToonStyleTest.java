package com.shiroha.mmdskin.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ToonStyleTest {
    @Test
    void resolvesKnownAndFallbackStyleNames() {
        assertEquals(ToonStyle.ANIME_CEL, ToonStyle.fromName(null));
        assertEquals(ToonStyle.ANIME_CEL, ToonStyle.fromName(""));
        assertEquals(ToonStyle.ANIME_CEL, ToonStyle.fromName("unknown_preset"));
        assertEquals(ToonStyle.ANIME_CEL, ToonStyle.fromName("anime_cel"));
        assertEquals(ToonStyle.JAPANESE_TOON, ToonStyle.fromName("JAPANESE_TOON"));
        assertEquals(ToonStyle.SOFT_ILLUSTRATION, ToonStyle.fromName("soft_illustration"));
    }

    @Test
    void ordersCelEdgeWidthsAndFaceShadowStrengthAcrossStyles() {
        for (int levels = 2; levels <= 5; levels++) {
            assertTrue(ToonStyle.ANIME_CEL.celEdgeWidth(levels) < ToonStyle.JAPANESE_TOON.celEdgeWidth(levels));
            assertTrue(ToonStyle.JAPANESE_TOON.celEdgeWidth(levels) < ToonStyle.SOFT_ILLUSTRATION.celEdgeWidth(levels));
        }
        assertTrue(ToonStyle.ANIME_CEL.celEdgeWidth(2) < ToonStyle.ANIME_CEL.celEdgeWidth(5));
        assertTrue(ToonStyle.ANIME_CEL.faceSmoothNormalWeight() > ToonStyle.SOFT_ILLUSTRATION.faceSmoothNormalWeight());
        assertTrue(ToonStyle.ANIME_CEL.faceShadowStrength() > ToonStyle.SOFT_ILLUSTRATION.faceShadowStrength());
        assertTrue(ToonStyle.ANIME_CEL.irisShadowFloorNdotL() < ToonStyle.JAPANESE_TOON.irisShadowFloorNdotL());
        assertEquals(0.0f, ToonStyle.ANIME_CEL.multiBandDepth(3), 1e-6f);
        assertTrue(ToonStyle.ANIME_CEL.multiBandDepth(4) > 0.0f);
    }

    @Test
    void configDataValidatesInvalidToonStyleToDefault() {
        ConfigData data = new ConfigData();
        data.toonStyle = "legacy_invalid";
        data.normalize();
        assertEquals(ToonStyle.ANIME_CEL.name(), data.toonStyle);

        data.toonStyle = "japanese_toon";
        data.normalize();
        assertEquals(ToonStyle.JAPANESE_TOON.name(), data.toonStyle);
    }
}
