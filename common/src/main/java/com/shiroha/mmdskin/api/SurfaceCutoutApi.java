package com.shiroha.mmdskin.api;

import com.google.common.collect.MapMaker;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleSupplier;
import net.minecraft.world.entity.Entity;

/**
 * Client-side cutouts in the same undeformed model space as rest space. Every pass (Toon, outline, Iris material and
 * shadow, mending guide) draws them through a rest-space index grid, so the count does not affect fragment cost.
 * A shader pack that cannot compile the grid keeps a uniform loop over the first 24 per material.
 */
public final class SurfaceCutoutApi {
    /** Guard against runaway callers only; it is not a rendering budget. */
    public static final int LIMIT = 4096;
    private static final Map<Entity, List<Patch>> PATCHES = new MapMaker().weakKeys().makeMap();

    private SurfaceCutoutApi() {}

    /**
     * Time-driven growth and edge glow, evaluated by the shaders so the patch list (and its index grid) stays the same
     * while it plays. Radii scale from {@code growFrom} to 1 over {@code growTicks} from {@code start} (ease-out).
     * The edge band glows between the two packed RGB24 colours with a flowing noise while growing and fades over
     * {@code coolTicks} after; {@code glow} scales the emission (0 = colour only, no glow).
     * Times are client game ticks including the partial tick.
     */
    public record Animation(double start, float growTicks, float growFrom, float coolTicks, int glowLow, int glowHigh, float glow) {
        public float scaleAt(double now) {
            if (!(growTicks > 0)) return 1;
            double t = Math.max(0, Math.min(1, (now - start) / growTicks));
            double ease = 1 - (1 - t) * (1 - t);
            return (float) (growFrom + (1 - growFrom) * ease);
        }
        public float heatAt(double now) {
            double age = now - start;
            if (age < 0) return 1;
            if (age < growTicks) return 1;
            return coolTicks > 0 ? (float) Math.max(0, 1 - (age - growTicks) / coolTicks) : 0;
        }
        public boolean finishedAt(double now) { return now - start >= growTicks + Math.max(0, coolTicks); }
    }

    private static DoubleSupplier clock = SurfaceCutoutApi::clientTicks;
    private static double timeBase = Double.NaN;

    /** Client game time plus the partial tick; 0 without a client level. */
    private static double clientTicks() {
        try {
            var mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.level == null) return 0;
            return mc.level.getGameTime() + mc.getFrameTime();
        } catch (RuntimeException | LinkageError serverSide) {
            return 0;
        }
    }

    /** Replaces the animation clock, for tests and embedding; null restores the client clock. */
    public static synchronized void setClock(DoubleSupplier ticks) {
        clock = ticks == null ? SurfaceCutoutApi::clientTicks : ticks;
        timeBase = Double.NaN;
    }

    public static synchronized double now() { return clock.getAsDouble(); }

    /**
     * Origin of the float time the shaders see: animation starts are uploaded relative to it so floats keep tick
     * precision. Moves (and the caller must rebuild uploads) when the clock leaves +-4M ticks of it.
     */
    public static synchronized double timeBase() {
        double now = now();
        if (Double.isNaN(timeBase) || Math.abs(now - timeBase) > 4_000_000) timeBase = Math.floor(now);
        return timeBase;
    }

    /**
     * Starts growth and glow on an existing patch, from now. Returns false when no patch has this model and key.
     * Calling it again restarts the animation; {@link #putMaterials} replaces the patch and drops it.
     */
    public static boolean animate(Entity entity, String model, String key, float growFrom, float growTicks,
                                  float coolTicks, int glowLow, int glowHigh, float glow) {
        if (entity == null || !validName(model) || !validName(key)
                || !(growFrom > 0 && growFrom <= 1) || !(growTicks >= 0 && growTicks <= 1200)
                || !(coolTicks >= 0 && coolTicks <= 1200) || !(glow >= 0 && glow <= 4)
                || (glowLow & 0xff000000) != 0 || (glowHigh & 0xff000000) != 0) return false;
        var animation = new Animation(now(), growTicks, growFrom, coolTicks, glowLow, glowHigh, glow);
        synchronized (PATCHES) {
            var current = PATCHES.get(entity);
            if (current == null) return false;
            var next = new ArrayList<Patch>(current.size());
            boolean found = false;
            for (var p : current) {
                if (p.model().equals(model) && p.key().equals(key)) { next.add(p.animated(animation)); found = true; }
                else next.add(p);
            }
            if (found) PATCHES.put(entity, List.copyOf(next));
            return found;
        }
    }

    /**
     * {@code nx, ny, nz} is the unit surface normal at the hit and {@code thickness} the half-thickness of the
     * cut along it. Thickness 0 cuts the whole ellipsoid, as patches did before 0.9.40.
     */
    public record Patch(String model, String key, Set<String> materials, float x, float y, float z,
                        float rx, float ry, float rz, float strength, float jagged,
                        float edgeWidth, int edgeRgb, int seed, float nx, float ny, float nz, float thickness,
                        Animation animation) {
        public Patch {
            materials = Set.copyOf(materials);
        }

        public Patch(String model, String key, Set<String> materials, float x, float y, float z,
                     float rx, float ry, float rz, float strength, float jagged, float edgeWidth, int edgeRgb, int seed,
                     float nx, float ny, float nz, float thickness) {
            this(model, key, materials, x, y, z, rx, ry, rz, strength, jagged, edgeWidth, edgeRgb, seed, nx, ny, nz, thickness, null);
        }

        /** A copy with this animation; for tests and callers that build patch lists themselves. */
        public Patch animatedForTest(Animation next) { return animated(next); }

        Patch animated(Animation next) {
            return new Patch(model, key, materials, x, y, z, rx, ry, rz, strength, jagged, edgeWidth, edgeRgb, seed,
                    nx, ny, nz, thickness, next);
        }

        public Patch(String model, String key, Set<String> materials, float x, float y, float z,
                     float rx, float ry, float rz, float strength, float jagged, float edgeWidth, int edgeRgb, int seed) {
            this(model, key, materials, x, y, z, rx, ry, rz, strength, jagged, edgeWidth, edgeRgb, seed, 0, 0, 0, 0);
        }

        /** Distance from {@code (px, py, pz)} to the cut plane, or 0 for a patch without a plane. */
        public float planeDistance(float px, float py, float pz) {
            return thickness > 0 ? Math.abs((px - x) * nx + (py - y) * ny + (pz - z) * nz) : 0;
        }

        public boolean matches(String model, String material) {
            return this.model.equals(model) && material != null && materials.contains(material);
        }
    }

    public static boolean put(Entity entity, String model, String key, String material,
                              float x, float y, float z, float rx, float ry, float rz,
                              float strength, float jagged, float edgeWidth, int edgeRgb, int seed) {
        return putMaterials(entity, model, key, new String[]{material}, x, y, z, rx, ry, rz,
                strength, jagged, edgeWidth, edgeRgb, seed);
    }

    /** Replaces the patch for this model and key. Zero strength clears it. Names match exactly. */
    public static boolean putMaterials(Entity entity, String model, String key, String[] materials,
                                       float x, float y, float z, float rx, float ry, float rz,
                                       float strength, float jagged, float edgeWidth, int edgeRgb, int seed) {
        return putMaterials(entity, model, key, materials, x, y, z, rx, ry, rz, strength, jagged, edgeWidth, edgeRgb, seed,
                0, 0, 0, 0);
    }

    /**
     * As {@link #putMaterials(Entity, String, String, String[], float, float, float, float, float, float, float,
     * float, float, int, int)}, cutting only within {@code thickness} of the surface plane through the center
     * with normal {@code (nx, ny, nz)}. Thickness 0 or a zero normal cuts the whole ellipsoid.
     */
    public static boolean putMaterials(Entity entity, String model, String key, String[] materials,
                                       float x, float y, float z, float rx, float ry, float rz,
                                       float strength, float jagged, float edgeWidth, int edgeRgb, int seed,
                                       float nx, float ny, float nz, float thickness) {
        float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (!(thickness >= 0 && thickness <= 8) || !Float.isFinite(length)) return false;
        if (thickness == 0 || length < 1e-4f) { nx = ny = nz = thickness = 0; }
        else { nx /= length; ny /= length; nz /= length; }
        if (entity == null || !entity.level().isClientSide() || entity.isRemoved()
                || !validName(model) || !validName(key) || materials == null || materials.length == 0
                || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
                || !validRadius(rx) || !validRadius(ry) || !validRadius(rz)
                || !(strength >= 0 && strength <= 1) || !(jagged >= 0 && jagged <= 1)
                || !(edgeWidth >= 0 && edgeWidth <= 0.5f) || (edgeRgb & 0xff000000) != 0) return false;

        var names = new LinkedHashSet<String>();
        for (String material : materials) {
            if (!validName(material)) return false;
            names.add(material);
        }
        var patch = new Patch(model, key, names, x, y, z, rx, ry, rz, strength, jagged, edgeWidth, edgeRgb, seed,
                nx, ny, nz, thickness);
        synchronized (PATCHES) {
            var next = new ArrayList<>(PATCHES.getOrDefault(entity, List.of()));
            next.removeIf(p -> p.model().equals(model) && p.key().equals(key));
            if (strength > 0) {
                if (next.size() >= LIMIT) return false;
                next.add(patch);
            }
            if (next.isEmpty()) PATCHES.remove(entity);
            else PATCHES.put(entity, List.copyOf(next));
            return true;
        }
    }

    public static void clear(Entity entity, String model, String key) {
        if (entity == null) return;
        synchronized (PATCHES) {
            var next = PATCHES.getOrDefault(entity, List.of()).stream()
                    .filter(p -> !(p.model().equals(model) && p.key().equals(key))).toList();
            if (next.isEmpty()) PATCHES.remove(entity);
            else PATCHES.put(entity, next);
        }
    }

    public static void clearModel(Entity entity, String model) {
        if (entity == null) return;
        synchronized (PATCHES) {
            var next = PATCHES.getOrDefault(entity, List.of()).stream().filter(p -> !p.model().equals(model)).toList();
            if (next.isEmpty()) PATCHES.remove(entity);
            else PATCHES.put(entity, next);
        }
    }

    /**
     * Declares one piece of fabric of {@code model}: the materials that form it and rest-space points (x, y, z, ...)
     * where it hangs. Visible cloth of these materials that the entity's patches sever from every anchor is cut away
     * too, at mesh precision, by derived patches that {@link #forDraw} adds (see {@link SurfaceCutoutIslands}).
     * Without anchors, each intact piece of the mesh keeps its largest visible bit. The same material set again
     * replaces the declaration. Client side; returns false for invalid input.
     */
    public static boolean setCloth(String model, String[] materials, float[] anchors) {
        return SurfaceCutoutIslands.setCloth(model, materials, anchors);
    }

    /** Removes every cloth declared for {@code model}; its severed bits are then drawn as before. */
    public static void clearCloths(String model) {
        SurfaceCutoutIslands.clearCloths(model);
    }

    /** The caller's own patches, without derived ones. */
    public static List<Patch> patches(Entity entity) {
        if (entity == null) return List.of();
        synchronized (PATCHES) {
            return PATCHES.getOrDefault(entity, List.of());
        }
    }

    /** What every pass draws: the entity's patches plus those cutting away cloth they severed (declared cloths). */
    public static List<Patch> forDraw(Entity entity) {
        return SurfaceCutoutIslands.withIslands(entity, patches(entity));
    }

    private static boolean validName(String name) {
        return name != null && !name.isBlank();
    }

    private static boolean validRadius(float radius) {
        return radius > 0 && Float.isFinite(radius) && Float.isFinite(1f / radius);
    }
}
