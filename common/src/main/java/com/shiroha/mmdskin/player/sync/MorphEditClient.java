package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.api.BodyInteractionApi;
import com.shiroha.mmdskin.api.MorphEdit;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.expression.ModelMorphCatalog;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.model.runtime.ModelSubjectKind;
import com.shiroha.mmdskin.model.runtime.ScriptedModelStateClient;
import com.shiroha.mmdskin.render.pipeline.BodyMorphTransitionClient;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.apache.logging.log4j.LogManager;

/** Client-thread authority for manual shape keys. Each live handle belongs to one subject, even for shared assets. */
public final class MorphEditClient {
    public enum Mode { LOCAL, SERVER, READ_ONLY }
    public record Target(long handle, UUID subject, String model, Mode mode) {}
    private record Pending(long id, long deadline, Target target, Consumer<Map<String, Float>> committed) {}
    private static final Map<Long, Binding> LIVE = new HashMap<>();
    private static Supplier<Mode> connection = () -> Mode.LOCAL;
    private static Predicate<MorphEdit.Request> send = request -> false;
    private static long sequence;
    private static final long TIMEOUT_MS = 5000;

    private MorphEditClient() {}

    public static void bind(Supplier<Mode> mode, Predicate<MorphEdit.Request> sender) {
        connection = mode;
        send = sender;
        BodyInteractionApi.bindClientOnly(() -> connection.get() == Mode.LOCAL);
    }

    private static final class Binding {
        final long handle;
        final UUID subject;
        final String asset, config;
        final boolean player;
        Target target;
        Pending pending;
        long revision = -1;
        Map<String, Float> local = Map.of();

        Binding(long handle, UUID subject, String asset, boolean player, boolean self) {
            this.handle = handle;
            this.subject = subject;
            this.asset = asset;
            this.player = player;
            config = subject == null || self ? asset : asset + "__" + subject;
        }

        void refresh() {
            Mode mode = subject == null ? Mode.LOCAL : connection.get();
            String model = asset;
            if (mode != Mode.LOCAL) {
                if (player) {
                    model = PlayerModelSyncService.bodyModel(subject, asset);
                    if (model == null) { model = asset; mode = Mode.READ_ONLY; }
                } else {
                    var binding = ScriptedModelStateClient.getState(subject);
                    if (binding == null && BodyMorphTransitionClient.get(subject, asset) == null) {
                        // A client-only mob replacement or maid has no matching server binding.
                        mode = Mode.LOCAL;
                    } else if (binding != null && !asset.equals(binding.modelId())) {
                        mode = Mode.READ_ONLY;
                    }
                }
            }
            if (mode == Mode.LOCAL) model = config;
            if (target == null || target.mode() != mode || !target.model().equals(model)) {
                if (target != null) clearPreview(handle);
                target = new Target(handle, subject, model, mode);
                pending = null;
                revision = -1;
            }
            long next = ModelConfigManager.morphRevision();
            if (revision == next) return;
            Map<String, Float> values = mode == Mode.LOCAL
                    ? Map.copyOf(ModelConfigManager.getConfig(config).morphWeights) : Map.of();
            if (!local.equals(values)) {
                // Remove local overrides on a handshake, including keys absent from the first server snapshot.
                var api = NativeFunc.GetInst();
                for (var key : ModelMorphCatalog.getOrCreate(handle).entries()) {
                    float weight = values.getOrDefault(key.originalName(), 0f);
                    if (local.getOrDefault(key.originalName(), 0f) != weight)
                        api.SetModelMorphOverride(handle, key.index(), weight);
                }
                local = values;
            }
            revision = next;
        }
    }

    public static void attach(long handle, ModelRequestKey key) {
        var mc = Minecraft.getInstance();
        attach(handle, key, mc == null || mc.player == null ? null : mc.player.getUUID());
    }

    static void attach(long handle, ModelRequestKey key, UUID localPlayer) {
        if (handle == 0) return;
        UUID subject = null;
        boolean player = key.subjectKind() == ModelSubjectKind.PLAYER;
        if (player || key.subjectKind() == ModelSubjectKind.MOB || key.subjectKind() == ModelSubjectKind.MAID) {
            try { subject = UUID.fromString(key.subjectId()); }
            catch (IllegalArgumentException ignored) { /* Standalone preview */ }
        }
        boolean self = player && localPlayer != null && localPlayer.equals(subject);
        var live = new Binding(handle, subject, key.modelName(), player, self);
        LIVE.put(handle, live);
        live.refresh();
    }

    public static void detach(long handle) {
        BodyPreviewClient.detach(handle);
        LIVE.remove(handle);
    }

    public static Target target(long handle) {
        var live = LIVE.get(handle);
        if (live == null) return null;
        live.refresh();
        return live.target;
    }

    public static boolean current(Target target) { return target != null && target == target(target.handle()); }

    public static boolean local(long handle) {
        // Discovery checks hundreds of markers per frame. The draw pass refreshes each binding once.
        var live = LIVE.get(handle);
        return live != null && live.target != null && live.target.mode() == Mode.LOCAL;
    }

    public static boolean busy(Target target) {
        return !current(target) || LIVE.get(target.handle()).pending != null;
    }

    public static Map<String, Float> weights(Target target) {
        if (!current(target)) return Map.of();
        if (target.mode() == Mode.LOCAL) return LIVE.get(target.handle()).local;
        var snapshot = BodyMorphTransitionClient.get(target.subject(), target.model());
        return snapshot == null ? Map.of() : snapshot.weights();
    }

    /** Check only keys touched by this operation. Other players can still edit unrelated keys. */
    public static boolean stale(Target target, Map<String, Float> expected) {
        var values = weights(target);
        if (current(target) && expected.entrySet().stream()
                .allMatch(e -> values.getOrDefault(e.getKey(), 0f).equals(e.getValue()))) return false;
        message("stale");
        return true;
    }

    public static List<String> inputs(long handle, int index) {
        var api = NativeFunc.GetInst();
        int[] indices = api.GetMorphInputDependencies(handle, index);
        if (indices == null) return List.of();
        var names = new LinkedHashSet<String>();
        for (int dependency : indices) {
            String name = api.GetMorphName(handle, dependency);
            if (name != null && !name.isBlank()) names.add(name);
        }
        return List.copyOf(names);
    }

    public static void preview(Target target, int index, float value) {
        if (!busy(target) && target.mode() != Mode.READ_ONLY)
            NativeFunc.GetInst().SetModelMorphDragPreview(target.handle(), index, value);
    }

    public static void clearPreview(long handle) {
        if (LIVE.containsKey(handle)) NativeFunc.GetInst().SetModelMorphDragPreview(handle, -1, 0);
    }

    /** Only durable values are returned to the history. Rejection, a lost connection or a failed save never branch it. */
    public static void submit(Target target, Map<String, Float> before, Map<String, Float> updates,
                              MorphEdit.Surface surface, Consumer<Map<String, Float>> committed) {
        if (stale(target, before)) return;
        if (busy(target)) { message("pending"); return; }
        if (target.mode() == Mode.READ_ONLY) { message("unsupported"); return; }
        var changed = new HashMap<String, Float>();
        for (var entry : updates.entrySet()) {
            String key = entry.getKey();
            float value = entry.getValue(), old = before.getOrDefault(key, 0f);
            if (!before.containsKey(key) || !Float.isFinite(value) || value < 0 || value > 1) {
                message("rejected");
                return;
            }
            if (old != value) changed.put(key, value);
        }
        if (changed.isEmpty()) return;
        if (target.mode() == Mode.LOCAL) {
            try {
                ModelConfigManager.saveMorphWeights(target.model(), changed);
                committed.accept(weights(target));
            } catch (IOException error) {
                LogManager.getLogger().warn("Could not save shape keys", error);
                message("save_failed");
            }
            return;
        }
        var changes = new ArrayList<MorphEdit.Change>();
        for (var key : ModelMorphCatalog.getOrCreate(target.handle()).entries()) {
            Float value = changed.remove(key.originalName());
            if (value == null) continue;
            var deps = inputs(target.handle(), key.index()).stream().filter(name -> !name.equals(key.originalName())).toList();
            changes.add(new MorphEdit.Change(key.originalName(), before.getOrDefault(key.originalName(), 0f), value, deps));
        }
        var request = new MorphEdit.Request(++sequence, target.subject(), target.model(), changes, surface);
        if (!changed.isEmpty() || !request.valid()) { message("rejected"); return; }
        if (!request.fitsPacket()) { message("too_large"); return; }
        var live = LIVE.get(target.handle());
        live.pending = new Pending(request.id(), Util.getMillis() + TIMEOUT_MS, target, committed);
        try {
            if (send.test(request)) return;
        } catch (RuntimeException error) {
            LogManager.getLogger().warn("Could not send shape keys", error);
        }
        live.pending = null;
        message("save_failed");
    }

    public static void receive(MorphEdit.Reply reply) {
        for (var live : LIVE.values()) {
            Pending pending = live.pending;
            if (pending == null || pending.id() != reply.id()) continue;
            live.pending = null;
            var target = pending.target();
            if (!current(target)) return;
            var state = reply.state();
            if (state == null || !target.subject().equals(state.entity()) || !target.model().equals(state.model())) {
                message("rejected");
                return;
            }
            BodyMorphTransitionClient.receive(state);
            if (reply.accepted()) pending.committed().accept(state.weights());
            else message("rejected");
            return;
        }
    }

    static void tick() { tick(Util.getMillis()); }

    static void tick(long now) {
        for (var live : LIVE.values()) {
            if (live.pending != null && live.pending.deadline() <= now) {
                live.pending = null;
                message("timeout");
            }
        }
    }

    public static void clear(UUID entity) {
        BodyPreviewClient.clear(entity);
        for (var live : LIVE.values()) if (entity == null || entity.equals(live.subject)) {
            live.pending = null;
            live.target = null;
            live.revision = -1;
            clearPreview(live.handle);
        }
    }

    private static void message(String key) {
        var mc = Minecraft.getInstance();
        if (mc != null && mc.gui != null) mc.gui.setOverlayMessage(
                Component.translatable("gui.mmdskin.model_morph." + key), false);
    }
}
