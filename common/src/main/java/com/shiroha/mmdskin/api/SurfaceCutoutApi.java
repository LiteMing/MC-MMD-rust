package com.shiroha.mmdskin.api;

import com.google.common.collect.MapMaker;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
     * {@code nx, ny, nz} is the unit surface normal at the hit and {@code thickness} the half-thickness of the
     * cut along it. Thickness 0 cuts the whole ellipsoid, as patches did before 0.9.40.
     */
    public record Patch(String model, String key, Set<String> materials, float x, float y, float z,
                        float rx, float ry, float rz, float strength, float jagged,
                        float edgeWidth, int edgeRgb, int seed, float nx, float ny, float nz, float thickness) {
        public Patch {
            materials = Set.copyOf(materials);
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
            var next = forDraw(entity).stream()
                    .filter(p -> !(p.model().equals(model) && p.key().equals(key))).toList();
            if (next.isEmpty()) PATCHES.remove(entity);
            else PATCHES.put(entity, next);
        }
    }

    public static void clearModel(Entity entity, String model) {
        if (entity == null) return;
        synchronized (PATCHES) {
            var next = forDraw(entity).stream().filter(p -> !p.model().equals(model)).toList();
            if (next.isEmpty()) PATCHES.remove(entity);
            else PATCHES.put(entity, next);
        }
    }

    public static List<Patch> forDraw(Entity entity) {
        if (entity == null) return List.of();
        synchronized (PATCHES) {
            return PATCHES.getOrDefault(entity, List.of());
        }
    }

    private static boolean validName(String name) {
        return name != null && !name.isBlank();
    }

    private static boolean validRadius(float radius) {
        return radius > 0 && Float.isFinite(radius) && Float.isFinite(1f / radius);
    }
}
