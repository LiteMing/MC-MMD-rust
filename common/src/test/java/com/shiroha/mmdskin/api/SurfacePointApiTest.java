package com.shiroha.mmdskin.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SurfacePointApiTest {
    /** Two facing quads 0.6 apart (a sleeve's walls): front at z = +0.3 facing +z, back at z = -0.3 facing -z. */
    private static SurfacePointApi.Index sleeve() {
        float[] p = {
                -1, -1, .3f, 1, -1, .3f, 1, 1, .3f, -1, 1, .3f,
                -1, -1, -.3f, -1, 1, -.3f, 1, 1, -.3f, 1, -1, -.3f};
        int[] t = {0, 1, 2, 0, 2, 3, 4, 5, 6, 4, 6, 7};
        return new SurfacePointApi.Index(p, t);
    }

    @Test void nearestTriangleWithBarycentricWeights() {
        var hit = sleeve().nearest(.2f, -.1f, .35f, null);
        assertNotNull(hit);
        assertTrue(hit.triangle() < 2, "the front wall is nearest");
        assertEquals(1, hit.u() + hit.v() + hit.w(), 1e-9);
        assertFalse(hit.flip());
    }

    @Test void theNormalHintPrefersClothFacingTheSameWay() {
        // Slightly nearer the back wall, but the hole is on the front (normal +z).
        var hit = sleeve().nearest(0, 0, -.05f, new float[]{0, 0, 1});
        assertTrue(hit.triangle() < 2, "front wall chosen");
        var back = sleeve().nearest(0, 0, -.05f, new float[]{0, 0, -1});
        assertTrue(back.triangle() >= 2, "back wall chosen for a hole facing -z");
    }

    @Test void farPointsResolveToNothing() {
        assertNull(sleeve().nearest(0, 5, 0, null));
    }

    @Test void animationScaleAndHeat() {
        var a = new SurfaceCutoutApi.Animation(100, 20, .25f, 10, 0, 0, 1);
        assertEquals(.25f, a.scaleAt(100), 1e-6);
        assertEquals(1f, a.scaleAt(120), 1e-6);
        assertTrue(a.scaleAt(110) > .25f + .75f * .5f, "eases out");
        assertEquals(1f, a.heatAt(119), 0);
        assertEquals(.5f, a.heatAt(125), 1e-6);
        assertEquals(0f, a.heatAt(131), 0);
        assertTrue(a.finishedAt(130));
    }
}
