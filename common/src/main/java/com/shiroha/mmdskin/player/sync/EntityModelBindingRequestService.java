package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.config.UIConstants;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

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

    /** Only an explicit self request may release an ordinary assignment. Login declarations never do. */
    public static void apply(ServerPlayer sender, int entityId, UUID entityUuid, String modelName,
                             boolean resetToDefault, Consumer<String> confirmSelf) {
        if (sender == null) return;
        if (!sender.hasPermissions(2)) {
            sender.sendSystemMessage(Component.translatable("message.mmdskin.model_selector.permission_required"));
            return;
        }
        if (!resetToDefault && !ModelStateApi.isValidId(modelName)) return;
        var target = sender.serverLevel().getEntity(entityId);
        if (!(target instanceof LivingEntity living) || !living.getUUID().equals(entityUuid)) return;
        if (ModelStateApi.isForced(living)) {
            sender.sendSystemMessage(Component.translatable("message.mmdskin.model_selector.forced"));
            return;
        }
        if (living == sender) {
            if (ModelStateApi.resetToDefault(sender)) {
                confirmSelf.accept(resetToDefault ? UIConstants.DEFAULT_MODEL_NAME : modelName);
            }
        } else if (resetToDefault) {
            ModelStateApi.resetToDefault(living);
        } else {
            ModelStateApi.assignModel(living, modelName);
        }
    }
}
