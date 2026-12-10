package com.shiroha.mmdskin.semantics;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PmxSemanticSummaryExtractorTest {
    private static final Path REAL_MODELS = Path.of("D:/.Minecraft/mchxx/.minecraft/versions/归家之梦ReSt/3d-skin/EntityPlayer").normalize();
    @TempDir Path temp;

    @Test void parsesSpecAccuratePmx20And21VertexAndMorphStreams() throws Exception {
        for (float version : new float[]{2.0f, 2.1f}) {
            int encoding = version == 2.0f ? 0 : 1;
            Path model = temp.resolve("spec-" + version + ".pmx");
            Files.write(model, createPmx(version, encoding, 0));
            JsonObject summary = JsonParser.parseString(PmxSemanticSummaryExtractor.extract(model, "fixture")).getAsJsonObject();
            assertEquals("ModelName", summary.get("modelName").getAsString());
            assertEquals("head", summary.getAsJsonObject("humanoidBones").get("HEAD").getAsString());
            assertTrue(summary.getAsJsonArray("unresolvedJoints").size() > 0);

            JsonObject material = summary.getAsJsonArray("materials").get(0).getAsJsonObject();
            assertEquals(0, material.get("index").getAsInt());
            assertEquals(4, material.get("verts").getAsInt());
            assertEquals(List.of("head", "arm1", "arm3"), strings(material.getAsJsonArray("topBones")));
            JsonObject chain = summary.getAsJsonArray("boneChains").get(0).getAsJsonObject();
            assertTrue(chain.get("sample").isJsonPrimitive() && chain.get("sample").getAsJsonPrimitive().isString());

            JsonArray morphs = summary.getAsJsonArray("morphs");
            assertEquals(0, morphs.get(0).getAsJsonObject().get("index").getAsInt());
            assertEquals(-1, morphs.get(1).getAsJsonObject().get("effectiveAlphaDelta").getAsFloat(), 0.0001f);
            assertEquals(-1, morphs.get(2).getAsJsonObject().getAsJsonArray("mats").get(0).getAsJsonObject().get("effectiveAlphaDelta").getAsFloat(), 0.0001f);
            assertEquals(-1, morphs.get(2).getAsJsonObject().getAsJsonArray("mats").get(1).getAsJsonObject().get("effectiveAlphaDelta").getAsFloat(), 0.0001f);
            assertEquals(1, morphs.get(2).getAsJsonObject().getAsJsonArray("mats").get(1).getAsJsonObject().get("op").getAsInt());
            assertTrue(summary.get("pmxSha256").getAsString().matches("[0-9a-f]{64}"));
            assertEquals(List.of("BoneMove", "AlphaZero", "AlphaMinusOne"), PmxSemanticSummaryExtractor.morphNames(model));
            assertTrue(PmxSemanticSummaryExtractor.extract(model, "fixture").getBytes(StandardCharsets.UTF_8).length <= 12_000);
        }
    }

    @Test void readsUnsignedSixteenBitVertexIndicesAndSanitizesControlCharacters() throws Exception {
        Path model = temp.resolve("large-index.pmx");
        Files.write(model, createPmx(2.1f, 1, 32_768));
        JsonObject summary = JsonParser.parseString(PmxSemanticSummaryExtractor.extract(model, "id\nwith\tcontrols")).getAsJsonObject();
        assertEquals("idwithcontrols", summary.get("modelId").getAsString());
        assertEquals("ModelName", summary.get("modelName").getAsString());
        assertEquals(4, summary.getAsJsonArray("materials").get(0).getAsJsonObject().get("verts").getAsInt());
        assertTrue(PmxSemanticSummaryExtractor.extract(model, "x").getBytes(StandardCharsets.UTF_8).length <= 12_000);
    }

    @Test void trimsLargeSummaryWhilePreservingRequiredIdentityAndHumanoidFields() throws Exception {
        Path model = temp.resolve("large-summary.pmx");
        Files.write(model, createPmx(2.1f, 1, 0, 1000));
        String json = PmxSemanticSummaryExtractor.extract(model, "large");
        JsonObject summary = JsonParser.parseString(json).getAsJsonObject();
        assertTrue(json.getBytes(StandardCharsets.UTF_8).length <= 12_000);
        assertTrue(summary.has("pmxSha256")); assertTrue(summary.has("humanoidBones")); assertTrue(summary.has("unresolvedJoints"));
        assertEquals(1003, PmxSemanticSummaryExtractor.morphNames(model).size());
    }

    @Test void parsesInstalledCommunityPmxFiles() throws Exception {
        Assumptions.assumeTrue(Files.isDirectory(REAL_MODELS), "Installed community model pack is unavailable");
        List<Path> expected = List.of(
                REAL_MODELS.resolve("博麗霊夢 ver3.00 · 触摸与战损/model.pmx"),
                REAL_MODELS.resolve("宝改-幽々子/宝改-幽々子.pmx"),
                REAL_MODELS.resolve("Miku Rabbit Hole R18 v1.0 by ShiroSythr/Rabbit Hole Hatsune Miku Bunny v1.0.pmx"),
                REAL_MODELS.resolve("Furina+R18[genshin+impact]/Furina R18 vr 1.10[Genshin Impact ].pmx"),
                REAL_MODELS.resolve("(魔)博麗霊夢/(魔)博麗 霊夢Ver1.22.pmx"));
        int parsed = 0;
        for (Path model : expected) {
            Assumptions.assumeTrue(Files.isRegularFile(model), "Expected installed model is missing: " + model);
            String json;
            try { json = PmxSemanticSummaryExtractor.extract(model, model.getParent().getFileName().toString()); }
            catch (Exception e) { throw new AssertionError("Failed community PMX: " + model, e); }
            JsonObject summary = JsonParser.parseString(json).getAsJsonObject();
            assertTrue(json.getBytes(StandardCharsets.UTF_8).length <= 12_000, model.toString());
            assertTrue(summary.has("pmxSha256"));
            assertTrue(summary.getAsJsonArray("materials").size() > 0);
            boolean hasUnderlay = false;
            for (var item : summary.getAsJsonArray("materials")) {
                JsonObject material = item.getAsJsonObject();
                if (!material.get("name").getAsString().matches("(?i).*(肌|身体|素体|^体$|^首$|^脚$|body|skin).*")
                        && material.get("verts").getAsInt() > 0) {
                    assertTrue(material.has("skinCov"), model.toString() + " " + material.get("name"));
                    assertTrue(material.has("inwardCov"), model.toString() + " " + material.get("name"));
                    assertTrue(material.has("hideSafe"), model.toString() + " " + material.get("name"));
                    hasUnderlay = true;
                }
            }
            assertTrue(hasUnderlay, model.toString());
            JsonArray topBones = summary.getAsJsonArray("materials").get(0).getAsJsonObject().getAsJsonArray("topBones");
            assertTrue(topBones.size() > 0, model.toString());
            System.out.printf("PMX_SMOKE path=%s bytes=%d firstTopBones=%s%n", model, json.getBytes(StandardCharsets.UTF_8).length, topBones);
            parsed++;
        }
        assertEquals(expected.size(), parsed);
    }

    private static List<String> strings(JsonArray array) {
        List<String> result = new ArrayList<>(); array.forEach(item -> result.add(item.getAsString())); return result;
    }

    private static byte[] createPmx(float version, int encoding, int highVertexIndex) throws Exception {
        return createPmx(version, encoding, highVertexIndex, 0);
    }

    private static byte[] createPmx(float version, int encoding, int highVertexIndex, int extraMorphs) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); DataOutputStream out = new DataOutputStream(bytes);
        le32(out, 0x20584d50); leFloat(out, version); out.writeByte(8); out.writeByte(encoding); out.writeByte(1);
        out.writeByte(2); out.writeByte(1); out.writeByte(1); out.writeByte(1); out.writeByte(1); out.writeByte(1);
        string(out, "Model\nName", encoding); string(out, "Test", encoding); string(out, "", encoding); string(out, "", encoding);
        int vertexCount = highVertexIndex == 0 ? 5 : highVertexIndex + 1;
        le32(out, vertexCount);
        for (int i = 0; i < vertexCount; i++) writeVertex(out, i, encoding, version);
        le32(out, 12);
        int[] face = {0, 1, 2, highVertexIndex == 0 ? 3 : highVertexIndex};
        for (int triangle = 0; triangle < 3; triangle++) for (int index : face) le16(out, index);
        le32(out, 0); // textures
        le32(out, 1); string(out, "Body", encoding); string(out, "Body", encoding);
        for (int i = 0; i < 16 + 12 + 4 + 12 + 1 + 16 + 4; i++) out.writeByte(0);
        out.writeByte(0); out.writeByte(0); out.writeByte(0); out.writeByte(0); out.writeByte(0); // texture, sphere, sphere mode, toon sharing, toon index
        string(out, "", encoding); le32(out, 12);
        le32(out, 5); // bones
        bone(out, "head", encoding, -1); bone(out, "arm1", encoding, 0); bone(out, "arm2", encoding, 0);
        bone(out, "arm3", encoding, 0); bone(out, "helper01", encoding, 0);
        le32(out, 3 + extraMorphs);
        morphHeader(out, "BoneMove", encoding, 2, 1);
        out.writeByte(1); for (int i = 0; i < 7; i++) leFloat(out, i == 6 ? 1 : 0);
        morphHeader(out, "AlphaZero", encoding, 8, 1);
        materialMorphItem(out, 0, 0, 0f);
        morphHeader(out, "AlphaMinusOne", encoding, 8, 2);
        materialMorphItem(out, 0, 0, 0f); materialMorphItem(out, 0, 1, -1f);
        for (int i = 0; i < extraMorphs; i++) {
            morphHeader(out, "ExtraMorph" + i, encoding, 1, 0);
        }
        le32(out, 0); // display frames
        le32(out, 0); // rigid bodies
        le32(out, 0); // joints
        if (version >= 2.1f) le32(out, 0); // soft bodies
        return bytes.toByteArray();
    }

    private static void writeVertex(DataOutputStream out, int index, int encoding, float version) throws Exception {
        for (int i = 0; i < 3; i++) leFloat(out, index == 0 ? 0 : index);
        for (int i = 0; i < 36; i++) out.writeByte(0); // normal, base UV, and one additional UV
        int kind = switch (index) { case 0 -> 0; case 1 -> 1; case 2 -> 2; case 3 -> 3; default -> 4; };
        if (kind == 4 && version < 2.1f) kind = 2;
        out.writeByte(kind);
        if (kind == 0) { out.writeByte(0); }
        else if (kind == 1) { out.writeByte(0); out.writeByte(1); leFloat(out, 0.75f); }
        else if (kind == 3) {
            out.writeByte(0); out.writeByte(1); leFloat(out, 0.25f);
            for (int j = 0; j < 9; j++) leFloat(out, 0);
        } else {
            out.writeByte(0); out.writeByte(1); out.writeByte(2); out.writeByte(3);
            for (float weight : new float[]{0.4f, 0.1f, 0.2f, 0.3f}) leFloat(out, weight);
        }
        leFloat(out, 1);
    }

    private static void bone(DataOutputStream out, String name, int encoding, int parent) throws Exception {
        string(out, name, encoding); string(out, name, encoding);
        leFloat(out, 0); leFloat(out, 1); leFloat(out, 0); out.writeByte(parent); le32(out, 0); le16(out, 0);
        leFloat(out, 0); leFloat(out, 1); leFloat(out, 0);
    }

    private static void morphHeader(DataOutputStream out, String name, int encoding, int kind, int itemCount) throws Exception {
        string(out, name, encoding); string(out, name, encoding); out.writeByte(0); out.writeByte(kind); le32(out, itemCount);
    }

    private static void materialMorphItem(DataOutputStream out, int material, int operation, float alpha) throws Exception {
        out.writeByte(material); out.writeByte(operation);
        leFloat(out, 0); leFloat(out, 0); leFloat(out, 0); leFloat(out, alpha);
        for (int i = 0; i < 48; i++) out.writeByte(0); // Specular, power, ambient, edge color, and edge size.
        for (int i = 0; i < 48; i++) out.writeByte(0); // Texture, sphere, and toon tint.
    }

    private static void string(DataOutputStream out, String value, int encoding) throws Exception {
        byte[] data = value.getBytes(encoding == 0 ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_8);
        le32(out, data.length); out.write(data);
    }
    private static void le16(DataOutputStream out, int value) throws Exception { out.writeByte(value & 255); out.writeByte((value >>> 8) & 255); }
    private static void le32(DataOutputStream out, int value) throws Exception { out.writeInt(Integer.reverseBytes(value)); }
    private static void leFloat(DataOutputStream out, float value) throws Exception { le32(out, Float.floatToIntBits(value)); }
}
