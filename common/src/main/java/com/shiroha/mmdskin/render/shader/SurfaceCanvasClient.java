package com.shiroha.mmdskin.render.shader;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import org.lwjgl.opengl.GL33C;

/** Client RAM cache and lazy GL_TEXTURE_2D_ARRAY owner for synchronized canvas snapshots. */
public final class SurfaceCanvasClient {
    private static final int SIZE = 256;
    private static final Map<Key, Canvas> CANVASES = new HashMap<>();
    private static int emptyTexture;
    private static int boundTexture;
    private static int previousTexture;
    private static int previousActive;
    private static int boundUnit = -1;

    private SurfaceCanvasClient() {}

    public static synchronized void receive(UUID entity, String model, CompoundTag snapshot) {
        Key key = new Key(entity, model);
        if (snapshot == null || snapshot.isEmpty()) { dispose(CANVASES.remove(key)); return; }
        Canvas canvas = CANVASES.computeIfAbsent(key, ignored -> new Canvas());
        canvas.snapshot = snapshot.copy();
        canvas.flags = flags(snapshot);
        canvas.dirty = true;
    }

    public static synchronized boolean hasCanvas(UUID entity, String model) {
        Canvas canvas = CANVASES.get(new Key(entity, model));
        return canvas != null && canvas.flags != 0;
    }

    public static synchronized int texture(UUID entity, String model) {
        Canvas canvas = CANVASES.get(new Key(entity, model));
        if (canvas == null || canvas.flags == 0) return emptyTexture();
        if (canvas.texture == 0) canvas.texture = allocate(SIZE, SIZE);
        canvas.dirty = false;
        return canvas.texture;
    }

    public static synchronized int flags(UUID entity, String model) {
        Canvas canvas = CANVASES.get(new Key(entity, model));
        return canvas == null ? 0 : canvas.flags;
    }

    public static synchronized void bind(UUID entity, String model, int unit) {
        int currentActive = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        if (boundTexture == 0) {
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
        boundTexture = texture(entity, model);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D_ARRAY, boundTexture);
        GL33C.glActiveTexture(currentActive);
    }

    public static synchronized void restoreBinding(int unit) {
        if (boundTexture == 0) return;
        int active = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + boundUnit);
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D_ARRAY, previousTexture);
        GL33C.glActiveTexture(active);
        boundTexture = 0;
        boundUnit = -1;
    }

    public static synchronized void remove(UUID entity) {
        CANVASES.entrySet().removeIf(entry -> {
            if (!entry.getKey().entity.equals(entity)) return false;
            dispose(entry.getValue()); return true;
        });
    }

    /** Drops only GPU objects. Snapshots remain available for lazy reconstruction after resource reload. */
    public static synchronized void disposeTextures() {
        CANVASES.values().forEach(canvas -> { if (canvas.texture != 0) GL33C.glDeleteTextures(canvas.texture); canvas.texture = 0; canvas.dirty = true; });
        if (emptyTexture != 0) GL33C.glDeleteTextures(emptyTexture);
        emptyTexture = 0;
    }

    public static synchronized void clear() {
        disposeTextures(); CANVASES.clear();
    }

    private static int flags(CompoundTag snapshot) {
        boolean mask = !snapshot.getList("cells", 10).isEmpty();
        var bands = snapshot.getList("bands", 5);
        for (int i = 0; i < bands.size(); i++) if (bands.getFloat(i) > 0) mask = true;
        boolean paint = false;
        var strokes = snapshot.getList("strokes", 10);
        for (int i = 0; i < strokes.size(); i++) if (strokes.getCompound(i).getInt("c") == 16) paint = true;
        return (mask ? 1 : 0) | (paint ? 2 : 0) | (!snapshot.getList("decals", 10).isEmpty() ? 4 : 0);
    }

    private static int emptyTexture() {
        if (emptyTexture == 0) emptyTexture = allocate(1, 1);
        return emptyTexture;
    }

    private static int allocate(int width, int height) {
        int active = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        int texture = GL33C.glGenTextures();
        GL33C.glBindTexture(GL33C.GL_TEXTURE_2D_ARRAY, texture);
        java.nio.ByteBuffer zeroPixels = org.lwjgl.BufferUtils.createByteBuffer(width * height * 6 * 4);
        GL33C.glTexImage3D(GL33C.GL_TEXTURE_2D_ARRAY, 0, GL33C.GL_RGBA8, width, height, 6, 0,
                GL33C.GL_RGBA, GL33C.GL_UNSIGNED_BYTE, zeroPixels);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D_ARRAY, GL33C.GL_TEXTURE_MIN_FILTER, GL33C.GL_LINEAR);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D_ARRAY, GL33C.GL_TEXTURE_MAG_FILTER, GL33C.GL_LINEAR);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D_ARRAY, GL33C.GL_TEXTURE_WRAP_S, GL33C.GL_REPEAT);
        GL33C.glTexParameteri(GL33C.GL_TEXTURE_2D_ARRAY, GL33C.GL_TEXTURE_WRAP_T, GL33C.GL_REPEAT);
        GL33C.glActiveTexture(active);
        return texture;
    }

    private static void dispose(Canvas canvas) { if (canvas != null && canvas.texture != 0) GL33C.glDeleteTextures(canvas.texture); }
    private record Key(UUID entity, String model) {}
    private static final class Canvas { CompoundTag snapshot; int flags, texture; boolean dirty; }
}
