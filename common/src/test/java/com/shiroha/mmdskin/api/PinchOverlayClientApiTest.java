package com.shiroha.mmdskin.api;

import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PinchOverlayClientApiTest {
    @AfterEach
    void clearListeners() {
        PinchOverlayClientApi.unregister("test:pinch");
        PinchOverlayClientApi.unregister("test:failure");
    }

    @Test
    void publishesOneImmutableClientEventAndClampsTheOverlayStrength() {
        UUID entity = UUID.randomUUID();
        var events = new ArrayList<Map<String, Object>>();
        PinchOverlayClientApi.register("test:pinch", events::add);

        PinchOverlayClientApi.publish(entity, "sanae", "肌", 1.4f);

        assertEquals(1, events.size());
        assertEquals(entity.toString(), events.get(0).get("entityId"));
        assertEquals("sanae", events.get(0).get("model"));
        assertEquals("肌", events.get(0).get("material"));
        assertEquals(1.0f, events.get(0).get("intensity"));
        assertThrows(UnsupportedOperationException.class, () -> events.get(0).put("model", "reimu"));
    }

    @Test
    void listenerFailureDoesNotPreventLaterClientListeners() {
        var events = new ArrayList<Map<String, Object>>();
        PinchOverlayClientApi.register("test:failure", ignored -> {
            throw new IllegalStateException("test failure");
        });
        PinchOverlayClientApi.register("test:pinch", events::add);

        PinchOverlayClientApi.publish(UUID.randomUUID(), "sanae", "skin", 0.2f);

        assertEquals(1, events.size());
    }
}
