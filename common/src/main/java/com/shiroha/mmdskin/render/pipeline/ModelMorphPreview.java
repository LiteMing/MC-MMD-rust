package com.shiroha.mmdskin.render.pipeline;

import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.entity.LivingEntity;

/** Client-thread requests for the next animation evaluation. */
public final class ModelMorphPreview {
    public record Frame(String[] names, float[] weights) {}

    public static final Frame EMPTY = new Frame(new String[0], new float[0]);
    private static final Map<LivingEntity, Entry> PREVIEWS = new WeakHashMap<>();

    private ModelMorphPreview() {}

    public static void set(LivingEntity entity, String name, float weight, String owner) {
        Preview preview = get(entity);
        if (preview == null) {
            PREVIEWS.remove(entity);
            preview = new Preview();
            PREVIEWS.put(entity, new Entry(new WeakReference<>(entity), preview));
        }
        preview.set(name, weight, owner);
    }

    public static boolean release(LivingEntity entity, String owner) {
        Preview preview = get(entity);
        if (preview == null || !preview.release(owner)) return false;
        if (preview.requests.isEmpty()) PREVIEWS.remove(entity);
        return true;
    }

    public static Frame frame(LivingEntity entity) {
        Preview preview = get(entity);
        return preview == null || entity.isRemoved() ? EMPTY : preview.frame();
    }

    private static Preview get(LivingEntity entity) {
        Entry entry = PREVIEWS.get(entity);
        // Minecraft entity equality uses an integer id, which can survive a client entity replacement.
        return entry != null && entry.entity().get() == entity ? entry.preview() : null;
    }

    private record Entry(WeakReference<LivingEntity> entity, Preview preview) {}
    private record Request(String name, String owner) {}

    static final class Preview {
        private final Map<Request, Float> requests = new LinkedHashMap<>();
        private Map<String, Float> resolved = Map.of();
        private Frame frame = EMPTY;

        void set(String name, float weight, String owner) {
            var request = new Request(name, owner);
            requests.remove(request);
            requests.put(request, weight);
            resolve();
        }

        boolean release(String owner) {
            if (!requests.keySet().removeIf(request -> owner.equals(request.owner()))) return false;
            resolve();
            return true;
        }

        Frame frame() { return frame; }

        private void resolve() {
            var next = new LinkedHashMap<String, Float>();
            requests.forEach((request, value) -> next.put(request.name(), value));
            if (next.equals(resolved)) return;
            resolved = next;
            if (next.isEmpty()) {
                frame = EMPTY;
                return;
            }
            String[] names = new String[next.size()];
            float[] weights = new float[next.size()];
            int index = 0;
            for (var entry : next.entrySet()) {
                names[index] = entry.getKey();
                weights[index++] = entry.getValue();
            }
            frame = new Frame(names, weights);
        }
    }
}
