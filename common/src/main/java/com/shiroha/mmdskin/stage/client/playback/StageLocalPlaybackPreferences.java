package com.shiroha.mmdskin.stage.client.playback;

import com.shiroha.mmdskin.stage.domain.model.StageDescriptor;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class StageLocalPlaybackPreferences {
    private static final StageLocalPlaybackPreferences INSTANCE = new StageLocalPlaybackPreferences();

    private boolean customMotionEnabled;
    private final Map<String, String> stageAudio = new HashMap<>();

    public synchronized String stageAudio(String packName) {
        return stageAudio.get(packName);
    }

    public synchronized void setStageAudio(String packName, String fileName) {
        if (fileName == null) stageAudio.remove(packName);
        else stageAudio.put(packName, fileName);
    }
    private final Map<String, String> hostExpressions = new HashMap<>();
    private final Map<UUID, EntityMotion> entityExpressions = new HashMap<>();

    public synchronized String hostExpression(String pack) {
        return hostExpressions.get(pack);
    }

    public synchronized void setHostExpression(String pack, String name) {
        if (name == null) hostExpressions.remove(pack);
        else if (StageDescriptor.isMotionFileName(name)) hostExpressions.put(pack, name);
    }

    public synchronized String entityExpression(String pack, UUID entity) {
        EntityMotion motion = entityExpressions.get(entity);
        return motion != null && motion.packName().equals(pack) ? motion.fileName() : null;
    }

    public synchronized void setEntityExpression(String pack, UUID entity, String name) {
        if (!selectedStageEntities.contains(entity)) return;
        if (isSafeName(pack) && StageDescriptor.isMotionFileName(name)) {
            entityExpressions.put(entity, new EntityMotion(pack, name));
        } else {
            entityExpressions.remove(entity);
        }
    }

    private String selectedPackName;
    private final LinkedHashSet<String> selectedMotionFiles = new LinkedHashSet<>();
    private final LinkedHashSet<UUID> selectedStageEntities = new LinkedHashSet<>();
    private final Map<UUID, EntityMotion> entityMotionFiles = new HashMap<>();

    private record EntityMotion(String packName, String fileName) {}

    private StageLocalPlaybackPreferences() {
    }

    public static StageLocalPlaybackPreferences getInstance() {
        return INSTANCE;
    }

    public synchronized boolean isCustomMotionEnabled() {
        return customMotionEnabled;
    }

    public synchronized void setCustomMotionEnabled(boolean enabled) {
        this.customMotionEnabled = enabled;
    }

    public synchronized List<String> getSelectedMotionFiles() {
        return new ArrayList<>(selectedMotionFiles);
    }

    public synchronized String getSelectedPackName() {
        return selectedPackName;
    }

    public synchronized List<UUID> getSelectedStageEntities() {
        return List.copyOf(selectedStageEntities);
    }

    public synchronized boolean isStageEntitySelected(UUID entityId) {
        return entityId != null && selectedStageEntities.contains(entityId);
    }

    public synchronized void toggleStageEntity(UUID entityId) {
        if (entityId == null) return;
        if (!selectedStageEntities.add(entityId)) {
            selectedStageEntities.remove(entityId);
            entityMotionFiles.remove(entityId);
            entityExpressions.remove(entityId);
        }
    }

    public synchronized String entityMotion(String packName, UUID entityId) {
        EntityMotion motion = entityMotionFiles.get(entityId);
        return motion != null && motion.packName().equals(packName) ? motion.fileName() : null;
    }

    public synchronized void setEntityMotion(String packName, UUID entityId, String motion) {
        if (!selectedStageEntities.contains(entityId)) return;
        if (isSafeName(packName) && StageDescriptor.isMotionFileName(motion)) {
            entityMotionFiles.put(entityId, new EntityMotion(packName, motion));
        } else {
            entityMotionFiles.remove(entityId);
        }
    }

    public synchronized void retainStageEntities(Collection<UUID> entityIds) {
        if (entityIds == null) {
            selectedStageEntities.clear();
        } else {
            selectedStageEntities.retainAll(entityIds);
        }
        entityMotionFiles.keySet().retainAll(selectedStageEntities);
        entityExpressions.keySet().retainAll(selectedStageEntities);
    }

    public synchronized void setSelectedPackName(String packName) {
        String next = isSafeName(packName) ? packName : null;
        if (!java.util.Objects.equals(next, selectedPackName)) selectedMotionFiles.clear();
        selectedPackName = next;
    }

    public synchronized boolean isSelected(String fileName) {
        return fileName != null && selectedMotionFiles.contains(fileName);
    }

    public synchronized void setGuestClips(String body, String face) {
        selectedMotionFiles.clear();
        if (StageDescriptor.isMotionFileName(body)) selectedMotionFiles.add(body);
        if (StageDescriptor.isMotionFileName(face)) selectedMotionFiles.add(face);
    }

    public synchronized void retainAvailableMotionFiles(Collection<String> availableMotionFiles) {
        if (availableMotionFiles == null || availableMotionFiles.isEmpty()) {
            selectedMotionFiles.clear();
            return;
        }

        Set<String> available = new LinkedHashSet<>();
        for (String fileName : availableMotionFiles) {
            if (StageDescriptor.isMotionFileName(fileName)) {
                available.add(fileName);
            }
        }
        selectedMotionFiles.retainAll(available);
    }

    public synchronized StageDescriptor resolveDescriptor(StageDescriptor baseDescriptor, File stageDir) {
        if (baseDescriptor == null) {
            return null;
        }

        StageDescriptor resolved = baseDescriptor.copy();
        if (!customMotionEnabled || selectedMotionFiles.isEmpty() || stageDir == null || !stageDir.isDirectory()) {
            return resolved;
        }

        List<String> availableSelections = new ArrayList<>();
        for (String fileName : selectedMotionFiles) {
            if (!StageDescriptor.isMotionFileName(fileName)) {
                continue;
            }
            if (StageDescriptor.resolveMotionPath(stageDir, fileName) != null) {
                availableSelections.add(fileName);
            }
        }

        if (!availableSelections.isEmpty()) {
            resolved.setMotionFiles(availableSelections);
        }
        return resolved;
    }

    public synchronized void reset() {
        customMotionEnabled = false;
        selectedPackName = null;
        selectedMotionFiles.clear();
        selectedStageEntities.clear();
        entityMotionFiles.clear();
        entityExpressions.clear();
        hostExpressions.clear();
    }

    private static boolean isSafeName(String fileName) {
        return fileName != null && !fileName.isEmpty()
                && !fileName.contains("..")
                && !fileName.contains("/")
                && !fileName.contains("\\");
    }
}
