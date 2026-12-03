package com.shiroha.mmdskin.ui.selector.adapter;

import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.entity.NearbyMmdEntities;
import com.shiroha.mmdskin.player.sync.EntityModelBindingRequestService;
import com.shiroha.mmdskin.ui.config.ModelSelectorConfig;
import com.shiroha.mmdskin.ui.selector.port.ModelSelectionGateway;

import java.io.File;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;

public class DefaultModelSelectionGateway implements ModelSelectionGateway {
    @Override
    public List<ModelOption> loadAvailableModels() {
        return ModelCatalogEntry.scanModels().stream()
                .map(entry -> new ModelOption(entry.getFolderName(), entry.isPMD() || entry.isVRM()
                        ? entry.getDisplayName()
                        : new File(entry.getFolderPath()).getName() + " / " + entry.getModelFileName()))
                .sorted(Comparator.comparing(ModelOption::displayName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    @Override
    public void refreshModelCatalog() {
        ModelCatalogEntry.invalidateCache();
    }

    @Override
    public String getSelectedModel() {
        return ModelSelectorConfig.getInstance().getSelectedModel();
    }

    @Override
    public void setSelectedModel(String modelName) {
        ModelSelectorConfig.getInstance().setSelectedModel(modelName);
    }

    @Override
    public String getQuickSlotModel(int slot) {
        return ModelSelectorConfig.getInstance().getQuickSlotModel(slot);
    }

    @Override
    public List<ModelEntityTarget> loadEntityTargets() {
        return NearbyMmdEntities.scan(true);
    }

    @Override
    public boolean canBindEntityModels() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.player != null && minecraft.player.hasPermissions(2);
    }

    @Override
    public boolean requestEntityModelBinding(ModelEntityTarget target, String modelName) {
        return canBindEntityModels()
                && EntityModelBindingRequestService.request(target.entityId(), target.uuid(), modelName);
    }
}
