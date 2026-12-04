package com.shiroha.mmdskin.stage.domain.model;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public final class StageDescriptor {
    private String packName;
    private List<String> motionFiles = new ArrayList<>();
    private String cameraFile;
    private String audioFile;
    private StageOrigin origin;

    public StageOrigin getOrigin() { return origin; }
    public void setOrigin(StageOrigin origin) { this.origin = origin; }
    private Map<String, String> entityMotions = Map.of();
    private Map<String, String> entityExpressions = Map.of();

    public StageDescriptor() {
    }

    public StageDescriptor(String packName, List<String> motionFiles, String cameraFile, String audioFile) {
        this.packName = packName;
        this.motionFiles = motionFiles != null ? new ArrayList<>(motionFiles) : new ArrayList<>();
        this.cameraFile = cameraFile;
        this.audioFile = audioFile;
    }

    public String getPackName() {
        return packName;
    }

    public void setPackName(String packName) {
        this.packName = packName;
    }

    public List<String> getMotionFiles() {
        return Collections.unmodifiableList(motionFiles);
    }

    public void setMotionFiles(List<String> motionFiles) {
        this.motionFiles = motionFiles != null ? new ArrayList<>(motionFiles) : new ArrayList<>();
    }

    public String getCameraFile() {
        return cameraFile;
    }

    public void setCameraFile(String cameraFile) {
        this.cameraFile = cameraFile;
    }

    public String getAudioFile() {
        return audioFile;
    }

    public void setAudioFile(String audioFile) {
        this.audioFile = audioFile;
    }

    public boolean hasMotion() {
        return !motionFiles.isEmpty();
    }

    public StageDescriptor copy() {
        var descriptor = new StageDescriptor(packName, motionFiles, cameraFile, audioFile);
        descriptor.setOrigin(origin);
        descriptor.setEntityMotions(getEntityMotions());
        descriptor.setEntityExpressions(getEntityExpressions());
        return descriptor;
    }

    public Map<String, String> getEntityMotions() {
        return entityMotions == null ? Map.of() : Collections.unmodifiableMap(entityMotions);
    }

    public void setEntityMotions(Map<String, String> motions) {
        entityMotions = new java.util.LinkedHashMap<>(motions);
    }

    public Map<String, String> getEntityExpressions() {
        return entityExpressions == null ? Map.of() : Collections.unmodifiableMap(entityExpressions);
    }

    public void setEntityExpressions(Map<String, String> expressions) {
        entityExpressions = Map.copyOf(expressions);
    }

    public boolean isValid() {
        if (!isSafeName(packName) || motionFiles.isEmpty()) {
            return false;
        }
        for (String motionFile : motionFiles) {
            if (!isMotionFileName(motionFile)) {
                return false;
            }
        }
        var assignments = getEntityMotions();
        return (cameraFile == null || cameraFile.isEmpty() || isMotionFileName(cameraFile)) && (audioFile == null || audioFile.isEmpty() || isAudioFileName(audioFile))
                && assignments.keySet().containsAll(getEntityExpressions().keySet())
                && getEntityExpressions().values().stream().allMatch(StageDescriptor::isMotionFileName)
                && assignments.size() <= 16
                && assignments.values().stream().allMatch(StageDescriptor::isMotionFileName);
    }

    public static boolean isMotionFileName(String name) {
        return isRelativeAssetName(name) && name.length() <= 255
                && name.toLowerCase(java.util.Locale.ROOT).endsWith(".vmd");
    }

    private static boolean isRelativeAssetName(String name) {
        if (name == null || name.isEmpty() || name.chars().anyMatch(ch ->
                Character.isISOControl(ch) || "\\:*?\"<>|".indexOf(ch) >= 0)) return false;
        for (String part : name.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
        }
        return true;
    }

    public static boolean isAudioFileName(String name) {
        if (!isRelativeAssetName(name)) return false;
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        for (String extension : com.shiroha.mmdskin.config.PathConstants.AUDIO_EXTENSIONS) {
            if (lower.endsWith(extension)) return true;
        }
        return false;
    }

    public String resolveAudioPath(File stageDir) {
        return isAudioFileName(audioFile) ? resolveAsset(stageDir, audioFile) : null;
    }

    public static String resolveMotionPath(File stageDir, String name) {
        return isMotionFileName(name) ? resolveAsset(stageDir, name) : null;
    }

    private static String resolveAsset(File stageDir, String name) {
        if (stageDir == null) return null;
        try {
            var root = stageDir.toPath().toRealPath();
            var file = root.resolve(name).toRealPath();
            return file.startsWith(root) && java.nio.file.Files.isRegularFile(file) ? file.toString() : null;
        } catch (java.io.IOException | java.nio.file.InvalidPathException unavailable) {
            return null;
        }
    }

    private static boolean isSafeName(String name) {
        return name != null && !name.isEmpty()
                && !name.contains("..")
                && !name.contains("/")
                && !name.contains("\\");
    }
}
