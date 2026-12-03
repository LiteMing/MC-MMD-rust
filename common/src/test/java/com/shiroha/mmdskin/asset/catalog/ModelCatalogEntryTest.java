package com.shiroha.mmdskin.asset.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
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

    private File createFile(String name, int length) throws Exception {
        return createFile(temporaryDirectory, name, length);
    }

    private File createFile(File directory, String name, int length) throws Exception {
        File file = new File(directory, name);
        Files.write(file.toPath(), new byte[length]);
        return file;
    }
}
