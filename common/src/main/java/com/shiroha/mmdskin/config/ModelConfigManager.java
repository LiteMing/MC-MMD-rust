package com.shiroha.mmdskin.config;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 模型独立配置管理器
 */

public class ModelConfigManager {
    private static final Logger logger = LogManager.getLogger();

    private static final String MODEL_CONFIGS_DIR = "model_configs";

    private static final ConcurrentHashMap<String, ModelConfigData> cache = new ConcurrentHashMap<>();
    private static final AtomicLong VISIBILITY_REVISION = new AtomicLong();
    private static final AtomicLong MORPH_REVISION = new AtomicLong();
    public static long morphRevision() { return MORPH_REVISION.get(); }
    public static long visibilityRevision() { return VISIBILITY_REVISION.get(); }

    private ModelConfigManager() {

    }

    public static ModelConfigData getConfig(String modelName) {
        if (modelName == null || modelName.isEmpty()
                || modelName.equals(UIConstants.DEFAULT_MODEL_NAME)) {
            return new ModelConfigData();
        }

        ModelConfigData cachedConfig = cache.computeIfAbsent(modelName, name -> {
            File configFile = getConfigFile(name);
            ModelConfigData config = ModelConfigData.load(configFile).normalizedCopy();
            logger.debug("加载模型配置: {} (眼球角度: {})", name, config.eyeMaxAngle);
            return config;
        });
        return cachedConfig.copy();
    }

    public static void saveConfig(String modelName, ModelConfigData config) {
        if (modelName == null || modelName.isEmpty()
                || modelName.equals(UIConstants.DEFAULT_MODEL_NAME)) {
            return;
        }

        ModelConfigData safeCopy = config == null ? new ModelConfigData() : config.normalizedCopy();
        cache.put(modelName, safeCopy);
        File configFile = getConfigFile(modelName);
        safeCopy.save(configFile);
        VISIBILITY_REVISION.incrementAndGet();
        MORPH_REVISION.incrementAndGet();
    }

    public static void invalidate(String modelName) {
        cache.remove(modelName);
        MORPH_REVISION.incrementAndGet();
    }

    public static void saveHandMounts(String modelName, ModelConfigData.HandMount right,
                                      ModelConfigData.HandMount left) throws IOException {
        ModelConfigData config = getConfig(modelName);
        config.setHandMount(false, right);
        config.setHandMount(true, left);
        saveAtomic(modelName, config);
    }

    public static void saveMorphWeight(String modelName, String key, float value) throws IOException {
        saveMorphWeights(modelName, java.util.Map.of(key, value));
    }

    public static void saveMorphWeights(String modelName, java.util.Map<String, Float> changes) throws IOException {
        ModelConfigData config = getConfig(modelName);
        changes.forEach((key, weight) -> {
            if (weight > 0) config.morphWeights.put(key, weight);
            else config.morphWeights.remove(key);
        });
        saveAtomic(modelName, config);
        MORPH_REVISION.incrementAndGet();
    }

    public static void saveClayStrokes(String modelName, List<ModelConfigData.ClayStroke> strokes) throws IOException {
        ModelConfigData config = getConfig(modelName);
        config.clayStrokes = new ArrayList<>(strokes);
        saveAtomic(modelName, config);
    }

    private static void saveAtomic(String modelName, ModelConfigData config) throws IOException {
        var target = getConfigFile(modelName).toPath();
        Files.createDirectories(target.getParent());
        var pending = Files.createTempFile(target.getParent(), "model-config-", ".json");
        try {
            config.write(pending.toFile());
            Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            cache.put(modelName, config);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    public static void invalidateAll() {
        cache.clear();
        MORPH_REVISION.incrementAndGet();
    }

    public static File getConfigFile(String modelName) {
        File dir = new File(PathConstants.getConfigRootDir(), MODEL_CONFIGS_DIR);
        return new File(dir, sanitizeModelName(modelName) + ".json");
    }

    private static String sanitizeModelName(String name) {
        if (name == null) return "unknown";
        return name.replace('/', '_').replace('\\', '_')
                   .replace("..", "__").replace('\0', '_');
    }

    public static File getConfigDir() {
        return new File(PathConstants.getConfigRootDir(), MODEL_CONFIGS_DIR);
    }
}
