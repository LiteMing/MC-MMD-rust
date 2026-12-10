package com.shiroha.mmdskin.render.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class EntityHitboxScaleTest {
    @Test void playerSizedTypesKeepTheModelsOwnProportion() {
        for (float height : new float[]{1.8f, 1.95f, 1.5f, 2.2f, 1.45f})
            assertEquals(1f, EntityHitboxScale.forHeight(height), "height " + height);
    }

    @Test void clearlyLargerOrSmallerTypesScaleByStandingHeight() {
        assertEquals(12f / 1.8f, EntityHitboxScale.forHeight(12f), 1e-5, "minecraft:giant");
        assertEquals(2.9f / 1.8f, EntityHitboxScale.forHeight(2.9f), 1e-5, "iron golem");
        assertEquals(0.7f / 1.8f, EntityHitboxScale.forHeight(0.7f), 1e-5, "chicken");
    }

    @Test void extremesAndInvalidHeightsAreBounded() {
        assertEquals(EntityHitboxScale.MIN, EntityHitboxScale.forHeight(0.05f));
        assertEquals(EntityHitboxScale.MAX, EntityHitboxScale.forHeight(40f));
        assertEquals(1f, EntityHitboxScale.forHeight(0f));
        assertEquals(1f, EntityHitboxScale.forHeight(Float.NaN));
    }
}
