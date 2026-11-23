package com.shiroha.mmdskin.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
}
