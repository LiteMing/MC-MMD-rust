package com.shiroha.mmdskin.config;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.shiroha.mmdskin.stage.domain.model.StageDescriptor;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 舞台包数据类
 */

public class StagePack {
    private static final Logger logger = LogManager.getLogger();

    @FunctionalInterface
    public interface VmdFileInspector {

        boolean[] inspect(String filePath);
    }

    private final String name;
    private final String folderPath;
    private final List<VmdFileInfo> vmdFiles;
    private final List<AudioFileInfo> audioFiles;

    public StagePack(String name, String folderPath, List<VmdFileInfo> vmdFiles, List<AudioFileInfo> audioFiles) {
        this.name = name;
        this.folderPath = folderPath;
        this.vmdFiles = Collections.unmodifiableList(vmdFiles);
        this.audioFiles = Collections.unmodifiableList(audioFiles);
    }

    public String getName() { return name; }
    public String getFolderPath() { return folderPath; }
    public List<VmdFileInfo> getVmdFiles() { return vmdFiles; }
    public List<AudioFileInfo> getAudioFiles() { return audioFiles; }

    public boolean hasMotionVmd() {
        for (VmdFileInfo info : vmdFiles) {
            if (info.hasBones || info.hasMorphs) return true;
        }
        return false;
    }

    public VmdFileInfo defaultMotion() {
        return vmdFiles.stream().filter(file -> file.hasBones).findFirst()
                .orElseGet(() -> vmdFiles.stream().filter(file -> file.hasMorphs).findFirst().orElse(null));
    }

    public List<VmdFileInfo> selectMotion(String bodyName, String expressionName) {
        VmdFileInfo first = defaultMotion();
        if (first == null) return List.of();
        VmdFileInfo body = bodyName == null ? first : vmdFiles.stream()
                .filter(file -> (file.hasBones || !first.hasBones && file.hasMorphs) && file.name.equals(bodyName))
                .findFirst().orElse(null);
        if (body == null) return List.of();
        for (VmdFileInfo file : vmdFiles) {
            if (!file.hasBones && file.hasMorphs && file != body && file.name.equals(expressionName)) {
                return List.of(body, file);
            }
        }
        return List.of(body);
    }

    public boolean hasCameraVmd() {
        for (VmdFileInfo info : vmdFiles) {
            if (info.hasCamera) return true;
        }
        return false;
    }

    public boolean hasAudio() {
        return !audioFiles.isEmpty();
    }

    public String getFirstAudioPath() {
        return audioFiles.isEmpty() ? null : audioFiles.get(0).path;
    }

    public static List<StagePack> scan(File stageAnimDir, VmdFileInspector inspector) {
        List<StagePack> packs = new ArrayList<>();
        if (!stageAnimDir.exists() || !stageAnimDir.isDirectory()) return packs;

        File[] subDirs = stageAnimDir.listFiles(File::isDirectory);
        if (subDirs == null) return packs;

        for (File dir : subDirs) {
            List<VmdFileInfo> files = scanVmdFiles(dir, inspector);
            List<AudioFileInfo> audios = scanAudioFiles(dir);
            if (!files.isEmpty()) {
                packs.add(new StagePack(dir.getName(), dir.getAbsolutePath(), files, audios));
            }
        }

        packs.sort((a, b) -> a.name.compareToIgnoreCase(b.name));

        return packs;
    }

    private static List<VmdFileInfo> scanVmdFiles(File dir, VmdFileInspector inspector) {
        List<VmdFileInfo> results = new ArrayList<>();

        var root = dir.toPath();
        try (var paths = Files.walk(root)) {
            paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).forEach(path -> {
                String name = root.relativize(path).toString().replace(File.separatorChar, '/');
                if (!StageDescriptor.isMotionFileName(name)) return;
                String fullPath = path.toAbsolutePath().toString();
                boolean[] info = inspector.inspect(fullPath);
                if (info != null) results.add(new VmdFileInfo(name, fullPath, info[0], info[1], info[2]));
            });
        } catch (java.io.IOException | java.io.UncheckedIOException error) {
            logger.warn("Could not scan stage VMDs in {}", dir, error);
        }
        results.sort(Comparator.comparing((VmdFileInfo file) -> file.name.contains("/"))
                .thenComparing(file -> file.name, String.CASE_INSENSITIVE_ORDER).thenComparing(file -> file.name));
        return results;
    }

    private static List<AudioFileInfo> scanAudioFiles(File dir) {
        List<AudioFileInfo> results = new ArrayList<>();

        var root = dir.toPath();
        try (var paths = java.nio.file.Files.walk(root)) {
            paths.filter(path -> java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .forEach(path -> {
                        String name = root.relativize(path).toString().replace('\\', '/');
                        if (!com.shiroha.mmdskin.stage.domain.model.StageDescriptor.isAudioFileName(name)) return;
                        String format = name.substring(name.lastIndexOf('.') + 1).toUpperCase(java.util.Locale.ROOT);
                        results.add(new AudioFileInfo(name, path.toAbsolutePath().toString(), format));
                    });
        } catch (java.io.IOException | java.io.UncheckedIOException error) {
            logger.warn("Could not scan stage audio in {}", dir, error);
        }
        results.sort(java.util.Comparator.comparing((AudioFileInfo file) -> file.name.contains("/"))
                .thenComparing(file -> file.name, String.CASE_INSENSITIVE_ORDER).thenComparing(file -> file.name));
        return results;
    }

    public static class AudioFileInfo {
        public final String name;
        public final String path;
        public final String format;

        public AudioFileInfo(String name, String path, String format) {
            this.name = name;
            this.path = path;
            this.format = format;
        }
    }

    public static class VmdFileInfo {
        public final String name;
        public final String path;
        public final boolean hasCamera;
        public final boolean hasBones;
        public final boolean hasMorphs;

        public VmdFileInfo(String name, String path, boolean hasCamera, boolean hasBones, boolean hasMorphs) {
            this.name = name;
            this.path = path;
            this.hasCamera = hasCamera;
            this.hasBones = hasBones;
            this.hasMorphs = hasMorphs;
        }

        public String getTypeTag() {
            StringBuilder sb = new StringBuilder();
            if (hasCamera) sb.append("\uD83D\uDCF7");
            if (hasBones) sb.append("\uD83E\uDDB4");
            if (hasMorphs) sb.append("\uD83D\uDE0A");
            return sb.toString();
        }
    }
}
