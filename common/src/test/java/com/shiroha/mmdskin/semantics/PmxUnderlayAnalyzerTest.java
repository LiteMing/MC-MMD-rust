package com.shiroha.mmdskin.semantics;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PmxUnderlayAnalyzerTest {
    private static final Path ENTITY_PLAYER_DIR = Path.of("D:/.Minecraft/mchxx/.minecraft/versions/归家之梦ReSt/3d-skin/EntityPlayer");

    @Test void solidSkinBacksAnOuterCoat() {
        var mesh = cylinder(false, false, false);
        var result = analyze(mesh, List.of("肌", "coat", "accessory"), List.of(0, 1, 2));
        assertTrue(result.get("coat").hideSafe(), result.toString());
    }

    @Test void deletedChestProducesAContiguousHollowCoreGap() {
        var mesh = cylinder(true, false, false);
        var result = analyze(mesh, List.of("肌", "coat", "accessory"), List.of(0, 1, 2));
        assertFalse(result.get("coat").hideSafe(), result.toString());
        assertTrue(result.get("coat").hollowGap() >= 0.80f, result.toString());
    }

    @Test void coPlanarHollowCoatsCannotBackEachOther() {
        var mesh = coPlanarCoats();
        var result = analyze(mesh, List.of("coatA", "coatB", "accessory"), List.of(0, 1, 2));
        assertFalse(result.get("coatA").hideSafe(), result.toString());
        assertFalse(result.get("coatB").hideSafe(), result.toString());
    }

    @Test void headwearMayBeBackedByTheHeadMesh() {
        var mesh = cylinder(false, false, true);
        var result = analyze(mesh, List.of("肌", "hat", "accessory"), List.of(0, 1, 2));
        assertTrue(result.get("hat").hideSafe(), result.toString());
    }

    @Test void calibratesNamedMaterialsInInstalledCommunityModels() throws Exception {
        Assumptions.assumeTrue(Files.isDirectory(ENTITY_PLAYER_DIR));
        assertModel("宝改-幽々子", "宝改-幽々子.pmx", Map.ofEntries(
                Map.entry("帯1", true), Map.entry("帯2", true), Map.entry("帯フリル2", true),
                Map.entry("スカート1", true), Map.entry("スカート2", true), Map.entry("スカート3", true),
                Map.entry("スカート4", true), Map.entry("スカート5", true), Map.entry("後ろ髪1", true),
                Map.entry("中髪1", true), Map.entry("Dreamcast", true), Map.entry("着物", false)));
        assertModel("宝改-早苗", "宝改-早苗.pmx", Map.of("cloth", true, "skirt", true, "Sode", true));
        assertModel("宝改-妹紅", "宝改-妹紅.pmx", Map.of("シャツ", false, "もんぺ", false));
        dumpModel("宝改-靈夢");
        for (String folder : List.of("博麗霊夢 ver3.00 · 触摸与战损", "博麗霊夢r18·衣装迁移")) {
            Path pmx = firstPmx(folder);
            var materials = summary(pmx).getAsJsonArray("materials");
            for (String name : List.of("外褂", "红外裙", "白内裙", "头饰")) assertMaterial(materials, name, true, pmx);
        }
    }

    private static void assertModel(String folder, String file, Map<String, Boolean> expected) throws Exception {
        Path pmx = ENTITY_PLAYER_DIR.resolve(folder).resolve(file);
        if (!Files.isRegularFile(pmx)) pmx = firstPmx(folder);
        var materials = summary(pmx).getAsJsonArray("materials");
        for (var entry : expected.entrySet()) assertMaterial(materials, entry.getKey(), entry.getValue(), pmx);
    }

    private static void assertMaterial(com.google.gson.JsonArray materials, String name, boolean safe, Path pmx) {
        boolean found = false;
        for (var item : materials) {
            JsonObject material = item.getAsJsonObject();
            if (!name.equals(material.get("name").getAsString())) continue;
            found = true;
            System.out.printf("UNDERLAY model=%s material=%s skinCov=%.2f inwardCov=%.2f hollowGap=%.2f hollowCoreSliceRatio=%.2f hideSafe=%s%n",
                    pmx.getParent().getFileName(), name, material.get("skinCov").getAsFloat(),
                    material.get("inwardCov").getAsFloat(), material.has("hollowGap") ? material.get("hollowGap").getAsFloat() : 0f,
                    material.has("hollowCoreSliceRatio") ? material.get("hollowCoreSliceRatio").getAsFloat() : 0f,
                    material.get("hideSafe").getAsBoolean());
            assertEquals(safe, material.get("hideSafe").getAsBoolean(), pmx + " material=" + name);
        }
        assertTrue(found, pmx + " lacks material " + name + " available=" + java.util.stream.StreamSupport.stream(materials.spliterator(), false).map(item -> item.getAsJsonObject().get("name").getAsString()).toList());
    }

    private static JsonObject summary(Path pmx) throws Exception {
        return JsonParser.parseString(PmxSemanticSummaryExtractor.extract(pmx, pmx.getParent().getFileName().toString())).getAsJsonObject();
    }

    private static void dumpModel(String folder) throws Exception {
        try (var files = Files.walk(ENTITY_PLAYER_DIR.resolve(folder))) {
        for (Path pmx : files.filter(path -> Files.isRegularFile(path) && path.toString().toLowerCase().endsWith(".pmx")).toList()) {
        for (var item : summary(pmx).getAsJsonArray("materials")) {
            var material = item.getAsJsonObject();
            if (!material.has("hideSafe")) continue;
            System.out.printf("UNDERLAY_ALL model=%s material=%s minY=%.2f maxY=%.2f skinCov=%.2f inwardCov=%.2f hollowGap=%.2f hollowCoreSliceRatio=%.2f hideSafe=%s%n",
                    folder + "[" + pmx.getFileName() + "]", material.get("name").getAsString(),
                    material.get("minY").getAsFloat(), material.get("maxY").getAsFloat(), material.get("skinCov").getAsFloat(),
                    material.get("inwardCov").getAsFloat(), material.get("hollowGap").getAsFloat(),
                    material.get("hollowCoreSliceRatio").getAsFloat(), material.get("hideSafe").getAsBoolean());
        }
        }
        }
    }

    private static Path firstPmx(String folder) throws Exception {
        try (var files = Files.walk(ENTITY_PLAYER_DIR.resolve(folder))) {
            return files.filter(path -> Files.isRegularFile(path) && path.toString().toLowerCase().endsWith(".pmx")).findFirst()
                    .orElseThrow(() -> new AssertionError("No PMX file under " + folder));
        }
    }

    private record Mesh(List<float[]> vertices, List<Integer> indices, List<Integer> counts) {}

    private static Map<String, PmxUnderlayAnalyzer.Result> analyze(Mesh mesh, List<String> names, List<Integer> order) {
        List<Integer> faceCounts = order.stream().map(mesh.counts()::get).toList();
        return PmxUnderlayAnalyzer.analyze(mesh.vertices(), mesh.indices(), names, faceCounts, Set.of());
    }

    private static Mesh cylinder(boolean hollowChest, boolean twoCoats, boolean hat) {
        var vertices = new ArrayList<float[]>(); var indices = new ArrayList<Integer>(); var counts = new ArrayList<Integer>();
        addShell(vertices, indices, counts, 0.60f, 0, 6, hollowChest, 0);
        addShell(vertices, indices, counts, 0.82f, 0, 6, false, 1);
        if (twoCoats) addShell(vertices, indices, counts, 0.82f, 0, 6, false, 2);
        else if (hat) {
            addShell(vertices, indices, counts, 0.30f, 5, 6, false, 0);
            addShell(vertices, indices, counts, 0.45f, 5, 6, false, 1);
        } else addShell(vertices, indices, counts, 2.5f, 0, 0, false, 2);
        return new Mesh(vertices, indices, counts);
    }

    private static Mesh coPlanarCoats() {
        var vertices = new ArrayList<float[]>(); var indices = new ArrayList<Integer>(); var counts = new ArrayList<Integer>();
        addShell(vertices, indices, counts, 0.82f, 0, 6, false, 1);
        addShell(vertices, indices, counts, 0.82f, 0, 6, false, 2);
        counts.add(0);
        return new Mesh(vertices, indices, counts);
    }

    private static void addShell(List<float[]> vertices, List<Integer> indices, List<Integer> counts,
            float radius, int startY, int endY, boolean omitChest, int material) {
        int before = indices.size();
        if (endY <= startY) { counts.add(0); return; }
        int rows = (endY - startY) * 5;
        int base = vertices.size();
        for (int row = 0; row <= rows; row++) {
            float y = startY + row / 5f;
            for (int sector = 0; sector < 16; sector++) {
                double a = sector * Math.PI * 2 / 16;
                vertices.add(new float[]{(float)Math.cos(a) * radius, y, (float)Math.sin(a) * radius});
            }
        }
        for (int row = 0; row < rows; row++) {
            float middle = startY + (row + .5f) / 5f;
            if (omitChest && middle >= 2.0f && middle <= 4.6f) continue;
            for (int sector = 0; sector < 16; sector++) {
                int next = (sector + 1) % 16, a = base + row * 16 + sector, b = base + row * 16 + next;
                int c = base + (row + 1) * 16 + sector, d = base + (row + 1) * 16 + next;
                indices.add(a); indices.add(c); indices.add(b); indices.add(b); indices.add(c); indices.add(d);
            }
        }
        counts.add(indices.size() - before);
    }
}
