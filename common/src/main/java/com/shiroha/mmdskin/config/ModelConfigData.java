/* 文件职责：保存单个模型的独立配置数据并提供归一化边界。 */
package com.shiroha.mmdskin.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.annotations.SerializedName;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 单个模型的独立配置数据
 */

public class ModelConfigData {
    private static final Logger logger = LogManager.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final float DEFAULT_EYE_MAX_ANGLE = 0.1745f;
    public static final float MIN_EYE_MAX_ANGLE = 0.05f;
    public static final float MAX_EYE_MAX_ANGLE = 1.0f;
    public static final float DEFAULT_MODEL_SCALE = 1.0f;
    public static final float MIN_MODEL_SCALE = 0.5f;
    public static final float MAX_MODEL_SCALE = 2.0f;
    public static final float DEFAULT_HELD_ITEM_SCALE = 1.0f;
    public static final float MIN_HELD_ITEM_SCALE = 0.25f;
    public static final float MAX_HELD_ITEM_SCALE = 2.0f;

    public boolean eyeTrackingEnabled = true;

    public float eyeMaxAngle = DEFAULT_EYE_MAX_ANGLE;

    public float modelScale = DEFAULT_MODEL_SCALE;

    @SerializedName(value = "heldItemScale", alternate = {"firstPersonHeldBlockScale"})
    public float heldItemScale = DEFAULT_HELD_ITEM_SCALE;

    public HandMount leftHandMount;
    public HandMount rightHandMount;

    public record HandMount(String bone, float x, float y, float z, float pitch, float yaw, float roll) {
        public HandMount {
            bone = bone == null ? "" : bone.strip();
            x = clampOrDefault(x, -80, 80, 0);
            y = clampOrDefault(y, -80, 80, 0);
            z = clampOrDefault(z, -80, 80, 0);
            pitch = clampOrDefault(pitch, -360, 360, 0);
            yaw = clampOrDefault(yaw, -360, 360, 0);
            roll = clampOrDefault(roll, -360, 360, 0);
        }
    }

    public HandMount handMount(boolean left) {
        return left ? leftHandMount : rightHandMount;
    }

    public void setHandMount(boolean left, HandMount mount) {
        if (left) leftHandMount = mount;
        else rightHandMount = mount;
    }

    public Set<Integer> hiddenMaterials = new HashSet<>();
    public List<ClayStroke> clayStrokes = new ArrayList<>();

    public record ClayStroke(String bone, float x, float y, float z, float strength) {
        public ClayStroke {
            strength = clampOrDefault(strength, 0f, 2f, 1f);
        }

        boolean valid() {
            return bone != null && !bone.isBlank() && Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z);
        }
    }

    public java.util.Map<String, Float> morphWeights = new java.util.HashMap<>();

    public static ModelConfigData load(File configFile) {
        if (!configFile.exists()) {
            return new ModelConfigData();
        }

        try (Reader reader = new InputStreamReader(new FileInputStream(configFile), StandardCharsets.UTF_8)) {
            ModelConfigData config = GSON.fromJson(reader, ModelConfigData.class);
            if (config == null) {
                return new ModelConfigData();
            }
            return config.normalizeInPlace();
        } catch (Exception e) {
            logger.warn("加载模型配置失败: {}, 使用默认配置", e.getMessage());
            return new ModelConfigData();
        }
    }

    public ModelConfigData copy() {
        ModelConfigData c = new ModelConfigData();
        c.eyeTrackingEnabled = this.eyeTrackingEnabled;
        c.eyeMaxAngle = this.eyeMaxAngle;
        c.modelScale = this.modelScale;
        c.heldItemScale = this.heldItemScale;
        c.leftHandMount = this.leftHandMount;
        c.rightHandMount = this.rightHandMount;
        c.hiddenMaterials = this.hiddenMaterials == null ? new HashSet<>() : new HashSet<>(this.hiddenMaterials);
        if (morphWeights != null) c.morphWeights.putAll(morphWeights);
        if (clayStrokes != null) c.clayStrokes.addAll(clayStrokes);
        return c;
    }

    public ModelConfigData normalizedCopy() {
        return copy().normalizeInPlace();
    }

    public ModelConfigData normalizeInPlace() {
        eyeMaxAngle = clampOrDefault(eyeMaxAngle, MIN_EYE_MAX_ANGLE, MAX_EYE_MAX_ANGLE, DEFAULT_EYE_MAX_ANGLE);
        modelScale = clampOrDefault(modelScale, MIN_MODEL_SCALE, MAX_MODEL_SCALE, DEFAULT_MODEL_SCALE);
        heldItemScale = clampOrDefault(
                heldItemScale,
                MIN_HELD_ITEM_SCALE,
                MAX_HELD_ITEM_SCALE,
                DEFAULT_HELD_ITEM_SCALE);
        hiddenMaterials = normalizeHiddenMaterials(hiddenMaterials);
        if (clayStrokes == null) clayStrokes = new ArrayList<>();
        clayStrokes.removeIf(stroke -> stroke == null || !stroke.valid());
        if (morphWeights == null) morphWeights = new java.util.HashMap<>();
        morphWeights.entrySet().removeIf(e -> e.getKey().isBlank() || e.getValue() == null
                || !Float.isFinite(e.getValue()) || e.getValue() <= 0.0f);
        morphWeights.replaceAll((key, weight) -> Math.min(weight, 1.0f));
        return this;
    }

    public void save(File configFile) {
        PathConstants.ensureDirectoryExists(configFile.getParentFile());

        try {
            write(configFile);
            logger.debug("模型配置已保存: {}", configFile.getName());
        } catch (IOException e) {
            logger.error("保存模型配置失败: {}", e.getMessage());
        }
    }

    void write(File configFile) throws IOException {
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(configFile), StandardCharsets.UTF_8)) {
            GSON.toJson(this, writer);
        }
    }

    private static float clampOrDefault(float value, float min, float max, float fallback) {
        if (!Float.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static Set<Integer> normalizeHiddenMaterials(Set<Integer> source) {
        if (source == null || source.isEmpty()) {
            return new HashSet<>();
        }
        Set<Integer> normalized = new HashSet<>();
        for (Integer index : source) {
            if (index != null && index >= 0) {
                normalized.add(index);
            }
        }
        return normalized;
    }
}
