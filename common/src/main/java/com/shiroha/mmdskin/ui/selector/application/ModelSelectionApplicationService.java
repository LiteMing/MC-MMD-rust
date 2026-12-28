/* 职责：管理玩家模型选择与快速切换。 */
package com.shiroha.mmdskin.ui.selector.application;

import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.ui.selector.port.ModelSelectionGateway;
import com.shiroha.mmdskin.ui.selector.port.ModelSelectionRuntimeGateway;

import java.util.ArrayList;
import java.util.List;

public class ModelSelectionApplicationService {
    private final ModelSelectionGateway gateway;
    private final ModelSelectionRuntimeGateway runtimeGateway;

    public ModelSelectionApplicationService(ModelSelectionGateway gateway,
                                            ModelSelectionRuntimeGateway runtimeGateway) {
        this.gateway = gateway;
        this.runtimeGateway = runtimeGateway;
    }

    public List<ModelCard> loadModelCards() {
        List<ModelCard> cards = new ArrayList<>();
        cards.add(new ModelCard(UIConstants.DEFAULT_MODEL_NAME, UIConstants.DEFAULT_MODEL_NAME, false));
        for (var model : gateway.loadAvailableModels()) {
            cards.add(new ModelCard(model.id(), model.displayName(), true));
        }
        return cards;
    }

    public String getCurrentModel() {
        return gateway.getSelectedModel();
    }

    public List<ModelEntityTarget> loadEntityTargets() {
        return gateway.loadEntityTargets();
    }

    public boolean canBindEntityModels() {
        return gateway.canBindEntityModels();
    }

    public boolean selectModelForTarget(ModelEntityTarget target, String modelName) {
        if (target == null || modelName == null || !canBindEntityModels()) return false;
        if (target.localPlayer()) {
            return gateway.requestLocalSelection(modelName);
        }
        return gateway.requestEntityModelBinding(target, modelName);
    }

    public void refreshModelCatalog() {
        gateway.refreshModelCatalog();
    }

    public void confirmSelection(String modelName) {
        gateway.setSelectedModel(modelName);
        runtimeGateway.afterLocalModelSelection(modelName);
    }

    public QuickSwitchResult switchToSlot(int slot) {
        String modelName = gateway.getQuickSlotModel(slot);
        if (modelName == null || modelName.isEmpty()) {
            return new QuickSwitchResult(QuickSwitchStatus.UNBOUND, null);
        }

        if (!canBindEntityModels()) return new QuickSwitchResult(QuickSwitchStatus.DENIED, null);
        String choice = modelName.equals(gateway.getSelectedModel()) ? UIConstants.DEFAULT_MODEL_NAME : modelName;
        if (!gateway.requestLocalSelection(choice)) return new QuickSwitchResult(QuickSwitchStatus.FAILED, null);
        return new QuickSwitchResult(QuickSwitchStatus.REQUESTED, choice);
    }

    public record ModelCard(String modelId, String displayName, boolean configurable) {
    }

    public record QuickSwitchResult(QuickSwitchStatus status, String targetModelName) {
    }

    public enum QuickSwitchStatus {
        UNBOUND,
        DENIED,
        FAILED,
        REQUESTED
    }
}
