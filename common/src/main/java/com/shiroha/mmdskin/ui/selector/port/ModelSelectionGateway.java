package com.shiroha.mmdskin.ui.selector.port;

import com.shiroha.mmdskin.entity.ModelEntityTarget;
import java.util.List;

public interface ModelSelectionGateway {
    List<String> loadAvailableModelNames();

    void refreshModelCatalog();

    String getSelectedModel();

    void setSelectedModel(String modelName);

    String getQuickSlotModel(int slot);

    List<ModelEntityTarget> loadEntityTargets();

    boolean canBindEntityModels();

    boolean requestEntityModelBinding(ModelEntityTarget target, String modelName);
}
