package com.shiroha.mmdskin.api;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelStateApiTest {
    @Test
    void acceptsUnicodeModelFolderNamesAndOptionalAnimations() {
        var state = new ModelStateApi.State("宝改-幽々子", "", false);
        assertEquals("宝改-幽々子", state.modelId());
        assertEquals("", state.animationId());
        assertFalse(state.loop());
    }

    @Test
    void rejectsPathsAndNativeClipSelectors() {
        assertThrows(IllegalArgumentException.class, () -> new ModelStateApi.State("../model", "", true));
        assertThrows(IllegalArgumentException.class, () -> new ModelStateApi.State("model", "C:\\animation", true));
        assertThrows(IllegalArgumentException.class, () -> new ModelStateApi.State("model", "file#clip", true));
        assertThrows(IllegalArgumentException.class, () -> new ModelStateApi.State("x".repeat(129), "", true));
    }

    @Test
    void encodesAndDecodesPersistentStateTag() {
        var original = new ModelStateApi.State("宝改-幽々子", "dance_01", false);
        CompoundTag encoded = ModelStateApi.encodeState(original);
        ModelStateApi.State decoded = ModelStateApi.decodeState(encoded);
        assertEquals(original, decoded);

        CompoundTag minimal = new CompoundTag();
        minimal.putString("model", "Reimu");
        ModelStateApi.State minimalDecoded = ModelStateApi.decodeState(minimal);
        assertNotNull(minimalDecoded);
        assertEquals("Reimu", minimalDecoded.modelId());
        assertEquals("", minimalDecoded.animationId());
        assertTrue(minimalDecoded.loop());
    }

    @Test
    void returnsNullForCorruptOrInvalidStateTag() {
        CompoundTag invalid = new CompoundTag();
        invalid.putString("model", "../escape");
        assertNull(ModelStateApi.decodeState(invalid));
        assertNull(ModelStateApi.decodeState(new CompoundTag()));
        assertNull(ModelStateApi.decodeState(null));
    }
}
