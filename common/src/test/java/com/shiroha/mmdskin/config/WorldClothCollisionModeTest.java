package com.shiroha.mmdskin.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorldClothCollisionModeTest {
    @Test
    void migratesLegacyBooleanWhenModeIsMissing() {
        assertEquals(WorldClothCollisionMode.OFF, WorldClothCollisionMode.fromName(null, false));
        assertEquals(WorldClothCollisionMode.FAST, WorldClothCollisionMode.fromName(null, true));
        assertEquals(WorldClothCollisionMode.FAST, WorldClothCollisionMode.fromName(" ", true));
        assertEquals(WorldClothCollisionMode.MESH_CLOTH, WorldClothCollisionMode.fromName("mesh_cloth", false));
        assertEquals(WorldClothCollisionMode.OFF, WorldClothCollisionMode.fromName("OFF", true));
    }

    @Test
    void configDataNormalizeSynchronizesModeAndLegacyFlag() {
        ConfigData legacyEnabled = new ConfigData();
        legacyEnabled.worldClothCollisionEnabled = true;
        legacyEnabled.worldClothCollisionMode = null;
        legacyEnabled.normalize();
        assertEquals(WorldClothCollisionMode.FAST.name(), legacyEnabled.worldClothCollisionMode);
        assertTrue(legacyEnabled.worldClothCollisionEnabled);

        ConfigData meshCloth = new ConfigData();
        meshCloth.worldClothCollisionEnabled = false;
        meshCloth.worldClothCollisionMode = "MESH_CLOTH";
        meshCloth.normalize();
        assertEquals(WorldClothCollisionMode.MESH_CLOTH.name(), meshCloth.worldClothCollisionMode);
        assertTrue(meshCloth.worldClothCollisionEnabled);

        ConfigData explicitOff = new ConfigData();
        explicitOff.worldClothCollisionEnabled = true;
        explicitOff.worldClothCollisionMode = "OFF";
        explicitOff.normalize();
        assertEquals(WorldClothCollisionMode.OFF.name(), explicitOff.worldClothCollisionMode);
        assertFalse(explicitOff.worldClothCollisionEnabled);
    }
}
