package com.shiroha.mmdskin.compat.cchat;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * Optional reflection bridge to CreatureChat (cchat) client-side speech presentation state.
 * Keeps MMDSkin completely decoupled from CreatureChat at compile time and runtime.
 */
public final class CChatSpeechBridge {
    private static final Logger LOGGER = LogManager.getLogger();

    public record SpeechObservation(
            UUID entityId,
            String utteranceId,
            String fullText,
            int visibleGlyphs,
            boolean complete,
            boolean pending) {
        public SpeechObservation(UUID entityId, String utteranceId, String fullText, int visibleGlyphs, boolean complete) {
            this(entityId, utteranceId, fullText, visibleGlyphs, complete, false);
        }

        public boolean isSpeaking() {
            return !pending && !complete && (visibleGlyphs > 0 || (fullText != null && !fullText.isBlank()));
        }
    }

    private static volatile boolean initialized;
    private static volatile boolean available;

    // com.owlmaddie.ui.NpcSpeechPresentation
    private static Method presentationSnapshotsMethod;
    private static Method presentationPendingMethod;
    private static Method snapshotUtteranceIdMethod;
    private static Method snapshotVisibleGlyphsMethod;
    private static Method snapshotCompleteMethod;

    // com.owlmaddie.chat.ChatDataManager / EntityChatData
    private static Method chatManagerClientInstanceMethod;
    private static Field chatDataMapField;
    private static Field entityCurrentMessageField;
    private static Field entityStatusField;
    private static Field entitySenderField;

    private static volatile Function<UUID, SpeechObservation> testProvider;

    private CChatSpeechBridge() {}

    public static void setTestProvider(Function<UUID, SpeechObservation> provider) {
        testProvider = provider;
    }

    public static boolean isAvailable() {
        if (testProvider != null) {
            return true;
        }
        ensureInitialized();
        return available;
    }

    public static SpeechObservation observe(UUID entityId) {
        if (entityId == null) {
            return null;
        }
        var override = testProvider;
        if (override != null) {
            return override.apply(entityId);
        }
        ensureInitialized();
        if (!available) {
            return null;
        }

        String fullText = readCurrentMessage(entityId);
        SpeechObservation presentation = readPresentationSnapshot(entityId, fullText);
        if (presentation != null && !presentation.complete()) {
            return presentation;
        }

        if (readPendingState(entityId)) {
            return new SpeechObservation(entityId, "pending", "", 0, false, true);
        }

        if (presentation != null) {
            return presentation;
        }
        return readFallbackChatData(entityId);
    }

    private static void ensureInitialized() {
        if (initialized) {
            return;
        }
        synchronized (CChatSpeechBridge.class) {
            if (initialized) {
                return;
            }
            boolean foundAny = false;
            try {
                Class<?> presentationClass = Class.forName("com.owlmaddie.ui.NpcSpeechPresentation");
                presentationSnapshotsMethod = presentationClass.getMethod("snapshots");
                try {
                    presentationPendingMethod = presentationClass.getMethod("pending", UUID.class);
                } catch (Throwable ignored) {
                    presentationPendingMethod = null;
                }
                Class<?> snapshotClass = Class.forName("com.owlmaddie.ui.NpcSpeechPresentation$Snapshot");
                snapshotUtteranceIdMethod = snapshotClass.getMethod("utteranceId");
                snapshotVisibleGlyphsMethod = snapshotClass.getMethod("visibleGlyphs");
                snapshotCompleteMethod = snapshotClass.getMethod("complete");
                foundAny = true;
            } catch (Throwable ignored) {
                presentationSnapshotsMethod = null;
                presentationPendingMethod = null;
            }

            try {
                Class<?> managerClass = Class.forName("com.owlmaddie.chat.ChatDataManager");
                chatManagerClientInstanceMethod = managerClass.getMethod("getClientInstance");
                chatDataMapField = managerClass.getField("entityChatDataMap");
                Class<?> entityDataClass = Class.forName("com.owlmaddie.chat.EntityChatData");
                entityCurrentMessageField = entityDataClass.getField("currentMessage");
                entityStatusField = entityDataClass.getField("status");
                entitySenderField = entityDataClass.getField("sender");
                foundAny = true;
            } catch (Throwable ignored) {
                chatManagerClientInstanceMethod = null;
            }

            available = foundAny;
            initialized = true;
            if (foundAny) {
                LOGGER.info("[MMDSkin] CreatureChat speech presentation bridge enabled (NpcSpeechPresentation={}, pending={}, ChatDataManager={})",
                        presentationSnapshotsMethod != null,
                        presentationPendingMethod != null,
                        chatManagerClientInstanceMethod != null);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static SpeechObservation readPresentationSnapshot(UUID entityId, String fullText) {
        if (presentationSnapshotsMethod == null) {
            return null;
        }
        try {
            Object rawMap = presentationSnapshotsMethod.invoke(null);
            if (!(rawMap instanceof Map<?, ?> map)) {
                return null;
            }
            Object snapshot = map.get(entityId);
            if (snapshot == null) {
                return null;
            }
            String utteranceId = String.valueOf(snapshotUtteranceIdMethod.invoke(snapshot));
            int visibleGlyphs = ((Number) snapshotVisibleGlyphsMethod.invoke(snapshot)).intValue();
            boolean complete = Boolean.TRUE.equals(snapshotCompleteMethod.invoke(snapshot));
            return new SpeechObservation(entityId, utteranceId, fullText == null ? "" : fullText, visibleGlyphs, complete, false);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean readPendingState(UUID entityId) {
        if (presentationPendingMethod != null) {
            try {
                if (Boolean.TRUE.equals(presentationPendingMethod.invoke(null, entityId))) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        Object data = lookupEntityChatData(entityId);
        if (data != null && entityStatusField != null) {
            try {
                Object status = entityStatusField.get(data);
                if (status != null && "PENDING".equals(status.toString())) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static String readCurrentMessage(UUID entityId) {
        Object data = lookupEntityChatData(entityId);
        if (data == null || entityCurrentMessageField == null) {
            return "";
        }
        try {
            Object msg = entityCurrentMessageField.get(data);
            return msg instanceof String s ? s : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static SpeechObservation readFallbackChatData(UUID entityId) {
        if (presentationSnapshotsMethod != null) {
            return null;
        }
        Object data = lookupEntityChatData(entityId);
        if (data == null) {
            return null;
        }
        try {
            Object status = entityStatusField.get(data);
            Object sender = entitySenderField.get(data);
            Object msgObj = entityCurrentMessageField.get(data);
            if (status == null) {
                return null;
            }
            if ("PENDING".equals(status.toString())) {
                return new SpeechObservation(entityId, "pending", "", 0, false, true);
            }
            if (sender == null || !(msgObj instanceof String msg) || msg.isBlank()) {
                return null;
            }
            if ("DISPLAY".equals(status.toString()) && "ASSISTANT".equals(sender.toString())) {
                return new SpeechObservation(entityId, Integer.toHexString(msg.hashCode()), msg, msg.length(), false, false);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Object lookupEntityChatData(UUID entityId) {
        if (chatManagerClientInstanceMethod == null || chatDataMapField == null) {
            return null;
        }
        try {
            Object manager = chatManagerClientInstanceMethod.invoke(null);
            if (manager == null) {
                return null;
            }
            Object mapObj = chatDataMapField.get(manager);
            if (mapObj instanceof Map<?, ?> map) {
                return map.get(entityId.toString());
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
