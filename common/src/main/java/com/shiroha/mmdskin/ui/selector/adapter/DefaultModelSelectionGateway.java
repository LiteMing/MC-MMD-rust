package com.shiroha.mmdskin.ui.selector.adapter;

import com.google.gson.JsonParser;
import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.entity.NearbyMmdEntities;
import com.shiroha.mmdskin.player.sync.EntityModelBindingRequestService;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import com.shiroha.mmdskin.ui.config.ModelSelectorConfig;
import com.shiroha.mmdskin.ui.selector.port.ModelSelectionGateway;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;

public class DefaultModelSelectionGateway implements ModelSelectionGateway {
    @Override
    public List<ModelOption> loadAvailableModels() {
        var labels = readLabels(PathConstants.getSkinRootDir().toPath().resolve("model_labels.local.json"));
        return ModelCatalogEntry.scanModels().stream()
                .map(entry -> option(entry, labels))
                .sorted(Comparator.comparing(ModelOption::displayName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    // Local pack metadata is presentation-only. Model IDs, bindings and transfer hashes stay independent.
    static Map<String, String> readLabels(Path file) {
        if (!Files.isRegularFile(file)) return Map.of();
        var labels = new HashMap<String, String>();
        try {
            if (Files.size(file) > 512 * 1024) return Map.of();
            var root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            for (var entry : root.entrySet()) {
                var value = entry.getValue();
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) continue;
                String text = value.getAsString().strip();
                if (!text.isEmpty() && text.length() <= 200 && text.chars().noneMatch(Character::isISOControl))
                    labels.put(entry.getKey(), text);
            }
        } catch (IOException | RuntimeException invalid) {
            com.mojang.logging.LogUtils.getLogger().warn("Cannot read model labels from {}",file,invalid);
            return Map.of();
        }
        return labels;
    }

    static ModelOption option(ModelCatalogEntry entry, Map<String, String> labels) {
        String fallback = entry.isPMD() || entry.isVRM() ? entry.getDisplayName()
                : new File(entry.getFolderPath()).getName() + " / " + entry.getModelFileName();
        String label = labels.get(entry.getFolderName());
        return new ModelOption(entry.getFolderName(), label == null ? fallback : label + " · " + fallback);
    }

    @Override
    public void refreshModelCatalog() {
        ModelCatalogEntry.invalidateCache();
    }

    @Override
    public String getSelectedModel() {
        var player = Minecraft.getInstance().player;
        return player == null ? ModelSelectorConfig.getInstance().getSelectedModel()
                : PlayerModelSyncService.getPlayerModel(player.getUUID(), player.getName().getString(), true);
    }

    @Override
    public boolean requestLocalSelection(String modelName) {
        var player = Minecraft.getInstance().player;
        return player != null && EntityModelBindingRequestService.request(player.getId(), player.getUUID(), modelName);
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
