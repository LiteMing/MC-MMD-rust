package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.player.sync.BodyPreviewClient;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.PathConstants;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.EntityHitResult;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Client-side touch interaction recorder and standalone playback/loop engine.
 * Records from left mouse press to left mouse release, saves to config/mmdskin/touch_macros/<name>.json,
 * and replays (single-shot or looping) on target models even outside BodyInteractionScreen.
 */
public final class TouchMacroManager {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Pattern SAFE_NAME = Pattern.compile("^[A-Za-z0-9_\\-\\u4e00-\\u9fff]{1,64}$");
    private static final long MIN_SAMPLE_MS = 16L;
    private static final int MAX_FRAMES = 6000;

    private static Path storageDirOverride;
    private static String armedName;
    private static ActiveRecording recording;
    private static int nextSlot = 1;
    /** Supports multiple concurrent macros playing simultaneously on the same target entity. */
    private static final Map<UUID, List<ActivePlayback>> PLAYBACKS = new LinkedHashMap<>();

    private TouchMacroManager() {}

    public enum Kind { GRAB, TOUCH, PINCH }

    public static final class MacroData {
        public int version = 1;
        public String name = "";
        public Kind kind = Kind.GRAB;
        public String targetUuid = "";
        public String targetName = "";
        public String modelName = "";
        public long durationMs = 0L;

        // Grab initial anchor
        public String boneName = "";
        public float[] hitModel = new float[3];
        public float[] hitLocal = new float[3];

        // Pinch initial anchor
        public float[] pinchCenter = new float[3];
        public float[] pinchNormal = new float[3];
        public float[] pinchAxis = new float[3];
        public float pinchMaxSpan = 0f;
        public float pinchMinFlatSpan = 0f;

        public List<GrabFrame> grabFrames = new ArrayList<>();
        public List<TouchFrame> touchFrames = new ArrayList<>();
        public List<PinchFrame> pinchFrames = new ArrayList<>();
    }

    public static final class GrabFrame {
        public long t;
        public float dx, dy, dz, radius;

        public GrabFrame() {}
        public GrabFrame(long t, float dx, float dy, float dz, float radius) {
            this.t = t; this.dx = dx; this.dy = dy; this.dz = dz; this.radius = radius;
        }
    }

    public static final class TouchFrame {
        public long t;
        public String bone = "";
        public float cx, cy, cz;
        public float px, py, pz;
        public float dx, dy, dz;
        public float radius;

        public TouchFrame() {}
        public TouchFrame(long t, String bone, float cx, float cy, float cz,
                          float px, float py, float pz, float dx, float dy, float dz, float radius) {
            this.t = t; this.bone = bone;
            this.cx = cx; this.cy = cy; this.cz = cz;
            this.px = px; this.py = py; this.pz = pz;
            this.dx = dx; this.dy = dy; this.dz = dz;
            this.radius = radius;
        }
    }

    public static final class PinchFrame {
        public long t;
        public float squeeze, twist, maxSpan;

        public PinchFrame() {}
        public PinchFrame(long t, float squeeze, float twist) {
            this(t, squeeze, twist, 0f);
        }
        public PinchFrame(long t, float squeeze, float twist, float maxSpan) {
            this.t = t; this.squeeze = squeeze; this.twist = twist; this.maxSpan = maxSpan;
        }
    }

    private static final class ActiveRecording {
        final MacroData data;
        final long startMs;
        long lastSampleMs = Long.MIN_VALUE;

        ActiveRecording(MacroData data, long startMs) {
            this.data = data;
            this.startMs = startMs;
        }
    }

    private static final class ActivePlayback {
        final MacroData macro;
        final UUID targetUuid;
        final boolean loop;
        final int slot;
        long startMs;
        long boundHandle;
        int cachedBoneIndex = -1;
        final Map<String, Integer> boneCache = new HashMap<>();
        boolean pinchBegun;

        ActivePlayback(MacroData macro, UUID targetUuid, boolean loop, int slot, long nowMs) {
            this.macro = macro;
            this.targetUuid = targetUuid;
            this.loop = loop;
            this.slot = slot;
            this.startMs = nowMs;
        }
    }

    static void setStorageDirForTest(Path dir) {
        storageDirOverride = dir;
    }

    static Path storageDir() {
        return storageDirOverride != null
                ? storageDirOverride
                : PathConstants.getConfigRootPath().resolve("touch_macros");
    }

    public static boolean isValidName(String name) {
        return name != null && SAFE_NAME.matcher(name).matches();
    }

    public static boolean isArmedOrRecording() {
        return armedName != null || recording != null;
    }

    public static Component armRecord(String name) {
        if (!isValidName(name)) {
            return Component.literal("§c录制名不合法（仅支持中英文、数字、下划线和连字符，1-64字符）。");
        }
        recording = null;
        armedName = name;
        return Component.literal("§a已准备录制触摸动作 §f[" + name + "]§a：进入触摸模式，按下左键即开始记录，松开左键自动保存。");
    }

    public static Component cancelRecord() {
        if (armedName == null && recording == null) {
            return Component.literal("§e当前没有进行中或待开始的录制。");
        }
        String label = recording != null ? recording.data.name : armedName;
        armedName = null;
        recording = null;
        return Component.literal("§e已取消触摸录制 §f[" + label + "]§e。");
    }

    public static List<String> listNames() {
        Path dir = storageDir();
        if (!Files.isDirectory(dir)) return List.of();
        List<String> names = new ArrayList<>();
        try (var stream = Files.list(dir)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .forEach(p -> {
                        String file = p.getFileName().toString();
                        names.add(file.substring(0, file.length() - 5));
                    });
        } catch (IOException e) {
            LOGGER.warn("Failed to list touch macros", e);
        }
        names.sort(String::compareToIgnoreCase);
        return names;
    }

    public static Component listSummary() {
        List<String> names = listNames();
        if (names.isEmpty()) {
            return Component.literal("§7尚无已保存的触摸互动录制。使用 §f/mmd touch record <名称> §7开始录制。");
        }
        StringBuilder sb = new StringBuilder("§a已保存的触摸录制 (").append(names.size()).append("): ");
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) sb.append("§7, ");
            String n = names.get(i);
            MacroData d = load(n);
            if (d != null) {
                sb.append("§f").append(n).append("§7(")
                        .append(d.kind.name().toLowerCase(Locale.ROOT)).append(", ")
                        .append(String.format(Locale.ROOT, "%.1fs", d.durationMs / 1000.0))
                        .append(d.targetName.isEmpty() ? "" : ", " + d.targetName)
                        .append(")");
            } else {
                sb.append("§f").append(n);
            }
        }
        return Component.literal(sb.toString());
    }

    public static Component delete(String name) {
        if (!isValidName(name)) {
            return Component.literal("§c录制名不合法。");
        }
        Path file = storageDir().resolve(name + ".json");
        try {
            if (Files.deleteIfExists(file)) {
                return Component.literal("§a已删除触摸录制 §f[" + name + "]§a。");
            }
            return Component.literal("§e未找到触摸录制 §f[" + name + "]§e。");
        } catch (IOException e) {
            LOGGER.warn("Failed to delete touch macro {}", name, e);
            return Component.literal("§c删除失败: " + e.getMessage());
        }
    }

    // ---- Recording hooks (called by ModelGrabController / BodyPinchGesture) ----

    public static void recordGrabFrame(LivingEntity entity, String modelName, long handle, int boneIndex,
                                       float dx, float dy, float dz,
                                       float hitModelX, float hitModelY, float hitModelZ,
                                       float hitLocalX, float hitLocalY, float hitLocalZ,
                                       float clothRadius) {
        if (entity == null || (armedName == null && recording == null)) return;
        long now = Util.getMillis();
        if (recording == null) {
            String boneName = NativeFunc.GetInst().GetBoneName(handle, boneIndex);
            if (boneName == null || boneName.isEmpty()) return;
            MacroData data = new MacroData();
            data.name = armedName;
            data.kind = Kind.GRAB;
            data.targetUuid = entity.getUUID().toString();
            data.targetName = entity.getDisplayName().getString();
            data.modelName = modelName == null ? "" : modelName;
            data.boneName = boneName;
            data.hitModel = new float[]{hitModelX, hitModelY, hitModelZ};
            data.hitLocal = new float[]{hitLocalX, hitLocalY, hitLocalZ};
            recording = new ActiveRecording(data, now);
            armedName = null;
        }
        if (recording.data.kind != Kind.GRAB || recording.data.grabFrames.size() >= MAX_FRAMES) return;
        if (recording.lastSampleMs != Long.MIN_VALUE && now - recording.lastSampleMs < MIN_SAMPLE_MS) return;
        long t = Math.max(0L, now - recording.startMs);
        recording.data.grabFrames.add(new GrabFrame(t, dx, dy, dz, clothRadius));
        recording.data.durationMs = t;
        recording.lastSampleMs = now;
    }

    public static void recordTouchFrame(LivingEntity entity, String modelName, long handle, int boneIndex,
                                        float cx, float cy, float cz,
                                        float px, float py, float pz,
                                        float dx, float dy, float dz, float radius) {
        if (entity == null || (armedName == null && recording == null)) return;
        String boneName = NativeFunc.GetInst().GetBoneName(handle, boneIndex);
        if (boneName == null || boneName.isEmpty()) return;
        long now = Util.getMillis();
        if (recording == null) {
            MacroData data = new MacroData();
            data.name = armedName;
            data.kind = Kind.TOUCH;
            data.targetUuid = entity.getUUID().toString();
            data.targetName = entity.getDisplayName().getString();
            data.modelName = modelName == null ? "" : modelName;
            data.boneName = boneName;
            recording = new ActiveRecording(data, now);
            armedName = null;
        }
        if (recording.data.kind != Kind.TOUCH || recording.data.touchFrames.size() >= MAX_FRAMES) return;
        if (recording.lastSampleMs != Long.MIN_VALUE && now - recording.lastSampleMs < MIN_SAMPLE_MS) return;
        long t = Math.max(0L, now - recording.startMs);
        recording.data.touchFrames.add(new TouchFrame(t, boneName, cx, cy, cz, px, py, pz, dx, dy, dz, radius));
        recording.data.durationMs = t;
        recording.lastSampleMs = now;
    }

    public static void recordPinchBegin(UUID entityId, String entityName, String modelName, String boneName,
                                        float cx, float cy, float cz,
                                        float nx, float ny, float nz,
                                        float ax, float ay, float az,
                                        float maxSpanModel, float minFlatSpanModel) {
        if (entityId == null || boneName == null || boneName.isEmpty() || armedName == null) return;
        long now = Util.getMillis();
        MacroData data = new MacroData();
        data.name = armedName;
        data.kind = Kind.PINCH;
        data.targetUuid = entityId.toString();
        data.targetName = entityName == null ? "" : entityName;
        data.modelName = modelName == null ? "" : modelName;
        data.boneName = boneName;
        data.pinchCenter = new float[]{cx, cy, cz};
        data.pinchNormal = new float[]{nx, ny, nz};
        data.pinchAxis = new float[]{ax, ay, az};
        data.pinchMaxSpan = maxSpanModel;
        data.pinchMinFlatSpan = minFlatSpanModel;
        recording = new ActiveRecording(data, now);
        armedName = null;
        data.pinchFrames.add(new PinchFrame(0L, 0f, 0f, maxSpanModel));
        recording.lastSampleMs = now;
    }

    public static void recordPinchFrame(float squeeze, float twistRad, float maxSpanModel) {
        if (recording == null || recording.data.kind != Kind.PINCH || recording.data.pinchFrames.size() >= MAX_FRAMES) return;
        long now = Util.getMillis();
        if (recording.lastSampleMs != Long.MIN_VALUE && now - recording.lastSampleMs < MIN_SAMPLE_MS) return;
        long t = Math.max(0L, now - recording.startMs);
        recording.data.pinchFrames.add(new PinchFrame(t, squeeze, twistRad, maxSpanModel));
        recording.data.durationMs = t;
        recording.lastSampleMs = now;
    }

    /** Called on left mouse button release to persist the captured gesture. */
    public static void finishRecordingIfActive() {
        ActiveRecording rec = recording;
        if (rec == null) return;
        recording = null;
        MacroData data = rec.data;
        int frames = frameCount(data);
        if (frames <= 0) return;
        data.durationMs = Math.max(data.durationMs, 100L);
        try {
            save(data);
            notifyClient(Component.literal("§a已保存触摸动作 §f[" + data.name + "] §7("
                    + data.kind.name().toLowerCase(Locale.ROOT) + ", " + frames + "帧, "
                    + String.format(Locale.ROOT, "%.2fs", data.durationMs / 1000.0)
                    + (data.targetName.isEmpty() ? "" : ", 对象: " + data.targetName) + ")"));
        } catch (IOException e) {
            LOGGER.warn("Failed to save touch macro {}", data.name, e);
            notifyClient(Component.literal("§c保存触摸动作失败: " + e.getMessage()));
        }
    }

    /** Yield any running playbacks on an entity when the player manually interacts with it. */
    public static void yieldForManualInteraction(UUID entityId) {
        if (entityId == null) return;
        List<ActivePlayback> removed = PLAYBACKS.remove(entityId);
        if (removed != null) {
            for (ActivePlayback pb : removed) releasePlayback(pb, false);
        }
    }

    // ---- Playback control (supports multiple concurrent macros per entity) ----

    public static Component play(String name, String targetSpec, boolean loop) {
        if (!isValidName(name)) {
            return Component.literal("§c录制名不合法。");
        }
        MacroData macro = load(name);
        if (macro == null || frameCount(macro) == 0) {
            return Component.literal("§c未找到有效的触摸录制 §f[" + name + "]§c。");
        }
        UUID resolved = resolveTargetUuid(macro, targetSpec);
        if (resolved == null) {
            return Component.literal("§c找不到播放目标（请确保目标实体在附近，或显式指定 @s / crosshair / UUID / 名称）。");
        }
        int concurrent = startPlaybackOn(macro, resolved, loop);
        String mode = loop ? "循环播放" : "单次播放";
        return Component.literal("§a开始" + mode + " §f[" + name + "] §7("
                + macro.kind.name().toLowerCase(Locale.ROOT) + ", "
                + String.format(Locale.ROOT, "%.2fs", macro.durationMs / 1000.0)
                + ", 当前并发: " + concurrent + ")");
    }

    public static boolean playForApi(String name, UUID targetUuid, String targetSpec, boolean loop) {
        if (!isValidName(name)) return false;
        MacroData macro = load(name);
        if (macro == null || frameCount(macro) == 0) return false;
        UUID resolved = targetUuid != null ? targetUuid : resolveTargetUuid(macro, targetSpec);
        if (resolved == null) return false;
        startPlaybackOn(macro, resolved, loop);
        return true;
    }

    private static int startPlaybackOn(MacroData macro, UUID targetUuid, boolean loop) {
        List<ActivePlayback> list = PLAYBACKS.computeIfAbsent(targetUuid, ignored -> new ArrayList<>());
        // Replace only if the exact same macro name is already playing on this entity;
        // different macros run concurrently side by side.
        var it = list.iterator();
        while (it.hasNext()) {
            ActivePlayback existing = it.next();
            if (existing.macro.name.equals(macro.name)) {
                releasePlayback(existing, false);
                it.remove();
            }
        }
        BodyPreviewClient.yieldPhysical(targetUuid);
        list.add(new ActivePlayback(macro, targetUuid, loop, allocateGrabSlot(), Util.getMillis()));
        return list.size();
    }

    /** Slot zero is reserved for the local mouse. Macro and remote grabs share the other slots. */
    public static int allocateGrabSlot() {
        int slot = nextSlot++;
        if (nextSlot <= 0) nextSlot = 1;
        return slot;
    }

    public static boolean isPlaying(String name, UUID targetUuid) {
        if (targetUuid != null) {
            List<ActivePlayback> list = PLAYBACKS.get(targetUuid);
            if (list == null) return false;
            return name == null || name.isBlank()
                    ? !list.isEmpty()
                    : list.stream().anyMatch(pb -> name.equals(pb.macro.name));
        }
        for (List<ActivePlayback> list : PLAYBACKS.values()) {
            if (name == null || name.isBlank()) {
                if (!list.isEmpty()) return true;
            } else if (list.stream().anyMatch(pb -> name.equals(pb.macro.name))) {
                return true;
            }
        }
        return false;
    }

    public static boolean stopSingle(String name, UUID targetUuid) {
        if (name == null || name.isBlank()) return false;
        boolean stopped = false;
        var entryIt = PLAYBACKS.entrySet().iterator();
        while (entryIt.hasNext()) {
            var entry = entryIt.next();
            if (targetUuid != null && !targetUuid.equals(entry.getKey())) continue;
            var it = entry.getValue().iterator();
            while (it.hasNext()) {
                ActivePlayback pb = it.next();
                if (name.equals(pb.macro.name)) {
                    releasePlayback(pb, true);
                    it.remove();
                    stopped = true;
                }
            }
            if (entry.getValue().isEmpty()) entryIt.remove();
        }
        return stopped;
    }

    public static int stopTarget(UUID targetUuid) {
        if (targetUuid == null) return 0;
        List<ActivePlayback> removed = PLAYBACKS.remove(targetUuid);
        if (removed == null || removed.isEmpty()) return 0;
        for (ActivePlayback pb : removed) releasePlayback(pb, true);
        return removed.size();
    }

    public static Component stop(String targetSpec) {
        if (PLAYBACKS.isEmpty()) {
            return Component.literal("§7当前没有正在播放的触摸动作。");
        }
        if (targetSpec == null || targetSpec.isBlank() || "all".equalsIgnoreCase(targetSpec)) {
            int count = stopAllCount();
            return Component.literal("§e已停止全部触摸播放 (" + count + ")。");
        }
        // Allow stopping a specific macro by name across entities, or all macros on a target entity.
        if (stopSingle(targetSpec, null)) {
            return Component.literal("§e已停止触摸播放 §f[" + targetSpec + "]§e。");
        }
        UUID target = resolveTargetUuid(null, targetSpec);
        if (target != null) {
            int stopped = stopTarget(target);
            if (stopped > 0) {
                return Component.literal("§e已停止目标上的 " + stopped + " 个触摸播放。");
            }
        }
        return Component.literal("§e指定目标或名称上没有正在播放的触摸动作。");
    }

    public static int stopAllCount() {
        int count = 0;
        armedName = null;
        recording = null;
        for (List<ActivePlayback> list : List.copyOf(PLAYBACKS.values())) {
            for (ActivePlayback pb : list) {
                releasePlayback(pb, true);
                count++;
            }
        }
        PLAYBACKS.clear();
        return count;
    }

    public static void stopAll() {
        stopAllCount();
    }

    /** Called every world render pass in PlayerBoneRenderFrame.endWorldPass(), independent of BodyInteractionScreen. */
    public static void tickPlayback(Map<UUID, Long> entityHandles, Map<Long, String> handleModels) {
        if (PLAYBACKS.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.isPaused()) return;
        long now = Util.getMillis();

        var mapIt = PLAYBACKS.entrySet().iterator();
        while (mapIt.hasNext()) {
            List<ActivePlayback> list = mapIt.next().getValue();
            var it = list.iterator();
            while (it.hasNext()) {
                ActivePlayback pb = it.next();
                Long handle = entityHandles.get(pb.targetUuid);
                if (handle == null || handle == 0L) {
                    handle = findByModelName(pb.macro.modelName, entityHandles, handleModels);
                }
                if (handle == null || handle == 0L) {
                    if (!pb.loop && now - pb.startMs > Math.max(pb.macro.durationMs, 1000L) + 2000L) {
                        it.remove();
                    }
                    continue;
                }
                if (pb.boundHandle != handle) {
                    if (pb.boundHandle != 0L) releasePlayback(pb, false);
                    pb.boundHandle = handle;
                    pb.cachedBoneIndex = -1;
                    pb.boneCache.clear();
                    pb.pinchBegun = false;
                }

                long duration = Math.max(1L, pb.macro.durationMs);
                long elapsed = now - pb.startMs;
                if (elapsed > duration) {
                    if (pb.loop) {
                        pb.startMs = now;
                        elapsed = 0L;
                    } else {
                        applyAtTime(pb, handle, duration);
                        releasePlayback(pb, true);
                        it.remove();
                        continue;
                    }
                }
                applyAtTime(pb, handle, elapsed);
            }
            if (list.isEmpty()) mapIt.remove();
        }
    }

    private static Long findByModelName(String modelName, Map<UUID, Long> entityHandles, Map<Long, String> handleModels) {
        if (modelName == null || modelName.isBlank()) return null;
        for (var entry : handleModels.entrySet()) {
            if (modelName.equals(entry.getValue()) && entityHandles.containsValue(entry.getKey())) {
                return entry.getKey();
            }
        }
        return null;
    }

    private static void applyAtTime(ActivePlayback pb, long handle, long tMs) {
        var nf = NativeFunc.GetInst();
        switch (pb.macro.kind) {
            case GRAB -> {
                if (pb.macro.grabFrames.isEmpty()) return;
                int bone = resolveBoneIndex(pb, handle, pb.macro.boneName);
                if (bone < 0) return;
                GrabFrame f = sampleGrab(pb.macro.grabFrames, tMs);
                nf.SetBodyInteractionGrab(handle, pb.slot, bone, f.dx, f.dy, f.dz,
                        pb.macro.hitModel[0], pb.macro.hitModel[1], pb.macro.hitModel[2],
                        pb.macro.hitLocal[0], pb.macro.hitLocal[1], pb.macro.hitLocal[2],
                        f.radius);
            }
            case TOUCH -> {
                if (pb.macro.touchFrames.isEmpty()) return;
                TouchFrame f = sampleTouch(pb.macro.touchFrames, tMs);
                int bone = resolveBoneIndex(pb, handle, f.bone);
                if (bone < 0) return;
                float[] contact = new float[]{f.cx, f.cy, f.cz};
                float[] probe = new float[]{f.px, f.py, f.pz, f.dx, f.dy, f.dz};
                nf.SetModelTouch(handle, bone, contact, probe, f.radius);
            }
            case PINCH -> {
                if (pb.macro.pinchFrames.isEmpty()) return;
                int bone = resolveBoneIndex(pb, handle, pb.macro.boneName);
                if (bone < 0) return;
                if (!pb.pinchBegun) {
                    nf.BeginBodyPinch(handle, bone,
                            pb.macro.pinchCenter[0], pb.macro.pinchCenter[1], pb.macro.pinchCenter[2],
                            pb.macro.pinchNormal[0], pb.macro.pinchNormal[1], pb.macro.pinchNormal[2],
                            pb.macro.pinchAxis[0], pb.macro.pinchAxis[1], pb.macro.pinchAxis[2],
                            pb.macro.pinchMaxSpan, pb.macro.pinchMinFlatSpan);
                    pb.pinchBegun = true;
                }
                PinchFrame f = samplePinch(pb.macro.pinchFrames, tMs);
                float maxSpan = f.maxSpan > 1e-4f ? f.maxSpan : pb.macro.pinchMaxSpan;
                nf.UpdateBodyPinch(handle, f.squeeze, f.twist, maxSpan);
            }
        }
    }

    private static void releasePlayback(ActivePlayback pb, boolean smooth) {
        long handle = pb.boundHandle;
        if (handle == 0L) return;
        var nf = NativeFunc.GetInst();
        switch (pb.macro.kind) {
            case GRAB -> nf.ClearBodyInteractionGrab(handle, pb.slot, smooth);
            case TOUCH -> nf.SetModelTouch(handle, -1, new float[3], new float[6], 0f);
            case PINCH -> nf.EndBodyPinch(handle, smooth);
        }
        pb.boundHandle = 0L;
        pb.pinchBegun = false;
    }

    private static int resolveBoneIndex(ActivePlayback pb, long handle, String boneName) {
        if (boneName == null || boneName.isEmpty()) return -1;
        if (boneName.equals(pb.macro.boneName) && pb.cachedBoneIndex >= 0) return pb.cachedBoneIndex;
        Integer cached = pb.boneCache.get(boneName);
        if (cached != null) return cached;
        int found = findBone(handle, boneName);
        pb.boneCache.put(boneName, found);
        if (boneName.equals(pb.macro.boneName)) pb.cachedBoneIndex = found;
        return found;
    }

    public static int findBone(long handle, String boneName) {
        var nf = NativeFunc.GetInst();
        int count = nf.GetBoneCount(handle);
        for (int i = 0; i < count; i++) {
            if (boneName.equals(nf.GetBoneName(handle, i))) return i;
        }
        return -1;
    }

    static GrabFrame sampleGrab(List<GrabFrame> frames, long tMs) {
        int n = frames.size();
        if (n == 1 || tMs <= frames.get(0).t) return frames.get(0);
        if (tMs >= frames.get(n - 1).t) return frames.get(n - 1);
        int hi = 1;
        while (hi < n - 1 && frames.get(hi).t < tMs) hi++;
        GrabFrame a = frames.get(hi - 1);
        GrabFrame b = frames.get(hi);
        float alpha = b.t <= a.t ? 1f : Mth.clamp((float) (tMs - a.t) / (float) (b.t - a.t), 0f, 1f);
        return new GrabFrame(tMs,
                Mth.lerp(alpha, a.dx, b.dx), Mth.lerp(alpha, a.dy, b.dy), Mth.lerp(alpha, a.dz, b.dz),
                Mth.lerp(alpha, a.radius, b.radius));
    }

    static TouchFrame sampleTouch(List<TouchFrame> frames, long tMs) {
        int n = frames.size();
        if (n == 1 || tMs <= frames.get(0).t) return frames.get(0);
        if (tMs >= frames.get(n - 1).t) return frames.get(n - 1);
        int hi = 1;
        while (hi < n - 1 && frames.get(hi).t < tMs) hi++;
        TouchFrame a = frames.get(hi - 1);
        TouchFrame b = frames.get(hi);
        if (!a.bone.equals(b.bone)) return b;
        float alpha = b.t <= a.t ? 1f : Mth.clamp((float) (tMs - a.t) / (float) (b.t - a.t), 0f, 1f);
        float dx = Mth.lerp(alpha, a.dx, b.dx);
        float dy = Mth.lerp(alpha, a.dy, b.dy);
        float dz = Mth.lerp(alpha, a.dz, b.dz);
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len > 1e-5f) { dx /= len; dy /= len; dz /= len; }
        return new TouchFrame(tMs, a.bone,
                Mth.lerp(alpha, a.cx, b.cx), Mth.lerp(alpha, a.cy, b.cy), Mth.lerp(alpha, a.cz, b.cz),
                Mth.lerp(alpha, a.px, b.px), Mth.lerp(alpha, a.py, b.py), Mth.lerp(alpha, a.pz, b.pz),
                dx, dy, dz, Mth.lerp(alpha, a.radius, b.radius));
    }

    static PinchFrame samplePinch(List<PinchFrame> frames, long tMs) {
        int n = frames.size();
        if (n == 1 || tMs <= frames.get(0).t) return frames.get(0);
        if (tMs >= frames.get(n - 1).t) return frames.get(n - 1);
        int hi = 1;
        while (hi < n - 1 && frames.get(hi).t < tMs) hi++;
        PinchFrame a = frames.get(hi - 1);
        PinchFrame b = frames.get(hi);
        float alpha = b.t <= a.t ? 1f : Mth.clamp((float) (tMs - a.t) / (float) (b.t - a.t), 0f, 1f);
        return new PinchFrame(tMs,
                Mth.lerp(alpha, a.squeeze, b.squeeze),
                Mth.lerp(alpha, a.twist, b.twist),
                Mth.lerp(alpha, a.maxSpan, b.maxSpan));
    }

    private static UUID resolveTargetUuid(MacroData macro, String targetSpec) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || mc.player == null) return null;
        if (targetSpec == null || targetSpec.isBlank()) {
            if (macro != null && macro.targetUuid != null && !macro.targetUuid.isBlank()) {
                try {
                    UUID saved = UUID.fromString(macro.targetUuid);
                    for (Entity e : mc.level.entitiesForRendering()) {
                        if (e.getUUID().equals(saved)) return saved;
                    }
                    return saved; // tickPlayback will also try modelName fallback if UUID is absent.
                } catch (IllegalArgumentException ignored) {}
            }
            if (mc.hitResult instanceof EntityHitResult hit && hit.getEntity() instanceof LivingEntity living) {
                return living.getUUID();
            }
            return mc.player.getUUID();
        }
        if ("@s".equalsIgnoreCase(targetSpec) || "self".equalsIgnoreCase(targetSpec)) {
            return mc.player.getUUID();
        }
        if ("crosshair".equalsIgnoreCase(targetSpec)) {
            return mc.hitResult instanceof EntityHitResult hit && hit.getEntity() instanceof LivingEntity living
                    ? living.getUUID() : null;
        }
        try {
            return UUID.fromString(targetSpec);
        } catch (IllegalArgumentException ignored) {}
        String needle = targetSpec.toLowerCase(Locale.ROOT);
        List<LivingEntity> matches = new ArrayList<>();
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e instanceof LivingEntity living && !living.isRemoved()
                    && living.getDisplayName().getString().toLowerCase(Locale.ROOT).contains(needle)) {
                matches.add(living);
            }
        }
        matches.sort(Comparator.comparingDouble(e -> e.distanceToSqr(mc.player)));
        return matches.isEmpty() ? null : matches.get(0).getUUID();
    }

    static void save(MacroData data) throws IOException {
        Path dir = storageDir();
        Files.createDirectories(dir);
        Path file = dir.resolve(data.name + ".json");
        Files.writeString(file, GSON.toJson(data), StandardCharsets.UTF_8);
    }

    static MacroData load(String name) {
        if (!isValidName(name)) return null;
        Path file = storageDir().resolve(name + ".json");
        if (!Files.isRegularFile(file)) return null;
        try {
            return GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), MacroData.class);
        } catch (Exception e) {
            LOGGER.warn("Failed to load touch macro {}", name, e);
            return null;
        }
    }

    private static int frameCount(MacroData data) {
        if (data == null || data.kind == null) return 0;
        return switch (data.kind) {
            case GRAB -> data.grabFrames == null ? 0 : data.grabFrames.size();
            case TOUCH -> data.touchFrames == null ? 0 : data.touchFrames.size();
            case PINCH -> data.pinchFrames == null ? 0 : data.pinchFrames.size();
        };
    }

    private static void notifyClient(Component msg) {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.player != null) {
            mc.player.displayClientMessage(msg, false);
        }
    }
}
