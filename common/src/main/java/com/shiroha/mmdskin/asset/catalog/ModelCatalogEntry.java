package com.shiroha.mmdskin.asset.catalog;

import com.shiroha.mmdskin.config.PathConstants;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.io.FileFilter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/** 文件职责：扫描并缓存本地模型目录的元数据条目。 */
public class ModelCatalogEntry {
    private static final Logger logger = LogManager.getLogger();

    private record CacheSnapshot(List<ModelCatalogEntry> models, Map<String, ModelCatalogEntry> byFolderName, long timestamp) {}
    private static volatile CacheSnapshot cache = null;
    private static final AtomicBoolean REFRESHING = new AtomicBoolean(false);
    private static final long CACHE_TTL = 15_000;
    private static volatile java.util.Map<ModelSidecar.Height, ModelCatalogEntry> fallbacks = java.util.Map.of();

    public static ModelCatalogEntry findFallback(ModelSidecar.Height height) { return fallbacks.get(height); }

    public static void loadFallbacks() {
        var result = new java.util.EnumMap<ModelSidecar.Height, ModelCatalogEntry>(ModelSidecar.Height.class);
        var directory = PathConstants.getSkinRootDir().toPath().resolve("public-fallback");
        for (var height : ModelSidecar.Height.values()) {
            String key = "@fallback:" + height.name();
            var entry = scanModelFolder(directory.resolve(height.name().toLowerCase(java.util.Locale.ROOT)).toFile());
            if (entry != null && !entry.isVRM() && !entry.isPMD()) {
                result.put(height, new ModelCatalogEntry(key, entry.folderPath, entry.modelFilePath,
                        entry.modelFileName, false, false, entry.fileSize));
            }
        }
        fallbacks = java.util.Map.copyOf(result);
    }

    private final String folderName;
    private final String folderPath;
    private final String modelFilePath;
    private final String modelFileName;
    private final boolean isPMD;
    private final boolean isVRM;
    private final long fileSize;

    public ModelCatalogEntry(String folderName, String folderPath, String modelFilePath, String modelFileName, boolean isPMD, boolean isVRM, long fileSize) {
        this.folderName = folderName;
        this.folderPath = folderPath;
        this.modelFilePath = modelFilePath;
        this.modelFileName = modelFileName;
        this.isPMD = isPMD;
        this.isVRM = isVRM;
        this.fileSize = fileSize;
    }

    public String getFolderName() { return folderName; }
    public String getDisplayName() { return folderName; }
    public String getFolderPath() { return folderPath; }
    public String getModelFilePath() { return modelFilePath; }
    public String getModelFileName() { return modelFileName; }
    public boolean isPMD() { return isPMD; }
    public boolean isVRM() { return isVRM; }
    public long getFileSize() { return fileSize; }
    public String getCatalogKey() { return folderName; }

    public String getFormattedSize() {
        if (fileSize < 1024) {
            return fileSize + " B";
        } else if (fileSize < 1024 * 1024) {
            return String.format("%.1f KB", fileSize / 1024.0);
        } else {
            return String.format("%.1f MB", fileSize / (1024.0 * 1024.0));
        }
    }

    public String getFormatDescription() {
        if (isVRM) return "VRM";
        return isPMD ? "PMD" : "PMX";
    }

    public static List<ModelCatalogEntry> scanModels() {
        return getOrRefreshSnapshot().models();
    }

    private static CacheSnapshot getOrRefreshSnapshot() {
        CacheSnapshot snapshot = cache;
        long now = System.currentTimeMillis();
        if (snapshot != null) {
            if ((now - snapshot.timestamp()) >= CACHE_TTL && REFRESHING.compareAndSet(false, true)) {
                CompletableFuture.runAsync(() -> {
                    try {
                        cache = scanModelsFromDisk();
                    } catch (Throwable t) {
                        logger.debug("Background model catalog refresh failed", t);
                    } finally {
                        REFRESHING.set(false);
                    }
                });
            }
            return snapshot;
        }
        CacheSnapshot fresh = scanModelsFromDisk();
        cache = fresh;
        return fresh;
    }

    private static CacheSnapshot scanModelsFromDisk() {
        List<ModelCatalogEntry> models = new ArrayList<>();
        File entityPlayerDir = PathConstants.getEntityPlayerDir();

        if (!entityPlayerDir.exists() || !entityPlayerDir.isDirectory()) {
            logger.warn("EntityPlayer 目录不存在: {}", entityPlayerDir.getAbsolutePath());
            return new CacheSnapshot(List.of(), Map.of(), System.currentTimeMillis());
        }

        File[] modelDirs = entityPlayerDir.listFiles(File::isDirectory);
        if (modelDirs == null) {
            return new CacheSnapshot(List.of(), Map.of(), System.currentTimeMillis());
        }

        Map<String, ModelCatalogEntry> byFolder = new HashMap<>(modelDirs.length * 2);
        for (File modelDir : modelDirs) {
            ModelCatalogEntry info = scanModelFolder(modelDir);
            if (info != null) {
                models.add(info);
                byFolder.putIfAbsent(info.getFolderName(), info);
                logger.debug("发现模型: {} -> {}", info.getFolderName(), info.getModelFileName());
            }
        }

        models.sort((a, b) -> a.getFolderName().compareToIgnoreCase(b.getFolderName()));
        return new CacheSnapshot(List.copyOf(models), Map.copyOf(byFolder), System.currentTimeMillis());
    }

    public static void invalidateCache() {
        cache = null;
    }

    private static ModelCatalogEntry scanModelFolder(File modelDir) {
        FileFilter pmxFilter = file -> file.isFile() && file.getName().toLowerCase().endsWith(".pmx");
        FileFilter pmdFilter = file -> file.isFile() && file.getName().toLowerCase().endsWith(".pmd");
        FileFilter vrmFilter = file -> file.isFile() && file.getName().toLowerCase().endsWith(".vrm");

        File[] pmxFiles = modelDir.listFiles(pmxFilter);
        if (pmxFiles != null && pmxFiles.length > 0) {
            File selected = findPreferredModel(pmxFiles);
            return new ModelCatalogEntry(modelDir.getName(), modelDir.getAbsolutePath(),
                    selected.getAbsolutePath(), selected.getName(), false, false, selected.length());
        }

        File[] pmdFiles = modelDir.listFiles(pmdFilter);
        if (pmdFiles != null && pmdFiles.length > 0) {
            File selected = findPreferredModel(pmdFiles);
            return new ModelCatalogEntry(modelDir.getName(), modelDir.getAbsolutePath(),
                    selected.getAbsolutePath(), selected.getName(), true, false, selected.length());
        }

        File[] vrmFiles = modelDir.listFiles(vrmFilter);
        if (vrmFiles != null && vrmFiles.length > 0) {
            File selected = findPreferredModel(vrmFiles);
            return new ModelCatalogEntry(modelDir.getName(), modelDir.getAbsolutePath(),
                    selected.getAbsolutePath(), selected.getName(), false, true, selected.length());
        }

        return null;
    }

    private static File findPreferredModel(File[] files) {
        if (files.length == 1) {
            return files[0];
        }
        for (File file : files) {
            String name = file.getName().toLowerCase();
            if (name.equals("model.pmx") || name.equals("model.pmd")) {
                return file;
            }
        }
        java.util.Arrays.sort(files, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return files[0];
    }

    public static ModelCatalogEntry findByFolderName(String folderName) {
        if (folderName.startsWith("@relay:")) return com.shiroha.mmdskin.player.sync.PresentationClient.relayEntry(folderName);
        if (folderName.startsWith("@fallback:")) {
            try { return findFallback(ModelSidecar.Height.valueOf(folderName.substring(10))); }
            catch (IllegalArgumentException e) { return null; }
        }
        return getOrRefreshSnapshot().byFolderName().get(folderName);
    }

    public static ModelCatalogEntry findEquipment(String folderName) {
        if (folderName.isBlank() || folderName.equals(".") || folderName.equals("..")
                || folderName.chars().anyMatch(ch -> Character.isISOControl(ch) || "/\\:*?\"<>|".indexOf(ch) >= 0)) return null;
        ModelCatalogEntry entry = scanModelFolder(new File(PathConstants.getEquipmentDir(), folderName));
        return entry != null && !entry.isPMD() && !entry.isVRM() ? entry : null;
    }
}
