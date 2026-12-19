package com.shiroha.mmdskin.ui.selector.adapter;

import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class DefaultModelSelectionGatewayTest {
    @Test void localLabelsKeepOriginalSearchTextAndSelectionIdentity(@TempDir Path dir) throws Exception {
        var file = dir.resolve("model_labels.local.json");
        var model = new ModelCatalogEntry("id", "folder", "folder/main.pmx", "main.pmx", false, false, 10);
        assertTrue(DefaultModelSelectionGateway.readLabels(file).isEmpty());
        Files.writeString(file, """
                {"id":"  [Wardrobe] Blue  ","other":false,"empty":" "}
                """);
        var labels = DefaultModelSelectionGateway.readLabels(file);
        assertEquals(1,labels.size());
        var option = DefaultModelSelectionGateway.option(model,labels);
        assertEquals("id",option.id());
        assertEquals("[Wardrobe] Blue · folder / main.pmx",option.displayName());
        Files.writeString(file,"{");
        assertEquals("folder / main.pmx",DefaultModelSelectionGateway.option(model,
                DefaultModelSelectionGateway.readLabels(file)).displayName());
    }
}
