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

    public record ArrangementAnchor(float px, float py, float pz, float qx, float qy, float qz, float qw) {
        boolean finite() {
            return Float.isFinite(px) && Float.isFinite(py) && Float.isFinite(pz) && Float.isFinite(qx)
                    && Float.isFinite(qy) && Float.isFinite(qz) && Float.isFinite(qw);
        }
    }

    /** Footprint, collision radius and picked point, expressed in PMX units. */
    public record ArrangementBrush(float patchRadius, float sphereRadius, float hitX, float hitY, float hitZ) {
        boolean valid() {
            return Float.isFinite(patchRadius) && patchRadius >= 0 && Float.isFinite(sphereRadius) && sphereRadius >= 0
                    && Float.isFinite(hitX) && Float.isFinite(hitY) && Float.isFinite(hitZ);
        }
    }

    public record ClayStroke(String bone, float x, float y, float z, float strength,
                             @SerializedName("flags") Integer options, ArrangementAnchor anchor, ArrangementBrush brush, ArrangementAnchor releasedPose) {
        public static final int STRETCH = 1;
        public static final int LOCK_POSITION = 2;
        public static final int LOCK_DIRECTION = 4;
        public static final int COLLISION = 8;
        public static final int LINKED_PULL = 16;

        public ClayStroke {
            strength = clampOrDefault(strength, 0f, 2f, 1f);
            if (releasedPose != null && !releasedPose.finite()) releasedPose = null;
            // Records written by the clay tool contain a translation without any options.
            options = options == null ? STRETCH : options & (STRETCH | LOCK_POSITION | LOCK_DIRECTION | COLLISION | LINKED_PULL);
            if (anchor == null || !anchor.finite()) {
                anchor = null;
                options &= ~(LOCK_POSITION | LOCK_DIRECTION);
            }
        }

        public ClayStroke(String bone, float x, float y, float z, float strength, int flags) {
            this(bone, x, y, z, strength, flags, null, null, null);
        }

        public ClayStroke(String bone, float x, float y, float z, float strength, int flags,
                          float patchRadius, float sphereRadius, float hitX, float hitY, float hitZ) {
            this(bone, x, y, z, strength, flags, null, new ArrangementBrush(patchRadius, sphereRadius, hitX, hitY, hitZ), null);
        }

        public int flags() { return options; }

        public boolean holdsPose() {
            return strength > 0 && (flags() & (LOCK_POSITION | LOCK_DIRECTION | STRETCH)) != 0;
        }

        public ClayStroke withReleasedPose(ArrangementAnchor pose) {
            return new ClayStroke(bone, x, y, z, strength, options, anchor, brush, pose);
        }

        public ClayStroke withStrength(float value) {
            return new ClayStroke(bone, x, y, z, value, options, anchor, brush, releasedPose);
        }

        public ClayStroke toggle(int option, ArrangementAnchor captured) {
            int next = flags() ^ option;
            ArrangementAnchor updated = anchor;
            if ((next & option) != 0 && (option == LOCK_POSITION || option == LOCK_DIRECTION)) {
                if (captured == null) return this;
                if (anchor == null) updated = captured;
                else if (option == LOCK_POSITION)
                    updated = new ArrangementAnchor(captured.px, captured.py, captured.pz, anchor.qx, anchor.qy, anchor.qz, anchor.qw);
                else updated = new ArrangementAnchor(anchor.px, anchor.py, anchor.pz, captured.qx, captured.qy, captured.qz, captured.qw);
            }
            if ((next & (LOCK_POSITION | LOCK_DIRECTION)) == 0) updated = null;
            return new ClayStroke(bone, x, y, z, strength, next, updated, brush, releasedPose);
        }

        boolean valid() {
            return bone != null && !bone.isBlank() && Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z)
                    && (brush == null || brush.valid());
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
