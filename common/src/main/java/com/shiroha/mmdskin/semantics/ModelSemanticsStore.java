package com.shiroha.mmdskin.semantics;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;

/** Headless cache for PMX semantic annotations. */
public final class ModelSemanticsStore {
    public static final String FILE_NAME = "model.semantics.json";
    public static final int MAX_BYTES = 24_000;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private final Path cacheDir;
    private final AtomicLong revision = new AtomicLong();
    private final CopyOnWriteArrayList<LongConsumer> listeners = new CopyOnWriteArrayList<>();

    public ModelSemanticsStore(Path cacheDir) { this.cacheDir = cacheDir; }
    public long revision() { return revision.get(); }
    public void addListener(LongConsumer listener) { listeners.add(listener); }

    public synchronized void save(ModelSemantics semantics) throws IOException {
        if (semantics == null || !semantics.pmxSha256().matches("[0-9a-f]{64}")) throw new IOException("Invalid PMX SHA-256");
        Path file = cacheDir.resolve(semantics.pmxSha256() + ".json");
        ModelSemantics prior = readFile(file);
        ModelSemantics.Overrides overrides = prior == null ? semantics.overrides() : prior.overrides();
        ModelSemantics value = new ModelSemantics(1, semantics.pmxSha256(), semantics.modelId(),
                semantics.source(), Instant.now().toString(), semantics.bones(), semantics.morphs(),
                semantics.materials(), semantics.boneParts(), semantics.garmentMorphs(),
                overrides == null ? ModelSemantics.Overrides.empty() : overrides);
        byte[] bytes = encode(value).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("Semantics exceed byte limit");
        Files.createDirectories(cacheDir);
        Path temp = Files.createTempFile(cacheDir, "semantics-", ".tmp");
        try {
            Files.write(temp, bytes);
            try { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
        changed();
    }

    public synchronized void clear(String hash) throws IOException {
        if (hash == null || !hash.matches("[0-9a-f]{64}")) return;
        Files.deleteIfExists(cacheDir.resolve(hash + ".json"));
        changed();
    }

    public ModelSemantics get(String hash) throws IOException { return readFile(cacheDir.resolve(hash + ".json")); }
    public ModelSemantics get(String hash, Path modelFolder) throws IOException {
        ModelSemantics cached = get(hash);
        Path sidecar = modelFolder.resolve(FILE_NAME);
        if (!Files.isRegularFile(sidecar)) return cached;
        ModelSemantics author = readFile(sidecar);
        if (author == null) return cached;
        if (cached == null) return author;
        return merge(cached, author);
    }
    public boolean hasCached(String hash, Path folder) {
        try { return Files.isRegularFile(cacheDir.resolve(hash + ".json")) || Files.isRegularFile(folder.resolve(FILE_NAME)); }
        catch (RuntimeException e) { return false; }
    }

    public ModelSemantics parse(String json) throws IOException {
        if (json == null || json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) throw new IOException("Semantics exceed byte limit");
        try { return fromJson(JsonParser.parseString(json).getAsJsonObject()); }
        catch (RuntimeException e) { throw new IOException("Invalid semantics JSON", e); }
    }
    public String toJson(ModelSemantics value) { return encode(value); }

    private ModelSemantics readFile(Path path) throws IOException {
        if (!Files.isRegularFile(path)) return null;
        if (Files.size(path) > MAX_BYTES) throw new IOException("Semantics exceed byte limit");
        return parse(Files.readString(path, StandardCharsets.UTF_8));
    }
    private void changed() { long value = revision.incrementAndGet(); for (LongConsumer listener : listeners) listener.accept(value); }

    private static ModelSemantics merge(ModelSemantics base, ModelSemantics author) {
        var bones = new EnumMap<HumanoidJoint, String>(HumanoidJoint.class); bones.putAll(base.bones()); bones.putAll(author.bones());
        var morphs = new EnumMap<MorphChannel, String>(MorphChannel.class); morphs.putAll(base.morphs()); morphs.putAll(author.morphs());
        var materials = new LinkedHashMap<>(base.materials()); materials.putAll(author.materials());
        var parts = new LinkedHashMap<>(base.boneParts()); parts.putAll(author.boneParts());
        return new ModelSemantics(1, base.pmxSha256(), base.modelId(), author.source(), author.updatedAt(), bones, morphs,
                materials, parts, author.garmentMorphs().isEmpty() ? base.garmentMorphs() : author.garmentMorphs(),
                author.overrides() == null ? base.overrides() : author.overrides());
    }
    private static String encode(ModelSemantics value) {
        JsonObject root = new JsonObject(); root.addProperty("schemaVersion", 1); root.addProperty("pmxSha256", value.pmxSha256());
        root.addProperty("modelId", value.modelId()); root.addProperty("source", value.source()); root.addProperty("updatedAt", value.updatedAt());
        root.add("bones", enumMap(value.bones(), HumanoidJoint::name)); root.add("morphs", enumMap(value.morphs(), MorphChannel::key));
        root.add("materials", GSON.toJsonTree(value.materials())); root.add("boneParts", GSON.toJsonTree(value.boneParts()));
        root.add("garmentMorphs", GSON.toJsonTree(value.garmentMorphs()));
        if (value.overrides() != null) {
            JsonObject overrides = new JsonObject(); overrides.add("bones", enumMap(value.overrides().bones(), HumanoidJoint::name));
            overrides.add("morphs", enumMap(value.overrides().morphs(), MorphChannel::key));
            overrides.add("materials", GSON.toJsonTree(value.overrides().materials()));
            overrides.add("boneParts", GSON.toJsonTree(value.overrides().boneParts())); root.add("overrides", overrides);
        }
        return GSON.toJson(root);
    }
    private interface Keyer<E> { String key(E key); }
    private static <E> JsonObject enumMap(Map<E, String> values, Keyer<E> keyer) { JsonObject out = new JsonObject(); values.forEach((k,v) -> out.addProperty(keyer.key(k), v)); return out; }
    private static ModelSemantics fromJson(JsonObject root) {
        if (root.get("schemaVersion").getAsInt() != 1) throw new IllegalArgumentException("Unsupported schemaVersion");
        String hash = root.get("pmxSha256").getAsString(); if (!hash.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid hash");
        var bones = new EnumMap<HumanoidJoint, String>(HumanoidJoint.class); readEnumMap(root.getAsJsonObject("bones"), bones, HumanoidJoint.class, false);
        var morphs = new EnumMap<MorphChannel, String>(MorphChannel.class); readEnumMap(root.getAsJsonObject("morphs"), morphs, MorphChannel.class, true);
        Map<String, ModelSemantics.MaterialSemantic> mats = GSON.fromJson(root.getAsJsonObject("materials"), new com.google.gson.reflect.TypeToken<Map<String, ModelSemantics.MaterialSemantic>>(){}.getType());
        Map<String, ModelSemantics.BonePartSemantic> parts = GSON.fromJson(root.getAsJsonObject("boneParts"), new com.google.gson.reflect.TypeToken<Map<String, ModelSemantics.BonePartSemantic>>(){}.getType());
        var overrideJson = root.getAsJsonObject("overrides");
        var ob = new EnumMap<HumanoidJoint, String>(HumanoidJoint.class); var om = new EnumMap<MorphChannel, String>(MorphChannel.class);
        Map<String, ModelSemantics.MaterialSemantic> omat = Map.of(); Map<String, ModelSemantics.BonePartSemantic> opart = Map.of();
        if (overrideJson != null) { readEnumMap(overrideJson.getAsJsonObject("bones"), ob, HumanoidJoint.class, false); readEnumMap(overrideJson.getAsJsonObject("morphs"), om, MorphChannel.class, true);
            omat = GSON.fromJson(overrideJson.getAsJsonObject("materials"), new com.google.gson.reflect.TypeToken<Map<String, ModelSemantics.MaterialSemantic>>(){}.getType());
            opart = GSON.fromJson(overrideJson.getAsJsonObject("boneParts"), new com.google.gson.reflect.TypeToken<Map<String, ModelSemantics.BonePartSemantic>>(){}.getType()); }
        java.util.List<String> garment = root.has("garmentMorphs") ? GSON.fromJson(root.get("garmentMorphs"), new com.google.gson.reflect.TypeToken<java.util.List<String>>(){}.getType()) : java.util.List.of();
        return new ModelSemantics(1, hash, text(root,"modelId"), text(root,"source"), text(root,"updatedAt"), bones, morphs,
                mats == null ? Map.of() : mats, parts == null ? Map.of() : parts, garment,
                new ModelSemantics.Overrides(ob, om, omat == null ? Map.of() : omat, opart == null ? Map.of() : opart));
    }
    private static String text(JsonObject o, String k) { return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : ""; }
    private static <E extends Enum<E>> void readEnumMap(JsonObject src, Map<E,String> target, Class<E> type, boolean morph) {
        if (src == null) return; for (var e : src.entrySet()) { E key = morph ? (E) MorphChannel.fromKey(e.getKey()) : Enum.valueOf(type, e.getKey()); if (key != null && e.getValue().isJsonPrimitive()) target.put(key, e.getValue().getAsString()); }
    }
}
