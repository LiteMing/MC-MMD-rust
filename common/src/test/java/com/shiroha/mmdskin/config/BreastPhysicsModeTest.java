package com.shiroha.mmdskin.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BreastPhysicsModeTest {
    @Test
    void defaultsToLightweightForExistingConfigs() {
        ConfigData data = new ConfigData();
        data.normalize();

        assertEquals(BreastPhysicsMode.LIGHTWEIGHT, data.breastPhysicsMode);
        assertEquals(BreastPhysicsMode.LIGHTWEIGHT.nativeValue(),
                PhysicsConfigSnapshot.from(data).breastPhysicsMode());
    }

    @Test
    void snapshotsExtendedModeForNativeRuntime() {
        ConfigData data = new ConfigData();
        data.breastPhysicsMode = BreastPhysicsMode.MMD_EXTENDED;

        assertEquals(BreastPhysicsMode.MMD_EXTENDED.nativeValue(),
                PhysicsConfigSnapshot.from(data).breastPhysicsMode());
    }

    @Test
    void normalizesMissingModeToLightweight() {
        ConfigData data = new ConfigData();
        data.breastPhysicsMode = null;

        data.normalize();

        assertEquals(BreastPhysicsMode.LIGHTWEIGHT, data.breastPhysicsMode);
    }

    @Test
    void snapshotsNullModeAsLightweightBeforeNormalization() {
        ConfigData data = new ConfigData();
        data.breastPhysicsMode = null;

        assertEquals(BreastPhysicsMode.LIGHTWEIGHT.nativeValue(),
                PhysicsConfigSnapshot.from(data).breastPhysicsMode());
    }
}
