package com.shiroha.mmdskin.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SurfaceOverlayTest {
    private SurfaceOverlayApi.Patch patch(int fadeTicks) {
        return new SurfaceOverlayApi.Patch("model", "key", "skin", 0,
                1, 2, 3, 1, 1, 1, 0xff8070, .8f, 0, 0, 50, fadeTicks);
    }

    @Test
    void holdsThenFadesAgainstWorldTicks() {
        var patch = patch(20);
        assertEquals(.8f, patch.strength(30));
        assertEquals(.8f, patch.strength(50));
        assertEquals(.4f, patch.strength(60));
        assertEquals(0f, patch.strength(70));
        assertEquals(0f, patch.strength(9000));
    }

    @Test
    void permanentColorSurvivesLongWorldTimes() {
        assertEquals(.8f, patch(0).strength(9_000_000_000L));
    }
}
