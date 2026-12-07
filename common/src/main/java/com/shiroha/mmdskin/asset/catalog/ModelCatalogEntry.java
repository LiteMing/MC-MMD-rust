package com.shiroha.mmdskin.asset.catalog;

import com.shiroha.mmdskin.config.PathConstants;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.io.FileFilter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/** 文件职责：扫描并缓存本地模型目录的元数据条目。 */
public class ModelCatalogEntry {
    private static final Logger logger = LogManager.getLogger();
    private static final String SIBLING_EQUIPMENT_PREFIX = "@sibling:";
    private static final String PARTS_EQUIPMENT_PREFIX = "@parts:";
    private static final Comparator<File> PARTS_FOLDER_ORDER = Comparator
            .comparing(File::getName, String.CASE_INSENSITIVE_ORDER).thenComparing(File::getName);
    private static final String VARIANT_PREFIX = "@pmx_";
    private static final List<String> PROP_FILE_MARKERS = List.of(
            "prop", "option", "weapon", "accessory", "sword", "spear", "staff", "wand", "bow", "gun",
            "knife", "broom", "fan", "umbrella", "御幣", "お祓い棒", "扇", "グングニル", "箒",
            "武器", "道具", "装備", "オプション", "ナイフ", "リコーダー", "傘");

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
    private final String displayName;

    public ModelCatalogEntry(String folderName, String folderPath, String modelFilePath, String modelFileName, boolean isPMD, boolean isVRM, long fileSize) {
        this(folderName, folderPath, modelFilePath, modelFileName, isPMD, isVRM, fileSize, folderName);
    }

    private ModelCatalogEntry(String folderName, String folderPath, String modelFilePath, String modelFileName,
                              boolean isPMD, boolean isVRM, long fileSize, String displayName) {
        this.folderName = folderName;
        this.folderPath = folderPath;
        this.modelFilePath = modelFilePath;
        this.modelFileName = modelFileName;
        this.isPMD = isPMD;
        this.isVRM = isVRM;
        this.fileSize = fileSize;
        this.displayName = displayName;
    }

    public String getFolderName() { return folderName; }
    public String getDisplayName() { return displayName; }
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
            for (ModelCatalogEntry info : scanModelFolderEntries(modelDir)) {
                models.add(info);
                byFolder.putIfAbsent(info.getFolderName(), info);
                logger.debug("发现模型: {} -> {}", info.getFolderName(), info.getModelFileName());
            }
        }

        models.sort(Comparator.comparing(ModelCatalogEntry::getDisplayName, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(ModelCatalogEntry::getFolderName));
        return new CacheSnapshot(List.copyOf(models), Map.copyOf(byFolder), System.currentTimeMillis());
    }

    static List<ModelCatalogEntry> scanModelFolderEntries(File modelDir) {
        ModelCatalogEntry main = scanModelFolder(modelDir);
        if (main == null || main.isPMD() || main.isVRM()) return main == null ? List.of() : List.of(main);
        File mainFile = new File(main.getModelFilePath());
        File[] candidates = modelDir.listFiles(file -> file.isFile()
                && file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".pmx"));
        if (candidates == null || candidates.length < 2) return List.of(main);
        Arrays.sort(candidates, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        List<ModelCatalogEntry> entries = new ArrayList<>();
        entries.add(new ModelCatalogEntry(main.getFolderName(), main.getFolderPath(), main.getModelFilePath(),
                main.getModelFileName(), false, false, main.getFileSize(), variantLabel(mainFile, candidates)));
        for (File candidate : candidates) {
            if (sameFile(candidate, mainFile) || isLikelyPropFile(candidate, mainFile)) continue;
            String id = variantKey(modelDir.getName(), candidate.getName());
            entries.add(new ModelCatalogEntry(id, modelDir.getAbsolutePath(), candidate.getAbsolutePath(),
                    candidate.getName(), false, false, candidate.length(), variantLabel(candidate, candidates)));
        }
        return List.copyOf(entries);
    }

    private static String variantLabel(File candidate, File[] variants) {
        String stem = baseName(candidate);
        int prefix = stem.length();
        int suffix = stem.length();
        for (File variant : variants) {
            String other = baseName(variant);
            int commonPrefix = 0;
            while (commonPrefix < Math.min(prefix, other.length())
                    && stem.charAt(commonPrefix) == other.charAt(commonPrefix)) commonPrefix++;
            prefix = commonPrefix;
        }
        for (File variant : variants) {
            String other = baseName(variant);
            int limit = Math.min(stem.length(), other.length()) - prefix;
            int commonSuffix = 0;
            while (commonSuffix < limit && stem.charAt(stem.length() - 1 - commonSuffix)
                    == other.charAt(other.length() - 1 - commonSuffix)) commonSuffix++;
            suffix = Math.min(suffix, commonSuffix);
        }
        String label = stem.substring(prefix, stem.length() - suffix).strip();
        return label.isEmpty() ? stem : label;
    }

    static String variantKey(String folderName, String fileName) {
        byte[] identity = (folderName + "\0" + fileName).getBytes(StandardCharsets.UTF_8);
        return VARIANT_PREFIX + ModelSidecar.sha256(identity);
    }

    public static String folderNameForId(String modelId) {
        if (modelId == null || !modelId.startsWith(VARIANT_PREFIX)) return modelId;
        ModelCatalogEntry entry = getOrRefreshSnapshot().byFolderName().get(modelId);
        return entry == null ? modelId : new File(entry.getFolderPath()).getName();
    }

    public static String displayNameForId(String modelId) {
        ModelCatalogEntry entry = findByFolderName(modelId);
        return entry == null ? modelId : entry.getDisplayName();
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
            File selected = findPreferredModel(pmxFiles, modelDir.getName());
            return new ModelCatalogEntry(modelDir.getName(), modelDir.getAbsolutePath(),
                    selected.getAbsolutePath(), selected.getName(), false, false, selected.length());
        }

        File[] pmdFiles = modelDir.listFiles(pmdFilter);
        if (pmdFiles != null && pmdFiles.length > 0) {
            File selected = findPreferredModel(pmdFiles, modelDir.getName());
            return new ModelCatalogEntry(modelDir.getName(), modelDir.getAbsolutePath(),
                    selected.getAbsolutePath(), selected.getName(), true, false, selected.length());
        }

        File[] vrmFiles = modelDir.listFiles(vrmFilter);
        if (vrmFiles != null && vrmFiles.length > 0) {
            File selected = findPreferredModel(vrmFiles, modelDir.getName());
            return new ModelCatalogEntry(modelDir.getName(), modelDir.getAbsolutePath(),
                    selected.getAbsolutePath(), selected.getName(), false, true, selected.length());
        }

        return null;
    }

    static File findPreferredModel(File[] files, String folderName) {
        if (files.length == 1) {
            return files[0];
        }
        File[] orderedFiles = files.clone();
        Arrays.sort(orderedFiles, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        for (File file : orderedFiles) {
            String name = file.getName().toLowerCase();
            if (name.equals("model." + extension(file))) {
                return file;
            }
        }
        String normalizedFolder = normalizeModelName(folderName);
        for (File file : orderedFiles) {
            if (normalizeModelName(baseName(file)).startsWith(normalizedFolder)) {
                return file;
            }
        }
        for (File file : orderedFiles) {
            if (baseName(file).equalsIgnoreCase(folderName)) {
                return file;
            }
        }
        File[] mainCandidates = Arrays.stream(orderedFiles)
                .filter(file -> !isLikelyPropFile(file, folderName))
                .toArray(File[]::new);
        if (mainCandidates.length == 0) return orderedFiles[0];
        if (mainCandidates.length == 1) return mainCandidates[0];
        File largest = Arrays.stream(mainCandidates)
                .max(Comparator.comparingLong(File::length))
                .orElse(mainCandidates[0]);
        File secondLargest = Arrays.stream(mainCandidates)
                .filter(file -> !file.equals(largest))
                .max(Comparator.comparingLong(File::length))
                .orElse(mainCandidates[0]);
        return largest.length() > secondLargest.length() * 1.5
                ? largest
                : mainCandidates[0];
    }

    private static String extension(File file) {
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
    }

    private static String baseName(File file) {
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(0, dot);
    }

    private static String normalizeModelName(String value) {
        return value.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^\\p{IsAlphabetic}\\p{IsDigit}\\p{IsIdeographic}]+", "");
    }

    public static ModelCatalogEntry findByFolderName(String folderName) {
        if (folderName == null) return null;
        if (folderName.startsWith("@relay:")) return com.shiroha.mmdskin.player.sync.PresentationClient.relayEntry(folderName);
        if (folderName.startsWith("@fallback:")) {
            try { return findFallback(ModelSidecar.Height.valueOf(folderName.substring(10))); }
            catch (IllegalArgumentException e) { return null; }
        }
        return getOrRefreshSnapshot().byFolderName().get(folderName);
    }

    public static ModelCatalogEntry findEquipment(String folderName) {
        if (folderName == null || folderName.isBlank()) return null;
        if (folderName.startsWith(SIBLING_EQUIPMENT_PREFIX)) {
            return findSiblingEquipment(folderName);
        }
        if (folderName.startsWith(PARTS_EQUIPMENT_PREFIX)) {
            return findPartsEquipment(folderName, realPartsEquipmentRoot());
        }
        if (folderName.isBlank() || folderName.equals(".") || folderName.equals("..")
                || folderName.chars().anyMatch(ch -> Character.isISOControl(ch) || "/\\:*?\"<>|".indexOf(ch) >= 0)) return null;
        ModelCatalogEntry entry = scanModelFolder(new File(PathConstants.getEquipmentDir(), folderName));
        return entry != null && !entry.isPMD() && !entry.isVRM() ? entry : null;
    }

    public static List<EquipmentAsset> equipmentAssetsForModel(String modelName) {
        Map<String, EquipmentAsset> assets = new LinkedHashMap<>();
        File equipmentRoot = PathConstants.getEquipmentDir();
        File[] equipmentFolders = equipmentRoot.listFiles(File::isDirectory);
        if (equipmentFolders != null) {
            Arrays.sort(equipmentFolders, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
            for (File folder : equipmentFolders) {
                ModelCatalogEntry entry = scanModelFolder(folder);
                if (entry != null && !entry.isPMD() && !entry.isVRM()) {
                    String label = folder.getName() + " / " + entry.getModelFileName();
                    assets.putIfAbsent(entry.getFolderName(), new EquipmentAsset(entry.getFolderName(), label));
                }
            }
        }

        ModelCatalogEntry main = findByFolderName(modelName);
        if (main != null && !main.isPMD() && !main.isVRM()) {
            File directory = new File(main.getFolderPath());
            File[] models = directory.listFiles(file -> file.isFile()
                    && file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".pmx"));
            if (models != null) {
                Set<String> modelVariants = new HashSet<>();
                for (ModelCatalogEntry variant : scanModelFolderEntries(directory)) {
                    try {
                        modelVariants.add(new File(variant.getModelFilePath()).getCanonicalPath());
                    } catch (IOException ignored) {
                        modelVariants.add(new File(variant.getModelFilePath()).getAbsolutePath());
                    }
                }
                Arrays.sort(models, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
                for (File model : models) {
                    File mainFile = new File(main.getModelFilePath());
                    String candidatePath;
                    try {
                        candidatePath = model.getCanonicalPath();
                    } catch (IOException ignored) {
                        candidatePath = model.getAbsolutePath();
                    }
                    if (modelVariants.contains(candidatePath) || !isLikelyPropFile(model, mainFile)) continue;
                    String key = siblingEquipmentKey(main.getFolderName(), model.getName());
                    assets.putIfAbsent(key, new EquipmentAsset(key,
                            model.getName() + " (" + formatSize(model.length()) + ")"));
                }
            }
        }
        Path partsRoot = realPartsEquipmentRoot();
        File[] groups = partsRoot == null ? null : partsRoot.toFile().listFiles(File::isDirectory);
        if (groups != null) {
            Arrays.sort(groups, PARTS_FOLDER_ORDER);
            for (File group : groups) {
                Path groupDir = realPartsDirectory(partsRoot, group.getName());
                if (groupDir == null) continue;
                File[] parts = groupDir.toFile().listFiles(File::isDirectory);
                if (parts == null) continue;
                Arrays.sort(parts, PARTS_FOLDER_ORDER);
                for (File part : parts) {
                    String reference = group.getName() + "/" + part.getName();
                    String key = PARTS_EQUIPMENT_PREFIX + reference;
                    ModelCatalogEntry entry = findPartsEquipment(key, partsRoot);
                    if (entry != null) {
                        assets.putIfAbsent(key, new EquipmentAsset(key, reference + " / " + entry.getModelFileName()));
                    }
                }
            }
        }
        return List.copyOf(assets.values());
    }

    private static Path realPartsEquipmentRoot() {
        try {
            return PathConstants.getSkinRootDir().toPath().resolve("部件库").toRealPath();
        } catch (IOException e) {
            return null;
        }
    }

    private static Path realPartsDirectory(Path realPartsRoot, String reference) {
        if (realPartsRoot == null) return null;
        try {
            Path directory = realPartsRoot;
            for (String segment : reference.split("/", -1)) {
                if (!isSafePathSegment(segment)) return null;
                directory = directory.resolve(segment);
            }
            Path realDir = directory.toRealPath();
            return realDir.startsWith(realPartsRoot) && !realDir.equals(realPartsRoot) && Files.isDirectory(realDir)
                    ? realDir : null;
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }

    private static ModelCatalogEntry findPartsEquipment(String key, Path realPartsRoot) {
        Path realDir = realPartsDirectory(realPartsRoot, key.substring(PARTS_EQUIPMENT_PREFIX.length()));
        if (realDir == null) return null;
        try {
            ModelCatalogEntry entry = scanModelFolder(realDir.toFile());
            if (entry == null || entry.isPMD() || entry.isVRM()
                    || !Path.of(entry.modelFilePath).toRealPath().startsWith(realPartsRoot)) return null;
            return new ModelCatalogEntry(key, entry.folderPath, entry.modelFilePath,
                    entry.modelFileName, false, false, entry.fileSize);
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }

    static String siblingEquipmentKey(String modelFolder, String fileName) {
        return SIBLING_EQUIPMENT_PREFIX + modelFolder + "/" + fileName;
    }

    static boolean isLikelyPropFile(File candidate, File mainModel) {
        return isLikelyPropFile(candidate, mainModel == null ? null : baseName(mainModel));
    }

    private static boolean isLikelyPropFile(File candidate, String mainName) {
        if (candidate == null || mainName == null) return false;
        String normalizedMain = normalizeModelName(mainName);
        String normalizedCandidate = normalizeModelName(baseName(candidate));
        if (!normalizedMain.isEmpty() && normalizedCandidate.startsWith(normalizedMain)) return false;
        String name = baseName(candidate).toLowerCase(java.util.Locale.ROOT);
        return PROP_FILE_MARKERS.stream().anyMatch(marker -> {
            if (containsIdeograph(marker)) return name.contains(marker.toLowerCase(java.util.Locale.ROOT));
            return java.util.regex.Pattern.compile("(?:^|[^\\p{IsAlphabetic}\\p{IsDigit}])"
                    + java.util.regex.Pattern.quote(marker)
                    + "(?:$|[^\\p{IsAlphabetic}\\p{IsDigit}])")
                    .matcher(name).find();
        });
    }

    private static boolean containsIdeograph(String value) {
        return value.codePoints().anyMatch(Character::isIdeographic);
    }

    private static ModelCatalogEntry findSiblingEquipment(String key) {
        String reference = key.substring(SIBLING_EQUIPMENT_PREFIX.length());
        int separator = reference.indexOf('/');
        if (separator <= 0 || separator == reference.length() - 1) return null;
        String modelFolder = reference.substring(0, separator);
        String fileName = reference.substring(separator + 1);
        if (!isSafePathSegment(modelFolder) || !isSafePathSegment(fileName)
                || !fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".pmx")) return null;

        Path directory = PathConstants.getModelDir(modelFolder).toPath();
        Path candidate = directory.resolve(fileName).normalize();
        try {
            Path realDirectory = directory.toRealPath();
            Path realCandidate = candidate.toRealPath();
            if (!Files.isRegularFile(realCandidate) || !realCandidate.getParent().equals(realDirectory)) return null;
            ModelCatalogEntry main = findByFolderName(modelFolder);
            if (main == null || main.isPMD() || main.isVRM()
                    || sameFile(realCandidate.toFile(), new File(main.getModelFilePath()))) return null;
            return new ModelCatalogEntry(key, realDirectory.toString(), realCandidate.toString(),
                    realCandidate.getFileName().toString(), false, false, Files.size(realCandidate));
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean isSafePathSegment(String value) {
        return !value.isBlank() && !value.equals(".") && !value.equals("..")
                && value.chars().noneMatch(ch -> Character.isISOControl(ch) || "/\\:*?\"<>|".indexOf(ch) >= 0);
    }

    private static boolean sameFile(File left, File right) {
        try {
            return left.getCanonicalFile().equals(right.getCanonicalFile());
        } catch (IOException e) {
            return left.getAbsoluteFile().equals(right.getAbsoluteFile());
        }
    }

    private static String formatSize(long size) {
        if (size < 1024 * 1024) return Math.max(1, size / 1024) + " KB";
        return String.format(java.util.Locale.ROOT, "%.1f MB", size / (1024.0 * 1024.0));
    }

    public record EquipmentAsset(String key, String displayName) {
    }
}
