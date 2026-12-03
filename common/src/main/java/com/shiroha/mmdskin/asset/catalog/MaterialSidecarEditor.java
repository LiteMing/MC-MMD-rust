package com.shiroha.mmdskin.asset.catalog;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Edits one material without discarding unrelated author settings. */
public final class MaterialSidecarEditor {
    private MaterialSidecarEditor() {}

    public static ModelSidecar save(Path folder, int index, String name, ModelSidecar.Pbr pbr,
                                    Boolean emissive) throws IOException {
        byte[] current = ModelSidecar.read(folder);
        String source = new String(current, StandardCharsets.UTF_8);
        if (source.startsWith("\uFEFF")) source = source.substring(1);
        JsonObject root = current.length == 0 ? new JsonObject() : JsonParser.parseString(source).getAsJsonObject();
        if (!root.has("materials")) root.add("materials", new JsonObject());
        JsonObject materials = root.getAsJsonObject("materials");
        String key = Integer.toString(index);
        JsonObject entry = materials.has(key) ? materials.getAsJsonObject(key).deepCopy()
                : name != null && materials.has(name) ? materials.getAsJsonObject(name).deepCopy() : new JsonObject();
        JsonObject maps = entry.has("pbr") ? entry.getAsJsonObject("pbr") : new JsonObject();
        maps.remove("enabled");
        if (pbr.enabled() != null) maps.addProperty("enabled", pbr.enabled());
        putPath(maps, "normal", pbr.normal());
        putPath(maps, "packed", pbr.packed());
        putPath(maps, "emission", pbr.emission());
        putPath(maps, "diffuse", pbr.diffuse());
        putPath(maps, "layout", pbr.layout());
        maps.remove("flipNormalY");
        if (pbr.flipNormalY() != null) maps.addProperty("flipNormalY", pbr.flipNormalY());
        if (maps.size() == 0) entry.remove("pbr");
        else entry.add("pbr", maps);
        entry.remove("emissive");
        if (emissive != null) entry.addProperty("emissive", emissive);
        if (entry.size() == 0 && !materials.has(name)) materials.remove(key);
        else materials.add(key, entry);
        byte[] bytes = (new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root) + "\n")
                .getBytes(StandardCharsets.UTF_8);
        ModelSidecar parsed = ModelSidecar.parse(bytes);
        if (materials.size() > 512) throw new IOException("Too many material overrides");
        Path pending = Files.createTempFile(folder, ".mmdskin-material-", ".json");
        try {
            Files.write(pending, bytes);
            Files.move(pending, folder.resolve(ModelSidecar.FILE_NAME), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
        return parsed;
    }

    private static void putPath(JsonObject object, String key, String value) {
        object.remove(key);
        if (!value.isBlank()) object.addProperty(key, value);
    }
}
