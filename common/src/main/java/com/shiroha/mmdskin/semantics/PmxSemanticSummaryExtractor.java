package com.shiroha.mmdskin.semantics;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.shiroha.mmdskin.player.render.HumanoidBoneAliases;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Streaming, headless PMX 2.0/2.1 metadata extraction. */
public final class PmxSemanticSummaryExtractor {
    private static final long MAX_FILE = 128L * 1024 * 1024;
    private static final int MAX_JSON = 12_000;
    private static final ConcurrentHashMap<Path, StampHash> HASHES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Path, MorphSnapshot> MORPH_NAMES = new ConcurrentHashMap<>();
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private PmxSemanticSummaryExtractor() {}
    private record StampHash(long size, long modified, String hash) {}
    private record MorphSnapshot(long size, long modified, List<String> names) {}
    private record Influence(int[] bones, float[] weights) {}

    public static String hashPmx(Path path) throws IOException {
        Path key = path.toAbsolutePath().normalize();
        long size = Files.size(key), modified = Files.getLastModifiedTime(key).toMillis();
        StampHash old = HASHES.get(key);
        if (old != null && old.size == size && old.modified == modified) return old.hash;
        String hash = digest(key);
        if (HASHES.size() > 512) HASHES.clear();
        HASHES.put(key, new StampHash(size, modified, hash));
        return hash;
    }

    public static String extract(Path pmxPath, String modelId) throws IOException {
        if (!Files.isRegularFile(pmxPath)) throw new IOException("PMX file is missing");
        if (Files.size(pmxPath) > MAX_FILE) throw new IOException("PMX exceeds 128 MB");
        try (var in = new PmxReader(pmxPath)) {
            if (in.i32() != 0x20584d50) throw new IOException("Not a PMX file");
            float version = in.f32();
            if (version < 2.0f || version > 2.1f) throw new IOException("Unsupported PMX version");
            int globals = in.u8();
            if (globals < 8 || globals > 64) throw new IOException("Invalid PMX globals");
            int encoding = in.u8(), uvCount = in.u8();
            in.vertexWidth = width(in.u8()); in.textureWidth = width(in.u8());
            in.materialWidth = width(in.u8()); in.boneWidth = width(in.u8());
            in.morphWidth = width(in.u8()); in.rigidWidth = width(in.u8());
            if (encoding > 1 || uvCount > 4) throw new IOException("Invalid PMX settings");
            in.encoding = encoding == 0 ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_8;
            in.skip(globals - 8);
            String modelName = in.string(), modelNameEn = in.string();
            in.string(); in.string();

            JsonObject root = new JsonObject();
            root.addProperty("schemaVersion", 1); root.addProperty("modelId", clean(modelId));
            root.addProperty("modelName", clean(modelName)); root.addProperty("modelNameEn", clean(modelNameEn));
            List<float[]> positions = new ArrayList<>();
            List<Influence> influences = new ArrayList<>();
            int vertexCount = in.count(2_000_000);
            for (int i = 0; i < vertexCount; i++) {
                float x = in.f32(), y = in.f32(), z = -in.f32();
                positions.add(new float[]{x, y, z});
                // Normal (12), base UV (8), and each additional UV (16).
                in.skip(20L + 16L * uvCount);
                int kind = in.u8();
                int[] bones = new int[4];
                float[] weights = new float[4];
                switch (kind) {
                    case 0 -> { bones[0] = in.index(in.boneWidth); weights[0] = 1f; }
                    case 1 -> {
                        bones[0] = in.index(in.boneWidth); bones[1] = in.index(in.boneWidth);
                        weights[0] = in.f32(); weights[1] = 1f - weights[0];
                    }
                    case 2, 4 -> {
                        for (int j = 0; j < 4; j++) bones[j] = in.index(in.boneWidth);
                        for (int j = 0; j < 4; j++) weights[j] = in.f32();
                    }
                    case 3 -> {
                        bones[0] = in.index(in.boneWidth); bones[1] = in.index(in.boneWidth);
                        weights[0] = in.f32(); weights[1] = 1f - weights[0];
                        in.skip(36); // SDEF C, R0, and R1 vectors.
                    }
                    default -> throw new IOException("Invalid PMX weight type");
                }
                influences.add(new Influence(bones, weights));
                in.skip(4); // Edge scale.
            }

            int faceIndexCount = in.count(12_000_000);
            List<Integer> faces = new ArrayList<>(Math.min(faceIndexCount, 3_000_000));
            for (int i = 0; i < faceIndexCount; i++) faces.add(in.vertexIndex());
            int textureCount = in.count(16384);
            List<String> textures = new ArrayList<>();
            for (int i = 0; i < textureCount; i++) textures.add(basename(clean(in.string())));

            JsonArray materials = new JsonArray();
            List<Map<Integer, Double>> materialBoneWeights = new ArrayList<>();
            List<String> materialNames = new ArrayList<>();
            List<Integer> materialFaceCounts = new ArrayList<>();
            int materialCount = in.count(8192), faceOffset = 0;
            Map<String, Integer> duplicateNames = new HashMap<>();
            for (int i = 0; i < materialCount; i++) {
                String name = clean(in.string()), en = clean(in.string());
                materialNames.add(name);
                int duplicate = duplicateNames.merge(name, 1, Integer::sum);
                in.skip(65);
                int texture = in.index(in.textureWidth); in.index(in.textureWidth);
                in.u8(); // Sphere texture mode.
                int sharedToon = in.u8();
                if (sharedToon == 0) in.index(in.textureWidth); else in.u8();
                in.string();
                int count = in.count(12_000_000);
                materialFaceCounts.add(count);
                JsonObject material = new JsonObject();
                material.addProperty("index", i); material.addProperty("name", name); material.addProperty("nameEn", en);
                material.addProperty("texture", texture >= 0 && texture < textures.size() ? textures.get(texture) : "");
                if (duplicate > 1) material.addProperty("duplicate", duplicate);
                float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, cx = 0, cz = 0;
                int cornerCount = 0;
                Map<Integer, Double> boneWeights = new HashMap<>();
                java.util.Set<Integer> uniqueVertices = new java.util.HashSet<>();
                int materialEnd = Math.min(faceOffset + count, faces.size());
                for (int f = faceOffset; f < materialEnd; f++) {
                    int vertex = faces.get(f);
                    if (vertex < 0 || vertex >= positions.size()) continue;
                    uniqueVertices.add(vertex);
                    float[] position = positions.get(vertex);
                    minY = Math.min(minY, position[1]); maxY = Math.max(maxY, position[1]);
                    cx += position[0]; cz += position[2]; cornerCount++;
                    Influence influence = influences.get(vertex);
                    for (int j = 0; j < influence.bones.length; j++) {
                        if (influence.weights[j] > 0) boneWeights.merge(influence.bones[j], (double) influence.weights[j], Double::sum);
                    }
                }
                if (cornerCount > 0) {
                    material.addProperty("minY", minY); material.addProperty("maxY", maxY);
                    material.addProperty("cx", cx / cornerCount); material.addProperty("cz", cz / cornerCount);
                }
                material.addProperty("faceVertexCount", count);
                material.addProperty("verts", uniqueVertices.size());
                material.add("topBones", new JsonArray());
                materials.add(material);
                materialBoneWeights.add(boneWeights);
                faceOffset += count;
            }
            List<String> boneNames = new ArrayList<>();
            List<Integer> parents = new ArrayList<>();
            List<float[]> bonePositions = new ArrayList<>();
            int boneCount = in.count(65536);
            for (int i = 0; i < boneCount; i++) {
                String name = clean(in.string()); in.string(); boneNames.add(name);
                float x = in.f32(), y = in.f32(), z = -in.f32(); bonePositions.add(new float[]{x, y, z});
                int parent = in.index(in.boneWidth); parents.add(parent); in.i32();
                int flags = in.u16();
                if ((flags & 1) != 0) in.index(in.boneWidth); else in.skip(12);
                if ((flags & 0x0100) != 0) { in.index(in.boneWidth); in.f32(); }
                if ((flags & 0x0200) != 0) { in.index(in.boneWidth); in.f32(); }
                if ((flags & 0x0400) != 0) in.skip(12);
                if ((flags & 0x0800) != 0) in.skip(24);
                if ((flags & 0x2000) != 0) in.skip(4);
                if ((flags & 0x20) != 0) {
                    in.index(in.boneWidth); in.i32(); in.f32();
                    int links = in.count(65536);
                    for (int link = 0; link < links; link++) { in.index(in.boneWidth); if (in.u8() == 1) in.skip(24); }
                }
            }
            for (int i = 0; i < materials.size(); i++) {
                materials.get(i).getAsJsonObject().add("topBones", topBones(materialBoneWeights.get(i), boneNames));
            }

            HumanoidBoneAliases aliases = new HumanoidBoneAliases(boneNames);
            String headBone = aliases.findJointBone(HumanoidJoint.HEAD);
            Float headBoneY = null;
            if (headBone != null) {
                int headIndex = boneNames.indexOf(headBone);
                if (headIndex >= 0) headBoneY = bonePositions.get(headIndex)[1];
            }
            var underlay = PmxUnderlayAnalyzer.analyzeByIndex(positions, faces, materialNames, materialFaceCounts,
                    java.util.Set.of(), headBoneY);
            for (int i = 0; i < materials.size(); i++) {
                var result = underlay.get(i);
                if (result != null) {
                    var material = materials.get(i).getAsJsonObject();
                    material.addProperty("skinCov", result.skinCov());
                    material.addProperty("inwardCov", result.inwardCov());
                    material.addProperty("hollowGap", result.hollowGap());
                    material.addProperty("hollowCoreSliceRatio", result.hollowCoreSliceRatio());
                    material.addProperty("hideSafe", result.hideSafe());
                }
            }
            JsonObject humanoid = new JsonObject(); JsonArray unresolved = new JsonArray();
            java.util.Set<String> standardNames = new java.util.HashSet<>();
            for (HumanoidJoint joint : HumanoidJoint.values()) {
                String found = aliases.findJointBone(joint);
                if (found == null) unresolved.add(joint.name());
                else { humanoid.addProperty(joint.name(), found); standardNames.add(found); }
            }

            JsonArray boneChains = buildChains(boneNames, parents, bonePositions, standardNames);
            JsonArray morphs = parseMorphs(in);
            cacheMorphNames(pmxPath, morphs);
            root.addProperty("pmxSha256", hashPmx(pmxPath)); root.add("humanoidBones", humanoid);
            root.add("unresolvedJoints", unresolved); root.add("boneChains", boneChains);
            root.add("materials", materials); root.add("morphs", morphs);
            trimToLimit(root);
            return GSON.toJson(root);
        } catch (EOFException e) {
            throw new IOException("Truncated PMX file", e);
        }
    }

    public static List<String> morphNames(Path pmxPath) throws IOException {
        Path key = pmxPath.toAbsolutePath().normalize();
        long size = Files.size(key), modified = Files.getLastModifiedTime(key).toMillis();
        MorphSnapshot cached = MORPH_NAMES.get(key);
        if (cached == null || cached.size() != size || cached.modified() != modified) {
            extract(key, "morph-names");
            cached = MORPH_NAMES.get(key);
        }
        if (cached == null) return List.of();
        return List.copyOf(cached.names());
    }

    private static void cacheMorphNames(Path pmxPath, JsonArray morphs) throws IOException {
        List<String> names = new ArrayList<>(morphs.size());
        for (var item : morphs) names.add(item.getAsJsonObject().get("name").getAsString());
        Path key = pmxPath.toAbsolutePath().normalize();
        if (MORPH_NAMES.size() > 256) MORPH_NAMES.clear();
        MORPH_NAMES.put(key, new MorphSnapshot(Files.size(key), Files.getLastModifiedTime(key).toMillis(), List.copyOf(names)));
    }

    private static JsonArray topBones(Map<Integer, Double> weights, List<String> boneNames) {
        JsonArray result = new JsonArray();
        weights.entrySet().stream().sorted((a, b) -> {
                    int byWeight = Double.compare(b.getValue(), a.getValue());
                    return byWeight != 0 ? byWeight : Integer.compare(a.getKey(), b.getKey());
                })
                .filter(entry -> entry.getKey() >= 0 && entry.getKey() < boneNames.size())
                .limit(3).forEach(entry -> result.add(clean(boneNames.get(entry.getKey()))));
        return result;
    }

    private static JsonArray parseMorphs(PmxReader in) throws IOException {
        JsonArray result = new JsonArray();
        int count = in.count(65536);
        for (int i = 0; i < count; i++) {
            String name = clean(in.string()), en = clean(in.string());
            int panel = in.u8(), kind = in.u8(), itemCount = in.count(2_000_000);
            JsonObject morph = new JsonObject();
            morph.addProperty("index", i); morph.addProperty("name", name); morph.addProperty("nameEn", en);
            morph.addProperty("panel", panel); morph.addProperty("kind", kind);
            if (kind == 8) {
                JsonArray materials = new JsonArray();
                for (int j = 0; j < itemCount; j++) {
                    int materialIndex = in.index(in.materialWidth), operation = in.u8();
                    in.skip(12); float alpha = in.f32(); in.skip(96);
                    if (j < 6) {
                        JsonObject item = new JsonObject(); item.addProperty("materialIndex", materialIndex);
                        item.addProperty("op", operation); item.addProperty("effectiveAlphaDelta", operation == 0 ? alpha - 1f : alpha);
                        materials.add(item);
                    }
                }
                morph.add("mats", materials);
                if (!materials.isEmpty()) {
                    JsonObject first = materials.get(0).getAsJsonObject();
                    morph.addProperty("materialIndex", first.get("materialIndex").getAsInt());
                    morph.addProperty("op", first.get("op").getAsInt());
                    morph.addProperty("effectiveAlphaDelta", first.get("effectiveAlphaDelta").getAsFloat());
                }
            } else {
                skipMorph(in, kind, itemCount);
            }
            result.add(morph);
        }
        return result;
    }

    private static void skipMorph(PmxReader in, int kind, int count) throws IOException {
        long size = switch (kind) {
            case 0 -> in.morphWidth + 4L;
            case 1 -> in.vertexWidth + 12L;
            case 2 -> in.boneWidth + 28L;
            case 3, 4, 5, 6, 7 -> in.vertexWidth + 16L;
            case 9 -> in.morphWidth + 4L;
            case 10 -> in.rigidWidth + 1L + 24L;
            default -> throw new IOException("Invalid PMX morph kind");
        };
        in.skip(size * count);
    }

    private static JsonArray buildChains(List<String> names, List<Integer> parents, List<float[]> positions,
                                         java.util.Set<String> standard) {
        Map<String, List<Integer>> grouped = new LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            if (standard.contains(names.get(i))) continue;
            String prefix = names.get(i).replaceFirst("[0-9０-９]+$", "");
            grouped.computeIfAbsent(prefix + "\u0000" + parents.get(i), key -> new ArrayList<>()).add(i);
        }
        JsonArray result = new JsonArray();
        for (var entry : grouped.entrySet()) {
            List<Integer> indices = entry.getValue(); int first = indices.get(0);
            String prefix = names.get(first).replaceFirst("[0-9０-９]+$", "");
            float x = 0, y = 0, z = 0;
            for (int index : indices) { float[] p = positions.get(index); x += p[0]; y += p[1]; z += p[2]; }
            JsonObject item = new JsonObject();
            item.addProperty("prefix", clean(prefix)); item.addProperty("count", indices.size());
            int parent = parents.get(first);
            item.addProperty("parent", parent >= 0 && parent < names.size() ? clean(names.get(parent)) : "");
            item.addProperty("sample", clean(names.get(first)));
            JsonArray center = new JsonArray(); center.add(x / indices.size()); center.add(y / indices.size()); center.add(z / indices.size());
            item.add("center", center); result.add(item);
        }
        return result;
    }

    private static void trimToLimit(JsonObject root) {
        for (String key : List.of("morphs", "boneChains")) {
            JsonArray array = root.getAsJsonArray(key);
            while (jsonBytes(root) > MAX_JSON && !array.isEmpty()) {
                if (key.equals("morphs")) {
                    int removable = -1;
                    for (int i = array.size() - 1; i >= 0; i--) {
                        JsonObject morph = array.get(i).getAsJsonObject();
                        int panel = morph.get("panel").getAsInt();
                        if (panel < 1 || panel > 3) { removable = i; break; }
                    }
                    array.remove(removable < 0 ? array.size() - 1 : removable);
                } else array.remove(array.size() - 1);
            }
        }
        compactMaterials(root);
        if (jsonBytes(root) > MAX_JSON) {
            root.add("morphs", new JsonArray()); root.add("boneChains", new JsonArray());
        }
        if (jsonBytes(root) > MAX_JSON) throw new IllegalStateException("Unable to fit PMX summary within byte limit");
    }

    private static void compactMaterials(JsonObject root) {
        JsonArray materials = root.getAsJsonArray("materials");
        for (int pass = 0; pass < 5 && jsonBytes(root) > MAX_JSON; pass++) {
            for (int i = 0; i < materials.size(); i++) {
                JsonObject material = materials.get(i).getAsJsonObject();
                switch (pass) {
                    case 0 -> { material.remove("nameEn"); material.remove("texture"); material.remove("duplicate"); }
                    case 1 -> { material.remove("minY"); material.remove("maxY"); material.remove("cx"); material.remove("cz"); }
                    case 2 -> material.remove("faceVertexCount");
                    case 3 -> { if (i > 0) material.remove("topBones"); }
                    default -> material.remove("topBones");
                }
                if (jsonBytes(root) <= MAX_JSON) return;
            }
        }
    }

    private static int jsonBytes(JsonObject root) { return GSON.toJson(root).getBytes(StandardCharsets.UTF_8).length; }
    private static String clean(String value) { String text = value == null ? "" : value.replaceAll("[\\p{Cntrl}]", ""); return text.length() > 80 ? text.substring(0, 80) : text; }
    private static String basename(String value) { String normalized = value.replace('\\', '/'); return normalized.substring(normalized.lastIndexOf('/') + 1); }
    private static int width(int value) throws IOException { if (value == 1 || value == 2 || value == 4) return value; throw new IOException("Invalid PMX index width"); }
    private static String digest(Path path) throws IOException {
        try {
            MessageDigest messageDigest = MessageDigest.getInstance("SHA-256");
            try (var input = new DigestInputStream(new BufferedInputStream(Files.newInputStream(path)), messageDigest)) {
                byte[] buffer = new byte[16384]; long total = 0;
                for (int read; (read = input.read(buffer)) != -1;) if ((total += read) > MAX_FILE) throw new IOException("PMX exceeds 128 MB");
            }
            return HexFormat.of().formatHex(messageDigest.digest());
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static final class PmxReader implements AutoCloseable {
        final DataInputStream in;
        java.nio.charset.Charset encoding;
        int vertexWidth, textureWidth, materialWidth, boneWidth, morphWidth, rigidWidth;
        PmxReader(Path path) throws IOException { in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path))); }
        int u8() throws IOException { return in.readUnsignedByte(); }
        int u16() throws IOException { return Short.toUnsignedInt(Short.reverseBytes(in.readShort())); }
        int i32() throws IOException { return Integer.reverseBytes(in.readInt()); }
        float f32() throws IOException { return Float.intBitsToFloat(i32()); }
        int index(int width) throws IOException { return width == 1 ? in.readByte() : width == 2 ? Short.reverseBytes(in.readShort()) : i32(); }
        int vertexIndex() throws IOException { return vertexWidth == 1 ? u8() : vertexWidth == 2 ? u16() : i32(); }
        int count(int maximum) throws IOException { int value = i32(); if (value < 0 || value > maximum) throw new IOException("Invalid PMX count: " + value); return value; }
        String string() throws IOException {
            int size = count(1_048_576);
            if ((size & 1) != 0 && encoding == StandardCharsets.UTF_16LE) throw new IOException("Invalid UTF-16 PMX string");
            byte[] bytes = in.readNBytes(size); if (bytes.length != size) throw new EOFException(); return new String(bytes, encoding);
        }
        void skip(long size) throws IOException { if (size < 0) throw new IOException("Invalid PMX section size"); in.skipNBytes(size); }
        @Override public void close() throws IOException { in.close(); }
    }
}
