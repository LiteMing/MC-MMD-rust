package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.config.UIConstants;
import java.util.UUID;

public final class EntityModelBindingRequestService {
    @FunctionalInterface
    public interface Sender {
        boolean send(int entityId, UUID entityUuid, String modelName, boolean resetToDefault);
    }

    private static volatile Sender sender;

    private EntityModelBindingRequestService() {
    }

    public static void setSender(Sender nextSender) {
        sender = nextSender;
    }

    public static boolean request(int entityId, UUID entityUuid, String modelName) {
        Sender currentSender = sender;
        boolean resetToDefault = UIConstants.DEFAULT_MODEL_NAME.equals(modelName);
        if (entityId < 0 || entityUuid == null || currentSender == null
                || (!resetToDefault && !ModelStateApi.isValidId(modelName))) {
            return false;
        }
        return currentSender.send(entityId, entityUuid, resetToDefault ? "" : modelName, resetToDefault);
    }
}
