package com.shiroha.mmdskin.api;

import com.google.common.collect.MapMaker;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;

/** Client-side rest-space erosion. A field holds four possible arrival times per voxel. */
public final class SurfaceErosionApi {
    private static final int MAX_FIELDS = 32;
    private static final Map<String, Field> FIELDS = new HashMap<>();
    private static final Map<Entity, Map<String, View>> VIEWS = new MapMaker().weakKeys().makeMap();

    private SurfaceErosionApi() {}

    public record Field(float x, float y, float z, float step, int width, int height, int depth, byte[] arrival) {}

    /** RGB24 palette, moving edge parameters, and the persistent outer discoloration. */
    public record Edge(int dark, int low, int high, float fringe, float width, float flow, float glow) {}

    public record View(String model, Field field, Edge edge, long start, float[] progress, float[] rates,
                       int active) {}

    public static boolean defineField(String id, float x, float y, float z, float step,
                                      int width, int height, int depth, String arrival) {
        if (!Minecraft.getInstance().isSameThread() || id == null || id.isBlank()) return false;
        if (FIELDS.containsKey(id)) return true;
        if (FIELDS.size() >= MAX_FIELDS || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
                || !Float.isFinite(step) || step < 0.025f || step > 4 || width < 2 || height < 2 || depth < 2
                || width > 128 || height > 128 || depth > 128 || height * depth > 8192
                || arrival == null || arrival.length() > 4_000_000) return false;
        try {
            byte[] values = Base64.getDecoder().decode(arrival);
            if (values.length != width * height * depth * 4) return false;
            FIELDS.put(id, new Field(x, y, z, step, width, height, depth, values));
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public static boolean set(Entity entity, String model, String fieldId, String[] materials,
                              float[] progress, float[] rates, int active, int dark, int low, int high,
                              float fringe, float width, float flow, float glow) {
        if (entity == null || !entity.level().isClientSide() || entity.isRemoved() || !Minecraft.getInstance().isSameThread()
                || model == null || model.isBlank() || materials == null || materials.length == 0 || materials.length > 16
                || progress == null || rates == null || progress.length != 4 || rates.length != 4
                || active < 0 || active > 15 || ((dark | low | high) & 0xff000000) != 0
                || !(fringe >= 0 && fringe <= 0.25f && width > 0 && width <= 0.15f && flow >= 0 && flow <= 12
                && glow >= 0 && glow <= 1)) return false;
        Field field = FIELDS.get(fieldId);
        if (field == null) return false;
        for (int i = 0; i < 4; i++) {
            if (!(progress[i] >= -1 && progress[i] <= 1 && rates[i] >= 0 && rates[i] <= 1)) return false;
        }
        for (String material : materials) if (material == null || material.isBlank()) return false;
        var view = new View(model, field, new Edge(dark, low, high, fringe, width, flow, glow),
                entity.level().getGameTime(), progress.clone(), rates.clone(), active);
        var views = VIEWS.computeIfAbsent(entity, ignored -> new HashMap<>());
        for (String material : materials) views.put(material, view);
        return true;
    }

    public static void clear(Entity entity, String model, String[] materials) {
        if (entity == null || !Minecraft.getInstance().isSameThread()) return;
        var views = VIEWS.get(entity);
        if (views == null) return;
        views.entrySet().removeIf(row -> row.getValue().model().equals(model)
                && (materials == null || java.util.Arrays.asList(materials).contains(row.getKey())));
        if (views.isEmpty()) VIEWS.remove(entity);
    }

    public static boolean has(Entity entity, String model) {
        var views = VIEWS.get(entity);
        if (views == null) return false;
        for (var view : views.values()) if (view.model().equals(model)) return true;
        return false;
    }

    public static View forDraw(Entity entity, String model, String material) {
        var views = VIEWS.get(entity);
        if (views == null) return null;
        var view = views.get(material);
        return view != null && view.model().equals(model) ? view : null;
    }
}
