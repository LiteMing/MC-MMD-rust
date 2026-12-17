package com.shiroha.mmdskin.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

import org.apache.logging.log4j.LogManager;

/** Client-local notification when a skin pinch overlay first becomes visible. */
public final class PinchOverlayClientApi {
    private static final Map<String, Consumer<Map<String, Object>>> LISTENERS = new LinkedHashMap<>();

    private PinchOverlayClientApi() {}

    public static synchronized void register(String id, Consumer<Map<String, Object>> listener) {
        LISTENERS.put(Objects.requireNonNull(id), Objects.requireNonNull(listener));
    }

    public static synchronized void unregister(String id) {
        LISTENERS.remove(id);
    }

    public static void publish(UUID entityId, String model, String material, float intensity) {
        if (entityId == null) return;
        Map<String, Object> event = Map.of(
                "entityId", entityId.toString(),
                "model", model == null ? "" : model,
                "material", material == null ? "" : material,
                "intensity", Math.max(0.0f, Math.min(1.0f, intensity)));
        List<Consumer<Map<String, Object>>> listeners;
        synchronized (PinchOverlayClientApi.class) {
            listeners = List.copyOf(LISTENERS.values());
        }
        for (Consumer<Map<String, Object>> listener : listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException failure) {
                LogManager.getLogger().warn("Client pinch overlay listener failed", failure);
            }
        }
    }
}
