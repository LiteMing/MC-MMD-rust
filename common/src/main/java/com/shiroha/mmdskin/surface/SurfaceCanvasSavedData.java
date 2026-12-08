package com.shiroha.mmdskin.surface;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

/** Overworld-owned persistence for server-authoritative surface canvases. */
public final class SurfaceCanvasSavedData extends SavedData {
    public static final String FILE_NAME = "mmdskin_surface_canvas";
    private final LinkedHashMap<Key, SurfaceCanvasGrid> grids = new LinkedHashMap<>(32, .75f, true);

    public static SurfaceCanvasSavedData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(SurfaceCanvasSavedData::load,
                SurfaceCanvasSavedData::new, FILE_NAME);
    }

    public synchronized SurfaceCanvasGrid grid(UUID entity, String model, boolean create) {
        Key key = new Key(entity, model);
        SurfaceCanvasGrid grid = grids.get(key);
        if (grid == null && create) {
            grid = new SurfaceCanvasGrid(); grids.put(key, grid);
            while (grids.size() > 512) grids.remove(grids.keySet().iterator().next());
            setDirty();
        }
        return grid;
    }

    public synchronized void remove(UUID entity, String model) {
        if (grids.remove(new Key(entity, model)) != null) setDirty();
    }

    public synchronized CompoundTag snapshot(UUID entity, String model) {
        SurfaceCanvasGrid grid = grids.get(new Key(entity, model));
        return grid == null ? new CompoundTag() : grid.save();
    }

    public synchronized java.util.List<String> models(UUID entity) {
        return grids.keySet().stream().filter(key -> key.entity.equals(entity)).map(Key::model).toList();
    }

    @Override public synchronized CompoundTag save(CompoundTag root) {
        ListTag items = new ListTag();
        for (Map.Entry<Key, SurfaceCanvasGrid> entry : grids.entrySet()) {
            CompoundTag tag = entry.getValue().save();
            tag.putUUID("entity", entry.getKey().entity); tag.putString("model", entry.getKey().model);
            items.add(tag);
        }
        root.put("canvases", items);
        return root;
    }

    private static SurfaceCanvasSavedData load(CompoundTag root) {
        SurfaceCanvasSavedData data = new SurfaceCanvasSavedData();
        ListTag items = root.getList("canvases", 10);
        for (int i = 0; i < items.size(); i++) {
            CompoundTag tag = items.getCompound(i);
            data.grids.put(new Key(tag.getUUID("entity"), tag.getString("model")), SurfaceCanvasGrid.load(tag));
        }
        while (data.grids.size() > 512) data.grids.remove(data.grids.keySet().iterator().next());
        return data;
    }

    private record Key(UUID entity, String model) {}
}
