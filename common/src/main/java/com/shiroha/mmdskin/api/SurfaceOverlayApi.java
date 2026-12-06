package com.shiroha.mmdskin.api;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.entity.Entity;

/** Client-side, entity- and model-scoped color patches in undeformed PMX space.
 * Reusing a key replaces that patch. A zero fade duration keeps it until explicitly cleared.
 * Apply in ascending priority, then key order. Colors are 0xRRGGBB; grain and opacity are 0..1. */
public final class SurfaceOverlayApi {
    public static final int LIMIT = 16;
    public record Patch(String model, String key, String material, int priority, float x, float y, float z,
                        float rx, float ry, float rz, int rgb, float opacity, float grain, int seed,
                        long fadeStart, int fadeTicks) {
        public float strength(long tick) {
            if (fadeTicks == 0 || tick <= fadeStart) return opacity;
            return opacity * Math.max(0f, 1f - (tick - fadeStart) / (float) fadeTicks);
        }
    }
    private static final Map<Entity, List<Patch>> patches = new WeakHashMap<>();
    private static final Comparator<Patch> order = Comparator.comparingInt(Patch::priority).thenComparing(Patch::key);
    private SurfaceOverlayApi() {}

    public static boolean put(Entity entity, String model, String key, String material, int priority,
                              float x, float y, float z, float rx, float ry, float rz,
                              int rgb, float opacity, float grain, int seed, int holdTicks, int fadeTicks) {
        if (entity == null || !entity.level().isClientSide || entity.isRemoved() || model == null || model.isBlank()
                || key == null || key.isBlank() || material == null || material.isBlank()
                || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
                || !radius(rx) || !radius(ry) || !radius(rz) || !(opacity >= 0 && opacity <= 1)
                || !(grain >= 0 && grain <= 1) || holdTicks < 0 || fadeTicks < 0) return false;
        long now = entity.level().getGameTime();
        var patch = new Patch(model,key,material,priority,x,y,z,rx,ry,rz,rgb,opacity,grain,seed,now+holdTicks,fadeTicks);
        synchronized (patches) {
            var next = new ArrayList<>(patches.getOrDefault(entity,List.of()));
            next.removeIf(p -> p.strength(now) <= 0 || (p.key().equals(key) && p.model().equals(model)));
            if (next.size() >= LIMIT) return false;
            if (opacity > 0) next.add(patch);
            next.sort(order);
            if (next.isEmpty()) patches.remove(entity);
            else patches.put(entity,List.copyOf(next));
        }
        return true;
    }
    private static boolean radius(float r) { return r > 0 && Float.isFinite(1f/r) && Float.isFinite(r); }

    public static void clear(Entity entity, String model, String key) {
        synchronized (patches) {
            var old = patches.get(entity);
            if (old == null) return;
            var next = old.stream().filter(p -> !p.model().equals(model) || !p.key().equals(key)).toList();
            if (next.isEmpty()) patches.remove(entity);
            else patches.put(entity,next);
        }
    }

    public static List<Patch> forDraw(Entity entity) {
        synchronized (patches) { return patches.getOrDefault(entity,List.of()); }
    }
}
