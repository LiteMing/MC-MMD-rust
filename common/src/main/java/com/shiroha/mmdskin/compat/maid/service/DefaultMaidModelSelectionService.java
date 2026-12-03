/** 文件职责：编排女仆模型选择后的绑定、语音事件与远端同步。 */
package com.shiroha.mmdskin.compat.maid.service;

import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.compat.maid.network.MaidModelNetworkHandler;
import com.shiroha.mmdskin.compat.maid.runtime.MaidMMDModelManager;
import com.shiroha.mmdskin.config.UIConstants;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

public class DefaultMaidModelSelectionService implements MaidModelSelectionService {
    private final Supplier<List<ModelOption>> availableModelsSupplier;
    private final Function<UUID, String> currentModelReader;
    private final MaidModelBindingPort bindingPort;
    private final MaidModelSyncPort syncPort;

    public DefaultMaidModelSelectionService() {
        this(DefaultMaidModelSelectionService::scanAvailableModels, MaidMMDModelManager::getBindingModelName,
                MaidMMDModelManager::bindModel, MaidModelNetworkHandler.getInstance());
    }

    DefaultMaidModelSelectionService(Supplier<List<ModelOption>> availableModelsSupplier,
                                     Function<UUID, String> currentModelReader,
                                     MaidModelBindingPort bindingPort,
                                     MaidModelSyncPort syncPort) {
        this.availableModelsSupplier = Objects.requireNonNull(availableModelsSupplier, "availableModelsSupplier");
        this.currentModelReader = Objects.requireNonNull(currentModelReader, "currentModelReader");
        this.bindingPort = Objects.requireNonNull(bindingPort, "bindingPort");
        this.syncPort = Objects.requireNonNull(syncPort, "syncPort");
    }

    @Override
    public List<ModelOption> loadAvailableModels() {
        return List.copyOf(availableModelsSupplier.get());
    }

    @Override
    public String getCurrentModel(UUID maidUUID) {
        String currentModel = currentModelReader.apply(maidUUID);
        return currentModel == null || currentModel.isEmpty() ? UIConstants.DEFAULT_MODEL_NAME : currentModel;
    }

    @Override
    public void selectModel(UUID maidUUID, int maidEntityId, String modelName) {
        if (maidUUID == null || modelName == null || modelName.isEmpty()) {
            return;
        }
        bindingPort.bindModel(maidUUID, modelName);
        syncPort.syncMaidModel(maidEntityId, modelName);
    }

    private static List<ModelOption> scanAvailableModels() {
        List<ModelOption> models = new ArrayList<>();
        models.add(new ModelOption(UIConstants.DEFAULT_MODEL_NAME, UIConstants.DEFAULT_MODEL_NAME));
        for (ModelCatalogEntry info : ModelCatalogEntry.scanModels()) {
            models.add(new ModelOption(info.getFolderName(), info.getDisplayName()));
        }
        return models;
    }

    interface MaidModelBindingPort {
        void bindModel(UUID maidUUID, String modelName);
    }
}
