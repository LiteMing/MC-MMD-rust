package com.shiroha.mmdskin.render.shader;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.List;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.material.SubMeshSpan;
import com.shiroha.mmdskin.surface.SurfaceCanvasPacket;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.entity.Entity;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL33C;

/** Client RAM cache and render-thread owner for material-local canvases. */
public final class SurfaceCanvasClient {
    private static final int SIZE = 512;
    /** Shader flag bits: 1 mask layers, 2 paint layers, 4 decal layers (wounds, bandages), 8 wet film. */
    private static final int DECAL_FLAG = 4, WET_FLAG = 8;
    private static final int WET_LIFETIME = 80;
    private static final Map<ModelKey, CompoundTag> SNAPSHOTS = new HashMap<>();
    private static final Map<CanvasKey, Canvas> CANVASES = new HashMap<>();
    /** Per-material flags of each snapshot, rebuilt once after the snapshot changes instead of per draw. */
    private static final Map<ModelKey, MaterialFlags> FLAGS = new HashMap<>();
    private static final ConcurrentLinkedQueue<Integer> pendingDeletes = new ConcurrentLinkedQueue<>();
    private static int emptyTexture;
    private static int previousTexture;
    private static int previousActive;
    private static int boundUnit = -1;

    private SurfaceCanvasClient() {}

    /** Canvas owner for a draw. Placed scene models and previews render without an entity and own no canvas. */
    public static UUID owner(Entity entity) { return entity == null ? null : entity.getUUID(); }

    public static synchronized void receive(UUID entity, String model, CompoundTag snapshot) {
        receiveFullSync(entity, model, snapshot);
    }

    public static synchronized void receivePacket(SurfaceCanvasPacket packet) {
        switch (packet.kind()) {
            case SurfaceCanvasPacket.KIND_FULL_SYNC -> receiveFullSync(packet.entity(), packet.model(), packet.data());
            case SurfaceCanvasPacket.KIND_STROKE -> receiveStroke(packet.entity(), packet.model(), packet.data());
            case SurfaceCanvasPacket.KIND_SET_DECALS -> receiveSetDecals(packet.entity(), packet.model(), packet.data().getList("decals", 10));
            case SurfaceCanvasPacket.KIND_CLEAR -> receiveClear(packet.entity(), packet.model(), packet.data().getInt("mask"));
            case SurfaceCanvasPacket.KIND_HEAT -> receiveHeat(packet.entity(), packet.model(), packet.material(), packet.x(), packet.y(), packet.z(), packet.radius(), packet.strength());
            default -> throw new IllegalArgumentException("Unknown surface canvas packet kind " + packet.kind());
        }
    }

    public static synchronized void receiveFullSync(UUID entity, String model, CompoundTag snapshot) {
        ModelKey key = new ModelKey(entity, model);
        FLAGS.remove(key);
        if (snapshot == null || snapshot.isEmpty()) SNAPSHOTS.remove(key);
        else SNAPSHOTS.put(key, snapshot.copy());
        for (var entry : CANVASES.entrySet()) {
            if (entry.getKey().model.equals(key)) entry.getValue().dirty = true;
        }
        if (snapshot == null || snapshot.isEmpty()) removeCanvases(key);
    }

    /** Appends one canonical stroke to RAM and queues it for a single GPU stamp. */
    public static synchronized void receiveStroke(UUID entity, String model, CompoundTag strokeTag) {
        if (strokeTag.getInt("op") == 5) {
            String material = strokeTag.getString("m");
            if (material.isEmpty() || "*".equals(material)) return;
            Canvas canvas = CANVASES.computeIfAbsent(new CanvasKey(new ModelKey(entity, model), material), ignored -> new Canvas());
            if (canvas.wetPending.size() == 128) canvas.wetPending.remove(0);
            canvas.wetPending.add(strokeTag.copy());
            return;
        }
        ModelKey modelKey = new ModelKey(entity, model);
        CompoundTag snapshot = SNAPSHOTS.computeIfAbsent(modelKey, ignored -> new CompoundTag());
        ListTag strokes = snapshot.getList("strokes", 10);
        strokes.add(strokeTag.copy());
        snapshot.put("strokes", strokes);
        FLAGS.remove(modelKey);
        String material = strokeTag.getString("m");
        if ("*".equals(material)) {
            for (var entry : CANVASES.entrySet()) {
                if (!entry.getKey().model.equals(modelKey)) continue;
                entry.getValue().pending.add(strokeTag.copy());
                entry.getValue().flags = snapshotFlags(modelKey, snapshot, entry.getKey().material);
            }
        } else {
            Canvas canvas = CANVASES.computeIfAbsent(new CanvasKey(modelKey, material), ignored -> new Canvas());
            canvas.pending.add(strokeTag.copy());
            canvas.flags = snapshotFlags(modelKey, snapshot, material);
        }
    }

    public static synchronized void receiveSetDecals(UUID entity, String model, ListTag decals) {
        ModelKey key = new ModelKey(entity, model);
        CompoundTag snapshot = SNAPSHOTS.computeIfAbsent(key, ignored -> new CompoundTag());
        snapshot.put("decals", decals.copy());
        FLAGS.remove(key);
        for (var entry : CANVASES.entrySet()) {
            if (!entry.getKey().model.equals(key)) continue;
            entry.getValue().decalsDirty = true;
            entry.getValue().flags = snapshotFlags(key, snapshot, entry.getKey().material);
        }
    }

    public static synchronized void receiveHeat(UUID entity, String model, String material, float x, float y, float z,
                                                 float radius, float strength) {
        Canvas canvas = CANVASES.computeIfAbsent(new CanvasKey(new ModelKey(entity, model), material), ignored -> new Canvas());
        canvas.heat = new Heat(x, y, z, radius, strength);
        canvas.heatActive = true;
        canvas.heatTick = Long.MIN_VALUE;
        CompoundTag pulse = new CompoundTag(); pulse.putString("m", material); pulse.putInt("c", 4); pulse.putInt("b", 0);
        pulse.putInt("op", 0); pulse.putDouble("ax", x); pulse.putDouble("ay", y); pulse.putDouble("az", z);
        pulse.putDouble("bx", x); pulse.putDouble("by", y); pulse.putDouble("bz", z);
        pulse.putDouble("r", radius); pulse.putDouble("s", strength); pulse.putFloat("strength", strength);
        canvas.pending.add(pulse);
    }

    public static synchronized void receiveClear(UUID entity, String model, int channelMask) {
        ModelKey key = new ModelKey(entity, model);
        CompoundTag snapshot = SNAPSHOTS.get(key);
        if (snapshot == null) return;
        clearSnapshot(snapshot, channelMask);
        FLAGS.remove(key);
        for (var entry : CANVASES.entrySet()) {
            if (entry.getKey().model.equals(key)) {
                entry.getValue().clearMask |= channelMask;
                entry.getValue().pending.clear();
                entry.getValue().flags = snapshotFlags(key, snapshot, entry.getKey().material);
            }
        }
    }

    public static synchronized boolean hasCanvas(UUID entity, String model) {
        if (entity == null) return false;
        ModelKey key = new ModelKey(entity, model);
        CompoundTag snapshot = SNAPSHOTS.get(key);
        return snapshotFlags(key, snapshot, "*") != 0 || CANVASES.entrySet().stream().anyMatch(entry ->
                entry.getKey().model.equals(key) && entry.getValue().hasWet());
    }

    /** Headless state view used by client cache regression tests. */
    public static synchronized CanvasState state(UUID entity, String model, String material) {
        Canvas canvas = CANVASES.get(new CanvasKey(new ModelKey(entity, model), material));
        return canvas == null ? new CanvasState(false, false, 0, 0, false)
                : new CanvasState(canvas.dirty, canvas.decalsDirty, canvas.pending.size(), canvas.clearMask, canvas.heatActive);
    }
    public record CanvasState(boolean fullRebuild, boolean decalsDirty, int queuedStrokes, int clearMask, boolean heatActive) {}

    public static synchronized int texture(UUID entity, String model) { return texture(entity, model, "*"); }

    public static synchronized int texture(UUID entity, String model, String material) {
        drainDeletes();
        CanvasKey key = new CanvasKey(new ModelKey(entity, model), material == null ? "" : material);
        CompoundTag snapshot = SNAPSHOTS.get(key.model);
        int flags = flags(key, snapshot);
        if (flags == 0) return emptyTexture();
        Canvas canvas = CANVASES.computeIfAbsent(key, ignored -> new Canvas());
        canvas.flags = flags;
        if (canvas.texture == 0) canvas.texture = allocate(SIZE, SIZE);
        return canvas.texture;
    }

    public static synchronized int flags(UUID entity, String model) { return flags(entity, model, "*"); }
    public static synchronized int flags(UUID entity, String model, String material) {
        ModelKey key = new ModelKey(entity, model);
        return flags(new CanvasKey(key, material == null ? "" : material), SNAPSHOTS.get(key));
    }

    private static int flags(CanvasKey key, CompoundTag snapshot) {
        Canvas canvas = CANVASES.get(key);
        return snapshotFlags(key.model, snapshot, key.material)
                | (canvas != null && canvas.hasWet() ? WET_FLAG : 0);
    }

    public static synchronized void bind(UUID entity, String model, int unit) { bind(entity, model, "*", unit); }
    public static synchronized void bind(UUID entity, String model, String material, int unit) {
        int currentActive = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        if (boundUnit < 0) {
            previousActive = currentActive;
            boundUnit = unit;
            GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + unit);
            previousTexture = GL33C.glGetInteger(GL33C.GL_TEXTURE_BINDING_2D_ARRAY);
        } else if (boundUnit != unit) {
            GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + boundUnit);
            GL33C.glBindTexture(GL33C.GL_TEXTURE_2D_ARRAY, previousTexture);
            GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + unit);
            previousTexture = GL33C.glGetInteger(GL33C.GL_TEXTURE_BINDING_2D_ARRAY);
            boundUnit = unit;
        } else GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + unit);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D_ARRAY, texture(entity, model, material));
        GL33C.glActiveTexture(currentActive);
    }

    public static synchronized void restoreBinding(int unit) {
        if (boundUnit < 0) return;
        int active = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + boundUnit);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D_ARRAY, previousTexture);
        GL33C.glActiveTexture(previousActive == 0 ? active : previousActive);
        boundUnit = -1;
    }

    public static synchronized void remove(UUID entity) {
        SNAPSHOTS.keySet().removeIf(key -> key.entity.equals(entity));
        FLAGS.keySet().removeIf(key -> key.entity.equals(entity));
        CANVASES.entrySet().removeIf(entry -> {
            if (!entry.getKey().model.entity.equals(entity)) return false;
            queueDelete(entry.getValue().texture);
            return true;
        });
    }

    /** Queues GL deletion and preserves authoritative RAM snapshots for resource reload. */
    public static synchronized void disposeTextures() {
        CANVASES.values().forEach(canvas -> { queueDelete(canvas.texture); canvas.texture = 0; canvas.dirty = true; });
        queueDelete(emptyTexture);
        emptyTexture = 0;
        drainDeletes();
        SurfaceCanvasStamper.dispose();
    }

    public static synchronized void flush(UUID entity, String model, int restPosVbo, int uv0Vbo, int indexVbo,
            int indexType, int indexElementSize, List<SubMeshSpan> subMeshes, ModelMaterial[] materials, long gameTick) {
        drainDeletes();
        ModelKey modelKey = new ModelKey(entity, model);
        CompoundTag snapshot = SNAPSHOTS.get(modelKey);
        if (subMeshes == null || materials == null) return;
        for (ModelMaterial mat : materials) {
            if (mat == null || mat.name == null || mat.name.isEmpty()) continue;
            CanvasKey key = new CanvasKey(modelKey, mat.name);
            int matFlags = flags(key, snapshot);
            if (matFlags == 0) continue;
            Canvas canvas = CANVASES.computeIfAbsent(key, ignored -> new Canvas());
            canvas.flags = matFlags;
            if (canvas.texture == 0) { canvas.texture = allocate(SIZE, SIZE); canvas.dirty = true; }
        }
        for (var entry : CANVASES.entrySet()) {
            CanvasKey key = entry.getKey(); Canvas canvas = entry.getValue();
            if (!key.model.equals(modelKey) || "*".equals(key.material) || canvas.texture == 0 || canvas.flags == 0) continue;
            if (canvas.dirty) {
                SurfaceCanvasStamper.clearLayers(canvas.texture, 0, 6);
                if (snapshot != null) {
                    SurfaceCanvasStamper.stampBands(canvas.texture, key.material, materials, subMeshes,
                            restPosVbo, uv0Vbo, indexVbo, indexType, indexElementSize, snapshot);
                    ListTag strokes = snapshot.getList("strokes", 10);
                    for (int i = 0; i < strokes.size(); i++) {
                        CompoundTag st = strokes.getCompound(i);
                        if (!matches(key.material, st.getString("m"))) continue;
                        SurfaceCanvasStamper.stamp(canvas.texture, key.material,
                                materials, subMeshes, restPosVbo, uv0Vbo, indexVbo, indexType, indexElementSize, st, false);
                    }
                    SurfaceCanvasStamper.stampDecals(canvas.texture, key.material, materials, subMeshes,
                            restPosVbo, uv0Vbo, indexVbo, indexType, indexElementSize, snapshot.getList("decals", 10));
                }
                canvas.dirty = false; canvas.decalsDirty = false; canvas.pending.clear(); canvas.clearMask = 0;
            } else {
                if (canvas.clearMask != 0) {
                    if ((canvas.clearMask & 32) != 0) SurfaceCanvasStamper.clearLayers(canvas.texture, 4, 2);
                    else SurfaceCanvasStamper.clearChannels(canvas.texture, canvas.clearMask);
                    canvas.clearMask = 0;
                }
                for (CompoundTag stroke : canvas.pending) SurfaceCanvasStamper.stamp(canvas.texture, key.material,
                        materials, subMeshes, restPosVbo, uv0Vbo, indexVbo, indexType, indexElementSize, stroke, false);
                canvas.pending.clear();
                if (canvas.decalsDirty) {
                    SurfaceCanvasStamper.clearLayers(canvas.texture, 4, 2);
                    SurfaceCanvasStamper.stampDecals(canvas.texture, key.material, materials, subMeshes,
                            restPosVbo, uv0Vbo, indexVbo, indexType, indexElementSize, snapshot.getList("decals", 10));
                    canvas.decalsDirty = false;
                }
            }
            if (canvas.heatActive && (canvas.heatTick == Long.MIN_VALUE || gameTick - canvas.heatTick >= 2)) {
                SurfaceCanvasStamper.decayHeat(canvas.texture);
                canvas.heatTick = gameTick;
                canvas.heat = new Heat(canvas.heat.x, canvas.heat.y, canvas.heat.z, canvas.heat.radius,
                        canvas.heat.strength - (2.0f / 255.0f));
                if (canvas.heat.strength <= 0) canvas.heatActive = false;
            }
            if (canvas.wet && gameTick - canvas.wetTick >= 2) {
                if (gameTick - canvas.wetAt >= WET_LIFETIME) {
                    SurfaceCanvasStamper.clearLayers(canvas.texture, 6, 2);
                    canvas.wet = false;
                } else SurfaceCanvasStamper.decayWet(canvas.texture, (float) Math.pow(.91, (gameTick - canvas.wetTick) / 2.0));
                canvas.wetTick = gameTick;
            }
            if (!canvas.wetPending.isEmpty()) {
                for (CompoundTag stroke : canvas.wetPending) {
                    long age = stroke.contains("tick") ? Math.max(0, gameTick - stroke.getLong("tick")) : 0;
                    if (age >= WET_LIFETIME) continue;
                    stroke.putFloat("strength", (float) (stroke.getFloat("strength") * Math.pow(.91, age / 2.0)));
                    SurfaceCanvasStamper.stamp(canvas.texture, key.material, materials, subMeshes,
                            restPosVbo, uv0Vbo, indexVbo, indexType, indexElementSize, stroke, false);
                    if (!canvas.wet) canvas.wetTick = gameTick;
                    canvas.wetAt = Math.max(canvas.wetAt, gameTick - age);
                    canvas.wet = true;
                }
                canvas.wetPending.clear();
            }
        }
    }

    public static synchronized void clear() {
        disposeTextures();
        SNAPSHOTS.clear();
        FLAGS.clear();
        CANVASES.clear();
    }

    private static void removeCanvases(ModelKey key) {
        CANVASES.entrySet().removeIf(entry -> {
            if (!entry.getKey().model.equals(key)) return false;
            queueDelete(entry.getValue().texture);
            return true;
        });
    }

    private static void queueDelete(int texture) { if (texture != 0) pendingDeletes.add(texture); }
    private static void drainDeletes() { Integer texture; while ((texture = pendingDeletes.poll()) != null) GL33C.glDeleteTextures(texture); }

    private static int snapshotFlags(ModelKey key, CompoundTag snapshot, String material) {
        if (snapshot == null) return 0;
        MaterialFlags flags = FLAGS.get(key);
        if (flags == null) FLAGS.put(key, flags = MaterialFlags.scan(snapshot));
        return flags.get(material);
    }

    /** Mask (1), paint (2) and decal (4) presence per stored material; "*" entries apply to every material. */
    private record MaterialFlags(Map<String, Integer> byMaterial, int wildcard, int any) {
        int get(String material) {
            return "*".equals(material) ? any : byMaterial.getOrDefault(material, 0) | wildcard;
        }

        static MaterialFlags scan(CompoundTag snapshot) {
            Map<String, Integer> byMaterial = new HashMap<>();
            int[] shared = {0};
            java.util.function.ObjIntConsumer<String> add = (stored, bits) -> {
                if (bits == 0) return;
                if ("*".equals(stored)) shared[0] |= bits;
                else byMaterial.merge(stored, bits, (a, b) -> a | b);
            };
            ListTag cells = snapshot.getList("cells", 10);
            for (int i = 0; i < cells.size(); i++) {
                CompoundTag cell = cells.getCompound(i);
                boolean mask = cell.getFloat("d") > 0 || cell.getFloat("b") > 0 || cell.getFloat("s") > 0;
                add.accept(cell.getString("m"), (mask ? 1 : 0) | (cell.getFloat("p") > 0 ? 2 : 0));
            }
            ListTag bands = snapshot.getList("bands", 5);
            for (int i = 0; i < bands.size(); i++) if (bands.getFloat(i) > 0) shared[0] |= 1;
            ListTag strokes = snapshot.getList("strokes", 10);
            for (int i = 0; i < strokes.size(); i++) {
                CompoundTag stroke = strokes.getCompound(i);
                add.accept(stroke.getString("m"), stroke.getInt("c") == 16 ? 2 : 1);
            }
            ListTag decals = snapshot.getList("decals", 10);
            // Decals live on their own layers; surface_canvas.glsl only samples them under flag 4.
            for (int i = 0; i < decals.size(); i++) add.accept(decals.getCompound(i).getString("m"), DECAL_FLAG);
            int any = shared[0];
            for (int bits : byMaterial.values()) any |= bits;
            return new MaterialFlags(Map.copyOf(byMaterial), shared[0], any);
        }
    }

    private static boolean matches(String requested, String stored) { return requested.equals("*") || stored.equals("*") || requested.equals(stored); }

    private static void clearSnapshot(CompoundTag snapshot, int mask) {
        ListTag cells = snapshot.getList("cells", 10), kept = new ListTag();
        for (int i = 0; i < cells.size(); i++) {
            CompoundTag cell = cells.getCompound(i).copy();
            if ((mask & 1) != 0) cell.putFloat("d", 0);
            if ((mask & 2) != 0) cell.putFloat("b", 0);
            if ((mask & 8) != 0) cell.putFloat("s", 0);
            if ((mask & 16) != 0) cell.putFloat("p", 0);
            if (cell.getFloat("d") + cell.getFloat("b") + cell.getFloat("s") + cell.getFloat("p") > 0) kept.add(cell);
        }
        snapshot.put("cells", kept);
        if ((mask & 1) != 0) snapshot.put("bands", new ListTag());
        if ((mask & 32) != 0) snapshot.put("decals", new ListTag());
        ListTag strokes = snapshot.getList("strokes", 10), remaining = new ListTag();
        for (int i = 0; i < strokes.size(); i++) {
            CompoundTag stroke = strokes.getCompound(i);
            int channel = stroke.getInt("c");
            if ((mask & channel) == 0) remaining.add(stroke.copy());
        }
        snapshot.put("strokes", remaining);
    }

    private static int emptyTexture() { if (emptyTexture == 0) emptyTexture = allocate(1, 1); return emptyTexture; }
    private static int allocate(int width, int height) {
        int active = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        int texture = GL33C.glGenTextures();
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D_ARRAY, texture);
        GL33C.glTexImage3D(GL33C.GL_TEXTURE_2D_ARRAY, 0, GL33C.GL_RGBA8, width, height, 8, 0,
                GL33C.GL_RGBA, GL33C.GL_UNSIGNED_BYTE, BufferUtils.createByteBuffer(width * height * 8 * 4));
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D_ARRAY, GL33C.GL_TEXTURE_MIN_FILTER, GL33C.GL_LINEAR);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D_ARRAY, GL33C.GL_TEXTURE_MAG_FILTER, GL33C.GL_LINEAR);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D_ARRAY, GL33C.GL_TEXTURE_WRAP_S, GL33C.GL_REPEAT);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D_ARRAY, GL33C.GL_TEXTURE_WRAP_T, GL33C.GL_REPEAT);
        GL33C.glActiveTexture(active);
        return texture;
    }

    private record ModelKey(UUID entity, String model) {}
    private record CanvasKey(ModelKey model, String material) {}
    private record Heat(float x, float y, float z, float radius, float strength) {}
    private static final class Canvas {
        int texture, flags, clearMask; boolean dirty = true, decalsDirty, heatActive; long heatTick;
        Heat heat; final java.util.ArrayList<CompoundTag> pending = new java.util.ArrayList<>();
        boolean wet;
        long wetAt, wetTick;
        final java.util.ArrayList<CompoundTag> wetPending = new java.util.ArrayList<>();
        boolean hasWet() { return wet || !wetPending.isEmpty(); }
    }
}
