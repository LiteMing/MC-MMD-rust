package com.shiroha.mmdskin.asset.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

import com.shiroha.mmdskin.config.PathConstants;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelCatalogEntryTest {
    @TempDir
    File temporaryDirectory;

    @Test
    void prefersNamedModelThenFolderMatchThenLargestFile() throws Exception {
        File model = createFile("model.pmx", 100);
        File folderMatch = createFile("Yuyuko.pmx", 200);
        File prop = createFile("folding_fan.pmx", 900);
        File secondary = createFile("Secondary.pmx", 800);

        assertEquals(model, ModelCatalogEntry.findPreferredModel(
                new File[]{folderMatch, prop, model}, "Yuyuko"));
        assertEquals(folderMatch, ModelCatalogEntry.findPreferredModel(
                new File[]{folderMatch, prop}, "Yuyuko"));
        assertEquals(secondary, ModelCatalogEntry.findPreferredModel(
                new File[]{folderMatch, prop, secondary}, "NoNameMatch"));
    }

    @Test
    void prefersFolderNamePrefixAndGenericNameForSameSizeVariants() throws Exception {
        File demonVariant = createFile("(魔)博麗 霊夢Ver1.22.pmx", 700);
        File ghostVariant = createFile("(鬼)博麗 霊夢Ver1.22.pmx", 700);
        File shinyVariant = createFile("YYB Miku (Shiny).pmx", 900);
        File genericModel = createFile("YYB Miku.pmx", 900);
        File genericFolderMatch = createFile("YYB Hatsune Miku_Default.pmx", 900);

        assertEquals(demonVariant, ModelCatalogEntry.findPreferredModel(
                new File[]{ghostVariant, demonVariant}, "(魔)博麗霊夢"));
        assertEquals(genericFolderMatch, ModelCatalogEntry.findPreferredModel(
                new File[]{shinyVariant, genericModel, genericFolderMatch}, "YYB Hatsune Miku_Default"));
    }

    @Test
    void siblingEquipmentKeyIsNamespacedAwayFromEquipmentFolderNames() {
        String key = ModelCatalogEntry.siblingEquipmentKey("Yuyuko", "folding fan.pmx");

        assertEquals("@sibling:Yuyuko/folding fan.pmx", key);
        assertNotEquals("Yuyuko", key);
    }

    @Test
    void recognizesSmallOrNamedPropsWithoutTreatingSimilarSizedVariantsAsProps() throws Exception {
        File main = createFile("character.pmx", 1000);
        File smallProp = createFile("accessory.pmx", 100);
        File variant = createFile("character_alt.pmx", 900);
        File namedProp = createFile("Gungnir Staff.pmx", 850);

        org.junit.jupiter.api.Assertions.assertTrue(ModelCatalogEntry.isLikelyPropFile(smallProp, main));
        org.junit.jupiter.api.Assertions.assertTrue(ModelCatalogEntry.isLikelyPropFile(namedProp, main));
        org.junit.jupiter.api.Assertions.assertFalse(ModelCatalogEntry.isLikelyPropFile(variant, main));
    }

    @Test
    void indexesDistinctPmxVariantsByTheirDifferingFilenameParts() throws Exception {
        File folder = new File(temporaryDirectory, "Marisa");
        assertTrue(folder.mkdir());
        createFile(folder, "霧雨 魔理沙【和風メイド　黒　『袴ショート)】ver1.01.pmx", 700);
        createFile(folder, "霧雨 魔理沙【和風メイド　黒　『袴セミショート』】ver1.01.pmx", 700);
        createFile(folder, "霧雨 魔理沙【和風メイド　梅桜　『袴ショート)】ver1.01.pmx", 700);
        createFile(folder, "霧雨 魔理沙【和風メイド　梅桜　『袴セミショート』】ver1.01.pmx", 700);
        createFile(folder, "霧雨 魔理沙【香霖堂衣装】ver1.01.pmx", 700);
        createFile(folder, "霧雨 魔理沙【香霖堂衣装アレンジ】ver1.01.pmx", 700);

        var entries = ModelCatalogEntry.scanModelFolderEntries(folder);

        assertEquals(6, entries.size());
        assertEquals(6, entries.stream().map(ModelCatalogEntry::getDisplayName).distinct().count());
        assertEquals("Marisa", entries.stream().filter(entry -> entry.getFolderName().equals("Marisa"))
                .findFirst().orElseThrow().getFolderName());
        assertTrue(entries.stream().filter(entry -> !entry.getFolderName().equals("Marisa"))
                .allMatch(entry -> entry.getFolderName().startsWith("@pmx_")));
    }

    @Test
    void looksUpPartsPmxWithItsNamespacedKeyAndOriginalMetadata() throws Exception {
        var folder = Files.createDirectories(temporaryDirectory.toPath().resolve("部件库/道具/御幣"));
        var model = Files.write(folder.resolve("model.pmx"), new byte[36]);
        Files.createFile(folder.resolve("other.pmd"));

        try (var paths = mockStatic(PathConstants.class)) {
            paths.when(PathConstants::getSkinRootDir).thenReturn(temporaryDirectory);
            var entry = ModelCatalogEntry.findEquipment("@parts:道具/御幣");

            assertNotNull(entry);
            assertEquals("@parts:道具/御幣", entry.getFolderName());
            assertEquals(folder.toRealPath().toString(), entry.getFolderPath());
            assertEquals(model.toRealPath().toString(), entry.getModelFilePath());
            assertEquals("model.pmx", entry.getModelFileName());
            assertEquals("PMX", entry.getFormatDescription());
            assertEquals(36, entry.getFileSize());
        }
    }

    @Test
    void rejectsInvalidPartsReferencesAndNonPmxFolders() throws Exception {
        var root = temporaryDirectory.toPath();
        Files.createFile(Files.createDirectories(root.resolve("Outside")).resolve("model.pmx"));
        Files.createFile(Files.createDirectories(root.resolve("部件库/group/valid")).resolve("model.pmx"));
        Files.createFile(Files.createDirectories(root.resolve("部件库/group/pmd")).resolve("model.pmd"));
        Files.createFile(Files.createDirectories(root.resolve("部件库/group/vrm")).resolve("model.vrm"));
        try (var paths = mockStatic(PathConstants.class)) {
            paths.when(PathConstants::getSkinRootDir).thenReturn(temporaryDirectory);
            for (String reference : List.of("", "/group/valid", "group/valid/", "group//valid", "group/./valid",
                    "../Outside", "group/valid/../valid", "group\\valid", "group/\u0001valid", "C:/group/valid",
                    "group/valid/model.pmx", "group/missing", "group/pmd", "group/vrm")) {
                assertNull(ModelCatalogEntry.findEquipment("@parts:" + reference), reference);
            }
            for (char invalid : ":*?\"<>|".toCharArray()) {
                assertNull(ModelCatalogEntry.findEquipment("@parts:group/val" + invalid + "id"));
            }
            assertNull(ModelCatalogEntry.findEquipment("@parts:" + root.resolve("Outside")));
        }
    }

    @Test
    void listsTwoLevelPartsInOrderAlongsideExistingEquipment() throws Exception {
        var root = temporaryDirectory.toPath();
        var equipment = Files.createDirectory(root.resolve("Equipment"));
        Files.createFile(Files.createDirectory(equipment.resolve("Fan")).resolve("model.pmx"));
        try (var paths = mockStatic(PathConstants.class)) {
            paths.when(PathConstants::getSkinRootDir).thenReturn(temporaryDirectory);
            paths.when(PathConstants::getEquipmentDir).thenReturn(equipment.toFile());
            assertEquals(List.of(new ModelCatalogEntry.EquipmentAsset("Fan", "Fan / model.pmx")),
                    ModelCatalogEntry.equipmentAssetsForModel(null));

            var parts = Files.createDirectory(root.resolve("部件库"));
            for (String name : List.of("Zebra/Blade", "Accessories/zFan", "Accessories/Apple", "Loose")) {
                Files.createFile(Files.createDirectories(parts.resolve(name)).resolve("model.pmx"));
            }
            Files.createFile(Files.createDirectories(parts.resolve("Accessories/PMD")).resolve("model.pmd"));
            Files.createFile(Files.createDirectories(parts.resolve("Accessories/Nested/Leaf")).resolve("model.pmx"));

            var assets = ModelCatalogEntry.equipmentAssetsForModel(null);
            assertEquals(List.of("Fan", "@parts:Accessories/Apple", "@parts:Accessories/zFan", "@parts:Zebra/Blade"),
                    assets.stream().map(ModelCatalogEntry.EquipmentAsset::key).toList());
            assertEquals("Accessories/Apple / model.pmx", assets.get(1).displayName());
            assertTrue(assets.stream().allMatch(asset -> ModelCatalogEntry.findEquipment(asset.key()) != null));
        }
    }

    private File createFile(String name, int length) throws Exception {
        return createFile(temporaryDirectory, name, length);
    }

    private File createFile(File directory, String name, int length) throws Exception {
        File file = new File(directory, name);
        Files.write(file.toPath(), new byte[length]);
        return file;
    }
}
