package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.ui.selector.BodyInteractionScreen;
import com.shiroha.mmdskin.api.BodyPreview;
import com.shiroha.mmdskin.api.BodyPreview.Frame;
import com.shiroha.mmdskin.api.BodyPreview.Start;
import com.shiroha.mmdskin.api.BodyPreview.Update;
import com.shiroha.mmdskin.api.MorphEdit;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.ui.selector.TouchMacroManager;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;

/** One local pointer and one independently expiring stream per remote operator. */
public final class BodyPreviewClient {
    private static final Map<UUID, Remote> remote = new HashMap<>();
    private static Predicate<BodyPreview.Request> send = request -> false;
    private static Outgoing local;
    private static long serial;
    private static long lastRevision;
    private static int ticks;

    private BodyPreviewClient() {}

    public static void bind(Predicate<BodyPreview.Request> sender) { send = sender; }

    private static final class Outgoing {
        final long id = ++serial;
        final long handle;
        final Start start;
        Frame frame;
        Frame sent;
        int sequence;
        int lastSend;
        boolean acknowledged;
        boolean stopped;

        Outgoing(long handle, Start start, Frame frame) {
            this.handle = handle;
            this.start = start;
            this.frame = frame;
        }

        boolean matches(long modelHandle, ModelEntityTarget target) {
            return handle == modelHandle && start.entityId() == target.entityId()
                    && start.target().equals(target.uuid()) && start.model().equals(target.modelName());
        }

        void flush() {
            if (stopped) return;
            int age = ticks - lastSend;
            if (sent != null && (age < 2 || age < 8 && frame.equals(sent))) return;
            var request = new BodyPreview.Request(id, sequence, sent == null ? start : null, frame);
            if (!request.valid() || !send.test(request)) {
                stopped = true;
                return;
            }
            lastSend = ticks;
            sequence++;
            sent = frame;
        }
    }

    public static void morph(MorphEditClient.Target target, ModelEntityTarget entity, MorphEdit.Surface surface,
                             int index, String name, float before, float value) {
        if (entity == null || target.mode() != MorphEditClient.Mode.SERVER || surface == null) return;
        var frame = new BodyPreview.Weight(value);
        if (local != null && local.matches(target.handle(), entity) && local.start.key() != null
                && local.start.key().name().equals(name)) {
            local.frame = frame;
            return;
        }
        end();
        if (before == value) return;
        var inputs = MorphEditClient.inputs(target.handle(), index).stream().filter(input -> !name.equals(input)).toList();
        var key = new MorphEdit.Change(name, before, value, inputs);
        var start = new Start(target.subject(), entity.entityId(), target.model(), key, surface);
        local = new Outgoing(target.handle(), start, frame);
        local.flush();
    }

    public static void physical(long handle, ModelEntityTarget target, Frame frame) {
        if (target == null) return;
        if (local != null && local.matches(handle, target) && local.frame.getClass() == frame.getClass()) {
            local.frame = frame;
            return;
        }
        end();
        var binding = MorphEditClient.target(handle);
        if (binding == null || binding.mode() != MorphEditClient.Mode.SERVER
                || !target.uuid().equals(binding.subject()) || !target.modelName().equals(binding.model())) return;
        // Flush on the next client tick, after the existing contact begin has gone out.
        local = new Outgoing(handle, new Start(target.uuid(), target.entityId(), target.modelName(), null, null), frame);
    }

    public static void end() {
        var previous = local;
        local = null;
        if (previous != null && previous.sent != null && !previous.stopped) {
            send.test(new BodyPreview.Request(previous.id, previous.sequence, null, null));
        }
    }

    private static final class Remote {
        final BodyPreviewPlayback playback = new BodyPreviewPlayback();
        Update latest;
        Frame previous;
        long changedAt;
        int received;

        void accept(Update update, long now) {
            if (latest == null || !latest.frame().equals(update.frame())) {
                previous = latest == null ? update.frame() : sample(now);
                if (latest == null && update.frame() instanceof BodyPreview.Weight) {
                    previous = new BodyPreview.Weight(update.before());
                }
                changedAt = now;
            }
            latest = update;
            received = ticks;
        }

        Frame sample(long now) {
            return BodyPreviewPlayback.interpolate(previous, latest.frame(), (now - changedAt) / 100f);
        }
    }

    public static void receive(Update update) {
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        if (update.actor().equals(mc.player.getUUID())) {
            if (local == null || local.id != update.id()) return;
            if (update.frame() != null) {
                local.acknowledged = true;
                return;
            }
            local.stopped = true;
            // Rule keys can remain local until release. Pulls have their own decision and may switch to arm IK.
            boolean revoked = local.acknowledged && !(local.frame instanceof BodyPreview.Grab);
            if ((update.conflict() || revoked) && mc.screen instanceof BodyInteractionScreen screen) {
                screen.cancelRemoteGesture(update.conflict());
            }
            return;
        }
        accept(update, Util.getMillis());
    }

    static void accept(Update update, long now) {
        // Both loaders deliver this channel on a single ordered connection, including tracking replays.
        if (update.revision() <= lastRevision || update.frame() != null && !update.frame().valid()) return;
        lastRevision = update.revision();
        var stream = remote.get(update.actor());
        if (stream != null && (stream.latest.id() != update.id() || update.frame() == null)) {
            stream.playback.release();
            remote.remove(update.actor());
        }
        if (update.frame() != null) remote.computeIfAbsent(update.actor(), ignored -> new Remote()).accept(update, now);
    }

    static void tick() {
        ticks++;
        if (local != null) local.flush();
        remote.values().removeIf(stream -> {
            if (ticks - stream.received <= 20) return false;
            stream.playback.release();
            return true;
        });
    }

    /** Called before a local pointer or macro takes over a singleton native effect. */
    public static void yieldPhysical(UUID target) {
        for (var stream : remote.values()) {
            if (stream.latest.target().equals(target) && !(stream.latest.frame() instanceof BodyPreview.Grab)) {
                stream.playback.release();
            }
        }
    }

    /** Overlay only the selected key, even when its temporary value is zero. */
    public static Map<String, Float> render(LivingEntity entity, long handle, String model, Map<String, Float> weights) {
        if (remote.isEmpty()) return Map.of();
        long now = Util.getMillis();
        Map<String, Float> overlay = null;
        for (var stream : remote.values()) {
            var update = stream.latest;
            if (!update.target().equals(entity.getUUID())) continue;
            if (entity.getId() != update.entityId() || !update.model().equals(model) || entity.isRemoved()) {
                stream.playback.release();
                continue;
            }
            var frame = stream.sample(now);
            if (frame instanceof BodyPreview.Weight weight) {
                if (weights.getOrDefault(update.key(), 0f) != update.before()) continue;
                if (overlay == null) overlay = new HashMap<>();
                overlay.put(update.key(), weight.value());
            } else if (frame instanceof BodyPreview.Grab || !singletonOccupied(handle, update.target(), frame)) {
                stream.playback.apply(handle, frame);
            } else {
                stream.playback.release();
            }
        }
        return overlay == null ? Map.of() : overlay;
    }

    private static boolean singletonOccupied(long handle, UUID target, Frame frame) {
        return local != null && local.handle == handle && local.frame.getClass() == frame.getClass()
                || TouchMacroManager.isPlaying(null, target);
    }

    static void detach(long handle) {
        if (local != null && local.handle == handle) end();
        for (var stream : remote.values()) stream.playback.detach(handle);
    }

    static void clear(UUID target) {
        if (target == null) {
            local = null;
            lastRevision = 0;
        } else if (local != null && local.start.target().equals(target)) end();
        remote.values().removeIf(stream -> {
            if (target != null && !stream.latest.target().equals(target)) return false;
            stream.playback.release();
            return true;
        });
    }
}
