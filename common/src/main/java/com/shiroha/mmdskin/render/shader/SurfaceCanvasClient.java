package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.surface.Decal;
import com.shiroha.mmdskin.surface.SurfaceChannels;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.List;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.material.SubMeshSpan;
import com.shiroha.mmdskin.surface.SurfaceCanvasPacket;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.entity.Entity;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryUtil;

/** Client RAM cache and render-thread owner for material-local canvases. */
public final class SurfaceCanvasClient {
    private static final int SIZE = 512;
    /** A canvas holding only whole-body dirt: low-frequency bands, noise added in the shader. */
    private static final int DIRT_SIZE = 256;
    /**
     * Shader flag bits: 1 mask layers, 2 paint layers, 4 decals (wounds, bandages; drawn by the material shaders
     * from uniforms, no layers), 8 wet film, 16 single layout (each group is one layer; without it a group holds a
     * layer per body half, the layout of every canvas before 0.9.50), 32 transient gel.
     */
    private static final int DECAL_FLAG = 4, WET_FLAG = 8, SINGLE_FLAG = 16, GEL_FLAG = 32;
    /** Without spare texture units the shaders fall back to this many preset decals per material, the newest. */
    public static final int DECAL_LIMIT = 24;
    private static final Map<ModelKey, CompoundTag> SNAPSHOTS = new HashMap<>();
    private static final Map<CanvasKey, Canvas> CANVASES = new HashMap<>();
    /** Per-material flags of each snapshot, rebuilt once after the snapshot changes instead of per draw. */
    private static final Map<ModelKey, MaterialFlags> FLAGS = new HashMap<>();
    /** Client-local decals drawn after the synced ones (tool previews); never saved or sent. */
    private static final Map<ModelKey, List<Decal>> PREVIEWS = new HashMap<>();
    /** Internal client-local transient decals for live pinch blanching/halo; independent from external tool previews. */
    private static final Map<ModelKey, List<Decal>> PINCH_PREVIEWS = new HashMap<>();
    /** Persistent client-local post-release pinch/twist hyperemia marks that fade out smoothly over time. */
    private static final Map<ModelKey, List<FadingMarks>> FADING_PINCH_MARKS = new HashMap<>();
    private static final int MAX_FADING_PINCH_GROUPS = 8;
    private record FadingMarks(List<Decal> marks, long createdMs, long holdMs, long fadeMs) {
        float factor(long now) {
            long age = Math.max(0L, now - createdMs);
            if (age <= holdMs) return 1.0f;
            if (age >= holdMs + fadeMs) return 0.0f;
            float t = (float) (age - holdMs) / (float) Math.max(1L, fadeMs);
            float inv = 1.0f - t;
            return inv * inv;
        }
    }
    private static final Map<CanvasKey, PreviewSet> PREVIEW_SETS = new HashMap<>();
    /** A material's synced decals with the previews and the derived gap fills joined in, cached by identity. */
    private record PreviewSet(DecalSet base, List<Decal> preview, List<Decal> pinchPreview, List<Decal> fills, DecalSet combined) {}
    /** Facial-feature and hair materials of each model; whole-body dirt gives them no canvas. */
    private static final Map<String, Set<String>> FACIAL = new HashMap<>();
    /**
     * Materials of each model whose UV regions no two body halves share. Their canvases keep one layer per group:
     * the split layout exists only because mirrored halves would otherwise stamp into the same texels.
     */
    private static final Map<String, Set<String>> SINGLE_LAYER = new HashMap<>();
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
            Film film = canvas.film(SurfaceCanvasStamper.filmGroup(strokeTag));
            if (film.pending.size() == 128) film.pending.remove(0);
            film.pending.add(strokeTag.copy());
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
        receiveHeatSegment(entity, model, material, x, y, z, x, y, z, radius, strength, 0);
    }

    public static synchronized void receiveHeatSegment(UUID entity, String model, String material,
                                                       float ax, float ay, float az,
                                                       float bx, float by, float bz,
                                                       float radius, float strength, int brush) {
        if (entity == null || model == null || material == null || material.isEmpty() || "*".equals(material)) return;
        float clamped = Math.max(0f, Math.min(1f, strength));
        if (clamped <= 0f) return;
        Canvas canvas = CANVASES.computeIfAbsent(new CanvasKey(new ModelKey(entity, model), material), ignored -> new Canvas());
        // Track screen-blend upper bound so overlapping stamps always decay completely back to zero.
        float existing = canvas.heatActive && canvas.heat != null ? Math.max(0f, canvas.heat.strength) : 0f;
        float peak = Math.min(1.0f, existing + clamped * (1.0f - existing));
        canvas.heat = new Heat(ax, ay, az, radius, peak);
        canvas.heatActive = true;
        canvas.heatTick = Long.MIN_VALUE;
        CompoundTag pulse = new CompoundTag(); pulse.putString("m", material); pulse.putInt("c", 4); pulse.putInt("b", brush);
        pulse.putInt("op", 0); pulse.putDouble("ax", ax); pulse.putDouble("ay", ay); pulse.putDouble("az", az);
        pulse.putDouble("bx", bx); pulse.putDouble("by", by); pulse.putDouble("bz", bz);
        pulse.putDouble("r", radius); pulse.putDouble("s", clamped); pulse.putFloat("strength", clamped);
        if (canvas.heatPending.size() == 32) canvas.heatPending.remove(0);
        canvas.heatPending.add(pulse);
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
        pruneFadingMarks(key, System.currentTimeMillis());
        return snapshotFlags(key, snapshot, "*") != 0 || PREVIEWS.containsKey(key) || PINCH_PREVIEWS.containsKey(key)
                || FADING_PINCH_MARKS.containsKey(key)
                || CANVASES.entrySet().stream().anyMatch(entry ->
                entry.getKey().model.equals(key) && (entry.getValue().filmFlags() != 0 || entry.getValue().hasHeat()));
    }

    /** Headless state view used by client cache regression tests. */
    public static synchronized CanvasState state(UUID entity, String model, String material) {
        Canvas canvas = CANVASES.get(new CanvasKey(new ModelKey(entity, model), material));
        return canvas == null ? new CanvasState(false, false, 0, 0, false)
                : new CanvasState(canvas.dirty, canvas.decalsDirty, canvas.pending.size() + canvas.heatPending.size(), canvas.clearMask, canvas.heatActive);
    }
    public record CanvasState(boolean fullRebuild, boolean decalsDirty, int queuedStrokes, int clearMask, boolean heatActive) {}

    public static synchronized int texture(UUID entity, String model) { return texture(entity, model, "*"); }

    public static synchronized int texture(UUID entity, String model, String material) {
        drainDeletes();
        CanvasKey key = new CanvasKey(new ModelKey(entity, model), material == null ? "" : material);
        CompoundTag snapshot = SNAPSHOTS.get(key.model);
        int flags = flags(key, snapshot);
        int content = flags & ~DECAL_FLAG;
        if (content == 0) return emptyTexture();
        Canvas canvas = CANVASES.computeIfAbsent(key, ignored -> new Canvas());
        canvas.flags = content;
        ensureTexture(canvas, sizeFor(key, content), split(key.model.model, key.material));
        return canvas.texture;
    }

    /** Allocate the fourth group only when this material actually has a gel stroke. */
    public static int groupsFor(int flags) {
        int content = flags & ~(DECAL_FLAG | SINGLE_FLAG);
        if ((content & GEL_FLAG) != 0) return SurfaceCanvasStamper.GEL + 1;
        return content == 0 ? 0 : (content & ~1) == 0 ? 1 : SurfaceCanvasStamper.WET + 1;
    }
    public static int layersFor(int flags, boolean split) { return SurfaceCanvasStamper.layers(groupsFor(flags), split); }
    public static int layersFor(int flags) { return layersFor(flags, true); }

    /** Whether a material's canvas keeps a layer per body half. Unknown models and materials stay split. */
    public static synchronized boolean split(String model, String material) {
        Set<String> single = SINGLE_LAYER.get(model);
        return single == null || !single.contains(material);
    }

    /** Whether the allocated canvas of a material uses the split layout; true when it has none. */
    public static synchronized boolean split(UUID entity, String model, String material) {
        Canvas canvas = CANVASES.get(new CanvasKey(new ModelKey(entity, model), material == null ? "" : material));
        return canvas == null || canvas.texture == 0 || canvas.split;
    }

    /** Flags for the material shaders: content flags plus SINGLE_FLAG when the bound canvas is not split. */
    public static synchronized int shaderFlags(UUID entity, String model, String material) {
        int flags = flags(entity, model, material);
        return flags != 0 && !split(entity, model, material) ? flags | SINGLE_FLAG : flags;
    }

    /** Preset decals packed for the uniform fallback: three vec4 per decal (see SurfaceCanvasUniforms). */
    public record Decals(int count, float[] center, float[] shape, float[] color) {
        public static final Decals EMPTY = new Decals(0, new float[0], new float[0], new float[0]);
    }

    /**
     * One material's decals: all of them in order (oldest first) for the grid path, and the newest
     * {@link #DECAL_LIMIT} preset ones packed for programs without spare texture units. The list is the same object
     * until the snapshot changes, which is what the GPU grid cache keys on.
     */
    public record DecalSet(List<Decal> all, Decals fallback) {
        public static final DecalSet EMPTY = new DecalSet(List.of(), Decals.EMPTY);
        public boolean isEmpty() { return all.isEmpty(); }

        public static DecalSet of(List<Decal> all) {
            if (all.isEmpty()) return EMPTY;
            var presets = all.stream().filter(d -> !d.isStrip()).toList();
            int n = Math.min(DECAL_LIMIT, presets.size()), from = presets.size() - n;
            if (n == 0) return new DecalSet(List.copyOf(all), Decals.EMPTY);
            float[] center = new float[n * 4], shape = new float[n * 4], color = new float[n * 4];
            for (int i = 0; i < n; i++) packDecal(presets.get(from + i), center, shape, color, i);
            return new DecalSet(List.copyOf(all), new Decals(n, center, shape, color));
        }
    }

    public static synchronized DecalSet decals(UUID entity, String model, String material) {
        if (entity == null) return DecalSet.EMPTY;
        ModelKey key = new ModelKey(entity, model);
        String name = material == null ? "" : material;
        CompoundTag snapshot = SNAPSHOTS.get(key);
        DecalSet base = snapshot == null || snapshotFlags(key, snapshot, name) == 0 ? DecalSet.EMPTY : FLAGS.get(key).decals(name);
        List<Decal> preview = PREVIEWS.get(key);
        List<Decal> pinchPreview = PINCH_PREVIEWS.get(key);
        long now = System.currentTimeMillis();
        List<Decal> fading = collectFadingMarks(key, name, now);
        List<Decal> fills = com.shiroha.mmdskin.api.SurfaceDecalGaps.fills(entity, model, name);
        if (preview == null && pinchPreview == null && fading.isEmpty() && fills.isEmpty()) return base;
        // Fading marks decay continuously, so bypass the static PreviewSet cache while any are active.
        if (fading.isEmpty()) {
            CanvasKey canvasKey = new CanvasKey(key, name);
            PreviewSet cached = PREVIEW_SETS.get(canvasKey);
            if (cached != null && cached.base == base && cached.preview == preview
                    && cached.pinchPreview == pinchPreview && cached.fills == fills) return cached.combined;
            var all = new java.util.ArrayList<Decal>(base.all());
            if (pinchPreview != null) for (Decal decal : pinchPreview) if (matches(name, decal.material())) all.add(decal);
            if (preview != null) for (Decal decal : preview) if (matches(name, decal.material())) all.add(decal);
            if (!fills.isEmpty()) {
                int at = 0;
                while (at < all.size() && !all.get(at).fillsGaps()) at++;
                all.addAll(at == all.size() ? 0 : at, fills);
            }
            DecalSet combined = all.size() == base.all().size() ? base : DecalSet.of(all);
            PREVIEW_SETS.put(canvasKey, new PreviewSet(base, preview, pinchPreview, fills, combined));
            return combined;
        }
        var all = new java.util.ArrayList<Decal>(base.all());
        all.addAll(fading);
        if (pinchPreview != null) for (Decal decal : pinchPreview) if (matches(name, decal.material())) all.add(decal);
        if (preview != null) for (Decal decal : preview) if (matches(name, decal.material())) all.add(decal);
        if (!fills.isEmpty()) {
            int at = 0;
            while (at < all.size() && !all.get(at).fillsGaps()) at++;
            all.addAll(at == all.size() ? 0 : at, fills);
        }
        return all.size() == base.all().size() ? base : DecalSet.of(all);
    }

    /** Every synced decal of an entity's model in snapshot order, the same list until its snapshot changes. */
    public static synchronized List<Decal> syncedDecals(UUID entity, String model) {
        if (entity == null || model == null) return List.of();
        ModelKey key = new ModelKey(entity, model);
        CompoundTag snapshot = SNAPSHOTS.get(key);
        if (snapshot == null) return List.of();
        snapshotFlags(key, snapshot, "*");
        MaterialFlags flags = FLAGS.get(key);
        return flags == null ? List.of() : flags.decals();
    }

    /** The client-local preview decals of an entity's model, the same list until they are replaced. */
    public static synchronized List<Decal> previewDecals(UUID entity, String model) {
        if (entity == null || model == null) return List.of();
        return PREVIEWS.getOrDefault(new ModelKey(entity, model), List.of());
    }

    /** Packs one preset decal: center xyz + style and seed, inverse radii + jaggedness, colour + opacity. */
    static void packDecal(Decal d, float[] center, float[] shape, float[] color, int i) {
        int seed = Math.floorMod(d.seed(), 1 << 19);
        center[i * 4] = (float) d.x(); center[i * 4 + 1] = (float) d.y(); center[i * 4 + 2] = (float) d.z();
        center[i * 4 + 3] = d.style() + 16f * seed;
        shape[i * 4] = 1f / (float) d.rx(); shape[i * 4 + 1] = 1f / (float) d.ry(); shape[i * 4 + 2] = 1f / (float) d.rz();
        shape[i * 4 + 3] = (float) d.jagged();
        int rgb = d.rgb();
        color[i * 4] = ((rgb >> 16) & 255) / 255f; color[i * 4 + 1] = ((rgb >> 8) & 255) / 255f; color[i * 4 + 2] = (rgb & 255) / 255f;
        color[i * 4 + 3] = (float) d.opacity();
    }

    /**
     * Materials whose UV regions both body halves share (mirrored halves), from rest positions (x, y, z per vertex),
     * UVs (u, v per vertex) and triangle indices. A UV cell is marked by the side (rest x beyond +-0.08) of each
     * triangle touching it at a vertex or its centroid; a material is shared when enough cells carry both sides.
     */
    public static Set<String> sharedUvMaterials(float[] rest, float[] uv, int[] indices, List<SubMeshSpan> spans,
                                                ModelMaterial[] materials) {
        final int n = 128;
        Map<String, byte[]> cells = new HashMap<>();
        int vertices = Math.min(rest.length / 3, uv.length / 2);
        for (SubMeshSpan span : spans) {
            int m = span.materialIndex();
            if (m < 0 || m >= materials.length || materials[m] == null || materials[m].name == null) continue;
            byte[] grid = cells.computeIfAbsent(materials[m].name, ignored -> new byte[n * n]);
            int end = Math.min(indices.length, span.beginIndex() + span.indexCount());
            for (int t = span.beginIndex(); t + 2 < end; t += 3) {
                int a = indices[t], b = indices[t + 1], c = indices[t + 2];
                if (a < 0 || b < 0 || c < 0 || a >= vertices || b >= vertices || c >= vertices) continue;
                float x = (rest[a * 3] + rest[b * 3] + rest[c * 3]) / 3f;
                int bit = x > 0.08f ? 2 : x < -0.08f ? 1 : 0;
                if (bit == 0) continue;
                mark(grid, n, uv[a * 2], uv[a * 2 + 1], bit);
                mark(grid, n, uv[b * 2], uv[b * 2 + 1], bit);
                mark(grid, n, uv[c * 2], uv[c * 2 + 1], bit);
                mark(grid, n, (uv[a * 2] + uv[b * 2] + uv[c * 2]) / 3f, (uv[a * 2 + 1] + uv[b * 2 + 1] + uv[c * 2 + 1]) / 3f, bit);
            }
        }
        java.util.HashSet<String> shared = new java.util.HashSet<>();
        cells.forEach((name, grid) -> {
            int marked = 0, both = 0;
            for (byte cell : grid) { if (cell != 0) marked++; if (cell == 3) both++; }
            if (both >= Math.max(4, marked * 0.02)) shared.add(name);
        });
        return shared;
    }

    private static void mark(byte[] grid, int n, float u, float v, int bit) {
        if (!Float.isFinite(u) || !Float.isFinite(v)) return;
        int x = Math.min(n - 1, (int) ((u - Math.floor(u)) * n)), y = Math.min(n - 1, (int) ((v - Math.floor(v)) * n));
        grid[y * n + x] |= (byte) bit;
    }

    /** Reads the model's rest positions, UVs and indices once and records which materials need no split layout. */
    private static void detectMirrors(String model, int restVbo, int uvVbo, int indexVbo, int indexElementSize,
                                      List<SubMeshSpan> spans, ModelMaterial[] materials) {
        if (SINGLE_LAYER.containsKey(model)) return;
        Set<String> single = Set.of();
        try {
            float[] rest = readFloats(restVbo), uv = readFloats(uvVbo);
            int[] indices = readIndices(indexVbo, indexElementSize);
            if (rest != null && uv != null && indices != null) {
                Set<String> shared = sharedUvMaterials(rest, uv, indices, spans, materials);
                java.util.HashSet<String> names = new java.util.HashSet<>();
                for (ModelMaterial mat : materials)
                    if (mat != null && mat.name != null && !mat.name.isEmpty() && !shared.contains(mat.name)) names.add(mat.name);
                single = Set.copyOf(names);
            }
        } catch (RuntimeException error) {
            single = Set.of();
        }
        SINGLE_LAYER.put(model, single);
    }

    private static float[] readFloats(int buffer) {
        if (buffer == 0) return null;
        int previous = GL33C.glGetInteger(GL33C.GL_COPY_READ_BUFFER);
        GL33C.glBindBuffer(GL33C.GL_COPY_READ_BUFFER, buffer);
        java.nio.FloatBuffer data = null;
        try {
            int bytes = GL33C.glGetBufferParameteri(GL33C.GL_COPY_READ_BUFFER, GL33C.GL_BUFFER_SIZE);
            if (bytes <= 0 || bytes > 64 * 1024 * 1024) return null;
            data = MemoryUtil.memAllocFloat(bytes / 4);
            GL33C.glGetBufferSubData(GL33C.GL_COPY_READ_BUFFER, 0, data);
            float[] out = new float[bytes / 4];
            data.get(0, out);
            return out;
        } finally {
            if (data != null) MemoryUtil.memFree(data);
            GL33C.glBindBuffer(GL33C.GL_COPY_READ_BUFFER, previous);
        }
    }

    private static int[] readIndices(int buffer, int size) {
        if (buffer == 0 || (size != 1 && size != 2 && size != 4)) return null;
        int previous = GL33C.glGetInteger(GL33C.GL_COPY_READ_BUFFER);
        GL33C.glBindBuffer(GL33C.GL_COPY_READ_BUFFER, buffer);
        java.nio.ByteBuffer data = null;
        try {
            int bytes = GL33C.glGetBufferParameteri(GL33C.GL_COPY_READ_BUFFER, GL33C.GL_BUFFER_SIZE);
            if (bytes <= 0 || bytes > 64 * 1024 * 1024) return null;
            data = MemoryUtil.memAlloc(bytes);
            GL33C.glGetBufferSubData(GL33C.GL_COPY_READ_BUFFER, 0, data);
            int[] out = new int[bytes / size];
            for (int i = 0; i < out.length; i++) out[i] = switch (size) {
                case 1 -> Byte.toUnsignedInt(data.get(i));
                case 2 -> Short.toUnsignedInt(data.getShort(i * 2));
                default -> data.getInt(i * 4);
            };
            return out;
        } finally {
            if (data != null) MemoryUtil.memFree(data);
            GL33C.glBindBuffer(GL33C.GL_COPY_READ_BUFFER, previous);
        }
    }

    /** Records which materials of a model are facial features or hair. Called on every flush, before allocation. */
    public static synchronized void useMaterials(String model, ModelMaterial[] materials) {
        if (model == null || materials == null || FACIAL.containsKey(model)) return;
        java.util.HashSet<String> facial = new java.util.HashSet<>();
        for (ModelMaterial mat : materials) {
            if (mat != null && mat.name != null && !mat.name.isEmpty() && (mat.faceShading() == 2 || mat.isAlphaHair()))
                facial.add(mat.name);
        }
        FACIAL.put(model, Set.copyOf(facial));
    }

    /** Canvas edge for its content: whole-body dirt alone (no own marks, no wet film) needs only DIRT_SIZE. */
    public static int sizeFor(int flags, boolean wildcardDirtOnly, boolean ownContent) {
        return flags == 1 && wildcardDirtOnly && !ownContent ? DIRT_SIZE : SIZE;
    }

    private static int sizeFor(CanvasKey key, int flags) {
        MaterialFlags cached = FLAGS.get(key.model);
        if (cached == null) return SIZE;
        return sizeFor(flags, cached.wildcardDirtOnly(), (cached.byMaterial().getOrDefault(key.material, 0) & ~DECAL_FLAG) != 0);
    }

    public record CanvasStats(int canvases, long bytes) {}
    /** Live canvas textures and their VRAM, for the performance HUD. */
    public static synchronized CanvasStats stats() {
        int count = 0; long bytes = 0;
        for (Canvas canvas : CANVASES.values()) {
            if (canvas.texture == 0) continue;
            count++;
            bytes += (long) canvas.size * canvas.size * 4 * canvas.layers;
        }
        return new CanvasStats(count, bytes);
    }

    public static synchronized int flags(UUID entity, String model) { return flags(entity, model, "*"); }
    public static synchronized int flags(UUID entity, String model, String material) {
        ModelKey key = new ModelKey(entity, model);
        return flags(new CanvasKey(key, material == null ? "" : material), SNAPSHOTS.get(key));
    }

    private static int flags(CanvasKey key, CompoundTag snapshot) {
        Canvas canvas = CANVASES.get(key);
        return snapshotFlags(key.model, snapshot, key.material)
                | (canvas != null && canvas.hasHeat() ? 1 : 0)
                | (canvas == null ? 0 : canvas.filmFlags()) | previewFlag(key.model, key.material);
    }

    private static int previewFlag(ModelKey key, String material) {
        List<Decal> preview = PREVIEWS.get(key);
        if (preview != null) {
            for (Decal decal : preview) if (matches(material, decal.material())) return DECAL_FLAG;
        }
        List<Decal> pinchPreview = PINCH_PREVIEWS.get(key);
        if (pinchPreview != null) {
            for (Decal decal : pinchPreview) if (matches(material, decal.material())) return DECAL_FLAG;
        }
        long now = System.currentTimeMillis();
        pruneFadingMarks(key, now);
        List<FadingMarks> fading = FADING_PINCH_MARKS.get(key);
        if (fading != null) {
            for (FadingMarks group : fading) {
                if (group.factor(now) <= 0.005f) continue;
                for (Decal decal : group.marks()) if (matches(material, decal.material())) return DECAL_FLAG;
            }
        }
        return 0;
    }

    private static void pruneFadingMarks(ModelKey key, long now) {
        List<FadingMarks> list = FADING_PINCH_MARKS.get(key);
        if (list == null) return;
        list.removeIf(group -> group.factor(now) <= 0.005f);
        if (list.isEmpty()) FADING_PINCH_MARKS.remove(key);
    }

    private static List<Decal> collectFadingMarks(ModelKey key, String material, long now) {
        pruneFadingMarks(key, now);
        List<FadingMarks> list = FADING_PINCH_MARKS.get(key);
        if (list == null || list.isEmpty()) return List.of();
        var out = new java.util.ArrayList<Decal>();
        for (FadingMarks group : list) {
            float f = group.factor(now);
            if (f <= 0.005f) continue;
            for (Decal d : group.marks()) {
                if (!matches(material, d.material())) continue;
                double op = d.opacity() * f;
                if (op > 0.004) {
                    out.add(new Decal(d.material(), d.style(), d.x(), d.y(), d.z(),
                            d.rx(), d.ry(), d.rz(), d.rgb(), op, d.jagged(), d.seed(),
                            d.normal(), null, null, 0, null, null, 0, 0));
                }
            }
        }
        return out;
    }

    /** Appends post-release hyperemia marks that hold briefly then fade out smoothly over time. */
    public static synchronized void addFadingPinchMarks(UUID entity, String model, List<Decal> marks, long holdMs, long fadeMs) {
        if (entity == null || model == null || marks == null || marks.isEmpty()) return;
        ModelKey key = new ModelKey(entity, model);
        long now = System.currentTimeMillis();
        pruneFadingMarks(key, now);
        List<FadingMarks> list = FADING_PINCH_MARKS.computeIfAbsent(key, ignored -> new java.util.ArrayList<>());
        while (list.size() >= MAX_FADING_PINCH_GROUPS) list.remove(0);
        list.add(new FadingMarks(List.copyOf(marks), now, Math.max(0L, holdMs), Math.max(100L, fadeMs)));
        PREVIEW_SETS.keySet().removeIf(canvas -> canvas.model.equals(key));
    }

    /**
     * Replaces the client-local preview decals of an entity's model (null or empty clears them). They draw after the
     * synced decals with the same shaders, and are neither saved nor sent anywhere.
     */
    public static synchronized void setPreview(UUID entity, String model, List<Decal> decals) {
        if (entity == null || model == null) return;
        ModelKey key = new ModelKey(entity, model);
        if (decals == null || decals.isEmpty()) PREVIEWS.remove(key);
        else PREVIEWS.put(key, List.copyOf(decals));
        PREVIEW_SETS.keySet().removeIf(canvas -> canvas.model.equals(key));
    }

    /** Internal client-local transient pinch press decals (pale center + red outer halo); isolated from external previews. */
    public static synchronized void setPinchPreview(UUID entity, String model, List<Decal> decals) {
        if (entity == null || model == null) return;
        ModelKey key = new ModelKey(entity, model);
        if (decals == null || decals.isEmpty()) PINCH_PREVIEWS.remove(key);
        else PINCH_PREVIEWS.put(key, List.copyOf(decals));
        PREVIEW_SETS.keySet().removeIf(canvas -> canvas.model.equals(key));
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
        com.shiroha.mmdskin.api.SurfaceDecalGaps.forget(entity);
        SNAPSHOTS.keySet().removeIf(key -> key.entity.equals(entity));
        PREVIEWS.keySet().removeIf(key -> key.entity.equals(entity));
        PREVIEW_SETS.keySet().removeIf(key -> key.model.entity.equals(entity));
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
        useMaterials(model, materials);
        detectMirrors(model, restPosVbo, uv0Vbo, indexVbo, indexElementSize, subMeshes, materials);
        for (ModelMaterial mat : materials) {
            if (mat == null || mat.name == null || mat.name.isEmpty()) continue;
            CanvasKey key = new CanvasKey(modelKey, mat.name);
            // Decals need no canvas: the material shaders draw them from uniforms.
            int matFlags = flags(key, snapshot) & ~DECAL_FLAG;
            if (matFlags == 0) {
                // Release textures whose content was cleared or never shows here (facial features under body dirt).
                Canvas idle = CANVASES.get(key);
                if (idle != null && idle.texture != 0) idle.releaseTexture();
                continue;
            }
            Canvas canvas = CANVASES.computeIfAbsent(key, ignored -> new Canvas());
            canvas.flags = matFlags;
            ensureTexture(canvas, sizeFor(key, matFlags), split(model, mat.name));
        }
        for (var entry : CANVASES.entrySet()) {
            CanvasKey key = entry.getKey(); Canvas canvas = entry.getValue();
            if (!key.model.equals(modelKey) || "*".equals(key.material) || canvas.texture == 0 || canvas.flags == 0) continue;
            boolean full = canvas.groups > SurfaceCanvasStamper.PAINT;
            if (canvas.dirty) {
                // Transient films are outside the snapshot: keep them across a rebuild.
                SurfaceCanvasStamper.clearGroup(canvas.texture, SurfaceCanvasStamper.MASK);
                if (full) SurfaceCanvasStamper.clearGroup(canvas.texture, SurfaceCanvasStamper.PAINT);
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
                }
                canvas.dirty = false; canvas.decalsDirty = false; canvas.pending.clear(); canvas.clearMask = 0;
            } else {
                if (canvas.clearMask != 0) {
                    SurfaceCanvasStamper.clearChannels(canvas.texture, full ? canvas.clearMask & ~32 : canvas.clearMask & SurfaceChannels.bits(SurfaceChannels.Group.MASK));
                    canvas.clearMask = 0;
                }
                for (CompoundTag stroke : canvas.pending) SurfaceCanvasStamper.stamp(canvas.texture, key.material,
                        materials, subMeshes, restPosVbo, uv0Vbo, indexVbo, indexType, indexElementSize, stroke, false);
                canvas.pending.clear();
                canvas.decalsDirty = false;
            }
            if (!canvas.heatPending.isEmpty()) {
                for (CompoundTag pulse : canvas.heatPending) {
                    SurfaceCanvasStamper.stamp(canvas.texture, key.material,
                            materials, subMeshes, restPosVbo, uv0Vbo, indexVbo, indexType, indexElementSize, pulse, false);
                }
                canvas.heatPending.clear();
            }
            boolean hadTransient = canvas.heatActive || !canvas.films.isEmpty();
            if (canvas.heatActive && (canvas.heatTick == Long.MIN_VALUE || gameTick - canvas.heatTick >= 2)) {
                SurfaceCanvasStamper.decayHeat(canvas.texture);
                canvas.heatTick = gameTick;
                canvas.heat = new Heat(canvas.heat.x, canvas.heat.y, canvas.heat.z, canvas.heat.radius,
                        canvas.heat.strength - (2.0f / 255.0f));
                if (canvas.heat.strength <= 0) canvas.heatActive = false;
            }
            for (int i = canvas.films.size() - 1; i >= 0; i--) {
                Film film = canvas.films.get(i);
                if (film.group >= canvas.groups) continue;
                film.fade(canvas.texture, gameTick);
                for (CompoundTag stroke : film.pending) {
                    long age = stroke.contains("tick") ? Math.max(0, gameTick - stroke.getLong("tick")) : 0;
                    if (age >= film.lifetime) continue;
                    stroke.putFloat("strength", stroke.getFloat("strength") * film.remaining(age));
                    SurfaceCanvasStamper.stamp(canvas.texture, key.material, materials, subMeshes,
                            restPosVbo, uv0Vbo, indexVbo, indexType, indexElementSize, stroke, false);
                    if (!film.active()) film.lastFade = gameTick;
                    film.lastStamp = Math.max(film.lastStamp, gameTick - age);
                }
                film.pending.clear();
                if (!film.active()) canvas.films.remove(i);
            }
            // hasCanvas() will skip the next flush when the last temporary layer expires.
            if (hadTransient && !canvas.hasHeat() && canvas.films.isEmpty() && (flags(key, snapshot) & ~DECAL_FLAG) == 0) {
                canvas.releaseTexture();
                drainDeletes();
            }
        }
    }

    public static synchronized void clear() {
        disposeTextures();
        com.shiroha.mmdskin.api.SurfaceDecalGaps.clear();
        SNAPSHOTS.clear();
        FLAGS.clear();
        PREVIEWS.clear();
        PINCH_PREVIEWS.clear();
        FADING_PINCH_MARKS.clear();
        PREVIEW_SETS.clear();
        CANVASES.clear();
        FACIAL.clear();
        SINGLE_LAYER.clear();
        SurfaceCanvasUniforms.forget();
    }

    private static void removeCanvases(ModelKey key) {
        CANVASES.entrySet().removeIf(entry -> {
            if (!entry.getKey().model.equals(key)) return false;
            queueDelete(entry.getValue().texture);
            return true;
        });
    }

    private static void queueDelete(int texture) { if (texture != 0) pendingDeletes.add(texture); }
    private static void drainDeletes() {
        Integer texture;
        while ((texture = pendingDeletes.poll()) != null) { SurfaceCanvasStamper.forgetSize(texture); GL33C.glDeleteTextures(texture); }
    }

    private static int snapshotFlags(ModelKey key, CompoundTag snapshot, String material) {
        if (snapshot == null) return 0;
        MaterialFlags flags = FLAGS.get(key);
        if (flags == null) FLAGS.put(key, flags = MaterialFlags.scan(snapshot));
        Set<String> facial = FACIAL.get(key.model);
        return flags.get(material, facial != null && facial.contains(material));
    }

    /**
     * Mask (1), paint (2) and decal (4) presence per stored material; "*" entries apply to every material,
     * except that whole-body dirt alone skips facial features, which surface_canvas.glsl never dirties.
     */
    private record MaterialFlags(Map<String, Integer> byMaterial, int wildcard, boolean wildcardDirtOnly, int any,
                                 List<Decal> decals, Map<String, DecalSet> packed) {
        int get(String material, boolean facial) {
            if ("*".equals(material)) return any;
            int own = byMaterial.getOrDefault(material, 0);
            return facial && wildcardDirtOnly ? own : own | wildcard;
        }

        /** The material's own decals plus "*" ones, in snapshot order; "*" asks for all. */
        DecalSet decals(String material) {
            return packed.computeIfAbsent(material, name ->
                    DecalSet.of(decals.stream().filter(d -> matches(name, d.material())).toList()));
        }

        static MaterialFlags scan(CompoundTag snapshot) {
            Map<String, Integer> byMaterial = new HashMap<>();
            int[] shared = {0};
            boolean[] dirtOnly = {true};
            java.util.function.ObjIntConsumer<String> add = (stored, bits) -> {
                if (bits == 0) return;
                if ("*".equals(stored)) shared[0] |= bits;
                else byMaterial.merge(stored, bits, (a, b) -> a | b);
            };
            ListTag cells = snapshot.getList("cells", 10);
            for (int i = 0; i < cells.size(); i++) {
                CompoundTag cell = cells.getCompound(i);
                boolean mask = cell.getFloat("d") > 0 || cell.getFloat("b") > 0 || cell.getFloat("s") > 0;
                if ("*".equals(cell.getString("m")) && (cell.getFloat("b") > 0 || cell.getFloat("s") > 0 || cell.getFloat("p") > 0))
                    dirtOnly[0] = false;
                add.accept(cell.getString("m"), (mask ? 1 : 0) | (cell.getFloat("p") > 0 ? 2 : 0));
            }
            ListTag bands = snapshot.getList("bands", 5);
            for (int i = 0; i < bands.size(); i++) if (bands.getFloat(i) > 0) shared[0] |= 1;
            ListTag strokes = snapshot.getList("strokes", 10);
            for (int i = 0; i < strokes.size(); i++) {
                CompoundTag stroke = strokes.getCompound(i);
                int channel = stroke.getInt("c");
                if ("*".equals(stroke.getString("m")) && channel != 1) dirtOnly[0] = false;
                // An erase over several channels touches the paint layers too.
                int paintBits = SurfaceChannels.bits(SurfaceChannels.Group.PAINT);
                add.accept(stroke.getString("m"), ((channel & paintBits) != 0 ? 2 : 0) | ((channel & ~paintBits) != 0 || channel == 0 ? 1 : 0));
            }
            ListTag decals = snapshot.getList("decals", 10);
            // Decals take no layers; flag 4 marks that the material shaders draw decals for this material.
            List<Decal> parsed = new java.util.ArrayList<>();
            for (int i = 0; i < decals.size(); i++) {
                Decal decal = Decal.fromTag(decals.getCompound(i));
                if (decal == null) continue;
                if ("*".equals(decal.material())) dirtOnly[0] = false;
                add.accept(decal.material(), DECAL_FLAG);
                parsed.add(decal);
            }
            int any = shared[0];
            for (int bits : byMaterial.values()) any |= bits;
            return new MaterialFlags(Map.copyOf(byMaterial), shared[0], dirtOnly[0], any, List.copyOf(parsed), new HashMap<>());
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

    /**
     * Allocates, or grows in groups or size, before anything stamps into layers or texels the texture lacks. A change
     * of layout (split or single) reallocates too; the next flush rebuilds the content from the snapshot.
     */
    private static void ensureTexture(Canvas canvas, int size, boolean split) {
        int groups = Math.max(canvas.groups, groupsFor(canvas.flags | canvas.filmFlags()));
        if (groups == 0) return;
        int edge = Math.max(canvas.size, canvas.films.isEmpty() ? size : SIZE);
        if (canvas.texture != 0 && canvas.groups >= groups && canvas.size >= edge && canvas.split == split) return;
        int previous = canvas.texture;
        int layers = SurfaceCanvasStamper.layers(groups, split);
        canvas.texture = allocate(edge, edge, layers);
        SurfaceCanvasStamper.registerLayout(canvas.texture, edge, split);
        if (previous != 0 && canvas.split == split && canvas.size == edge && canvas.groups > SurfaceCanvasStamper.WET
                && (canvas.filmFlags() & WET_FLAG) != 0) SurfaceCanvasStamper.copyWet(previous, canvas.texture);
        queueDelete(previous);
        canvas.layers = layers;
        canvas.groups = groups;
        canvas.split = split;
        canvas.size = edge;
        canvas.dirty = true;
    }

    private static int emptyTexture() {
        if (emptyTexture == 0) emptyTexture = allocate(1, 1, SurfaceCanvasStamper.layers(SurfaceCanvasStamper.GROUPS, true));
        return emptyTexture;
    }
    private static int allocate(int width, int height, int layers) {
        int active = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        int texture = GL33C.glGenTextures();
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D_ARRAY, texture);
        // Zero-filled upload from native memory freed right away, not a GC-held direct buffer per canvas.
        java.nio.ByteBuffer zero = MemoryUtil.memCalloc(width * height * layers * 4);
        try {
            GL33C.glTexImage3D(GL33C.GL_TEXTURE_2D_ARRAY, 0, GL33C.GL_RGBA8, width, height, layers, 0,
                    GL33C.GL_RGBA, GL33C.GL_UNSIGNED_BYTE, zero);
        } finally {
            MemoryUtil.memFree(zero);
        }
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
    private static final class Film {
        final int group, lifetime, interval;
        final double decay;
        final java.util.ArrayList<CompoundTag> pending = new java.util.ArrayList<>();
        long lastStamp = Long.MIN_VALUE, lastFade;

        Film(int group) {
            this.group = group;
            boolean gel = group == SurfaceCanvasStamper.GEL;
            lifetime = gel ? 600 : 80;
            interval = gel ? 10 : 2;
            decay = gel ? .94 : .91;
        }
        boolean active() { return lastStamp != Long.MIN_VALUE; }
        float remaining(long ticks) { return (float) Math.pow(decay, (double) ticks / interval); }
        void fade(int texture, long now) {
            if (!active()) return;
            if (now - lastStamp >= lifetime) {
                SurfaceCanvasStamper.clearGroup(texture, group);
                lastStamp = Long.MIN_VALUE;
            } else if (now - lastFade >= interval) {
                SurfaceCanvasStamper.decayFilm(texture, group, remaining(now - lastFade));
                lastFade = now;
            }
        }
    }

    private static final class Canvas {
        int texture, layers, groups, size, flags, clearMask; boolean dirty = true, decalsDirty, heatActive, split = true; long heatTick;
        Heat heat; final java.util.ArrayList<CompoundTag> pending = new java.util.ArrayList<>();
        final java.util.ArrayList<CompoundTag> heatPending = new java.util.ArrayList<>();
        final java.util.ArrayList<Film> films = new java.util.ArrayList<>();
        Film film(int group) {
            for (Film film : films) if (film.group == group) return film;
            Film film = new Film(group);
            films.add(film);
            return film;
        }
        int filmFlags() {
            int flags = 0;
            for (int i = 0; i < films.size(); i++) flags |= films.get(i).group == SurfaceCanvasStamper.GEL ? GEL_FLAG : WET_FLAG;
            return flags;
        }
        boolean hasHeat() { return heatActive || !heatPending.isEmpty(); }
        void releaseTexture() {
            queueDelete(texture);
            texture = layers = groups = size = flags = 0;
            dirty = true;
        }
    }
}
