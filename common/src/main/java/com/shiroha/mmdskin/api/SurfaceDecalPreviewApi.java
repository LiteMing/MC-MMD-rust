package com.shiroha.mmdskin.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.shiroha.mmdskin.render.shader.SurfaceCanvasClient;
import com.shiroha.mmdskin.surface.Decal;
import java.util.ArrayList;
import net.minecraft.world.entity.Entity;

/**
 * Client-local decals for previews, e.g. a tool showing what it will draw before the server confirms: same format
 * and shaders as {@link SurfaceCanvasApi#setDecalsJson}, drawn after the entity's synced decals, never saved or sent.
 */
public final class SurfaceDecalPreviewApi {
    /** Previews are for a handful of marks under the cursor, not a second decal store. */
    public static final int LIMIT = 64;

    private SurfaceDecalPreviewApi() {}

    /**
     * Replaces the preview decals of this entity's model with the JSON array (invalid entries skipped, at most
     * {@link #LIMIT}). Returns how many were kept; text that is not a JSON array changes nothing and returns -1.
     */
    public static int set(Entity entity, String model, String decalsJson) {
        if (entity == null || !entity.level().isClientSide() || model == null || model.isBlank() || decalsJson == null) return -1;
        JsonArray array;
        try { array = JsonParser.parseString(decalsJson).getAsJsonArray(); }
        catch (RuntimeException invalid) { return -1; }
        var decals = new ArrayList<Decal>();
        for (JsonElement element : array) {
            if (decals.size() >= LIMIT) break;
            Decal decal = SurfaceCanvasApi.decalFromJson(element);
            if (decal != null) decals.add(decal);
        }
        SurfaceCanvasClient.setPreview(entity.getUUID(), model, decals);
        return decals.size();
    }

    public static void clear(Entity entity, String model) {
        if (entity != null && model != null) SurfaceCanvasClient.setPreview(entity.getUUID(), model, null);
    }
}
