package com.shiroha.mmdskin.ui.selector.port;

import com.shiroha.mmdskin.entity.ModelEntityTarget;
import java.util.List;

public interface ModelSelectionGateway {
    List<ModelOption> loadAvailableModels();

    void refreshModelCatalog();

    String getSelectedModel();

    boolean requestLocalSelection(String modelName);

    void setSelectedModel(String modelName);

    String getQuickSlotModel(int slot);

    List<ModelEntityTarget> loadEntityTargets();

    boolean canBindEntityModels();

    boolean requestEntityModelBinding(ModelEntityTarget target, String modelName);

    record ModelOption(String id, String displayName) {}
}
