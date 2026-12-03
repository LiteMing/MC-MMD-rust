package com.shiroha.mmdskin.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class StagePackMotionTest {
    @Test
    void findsNestedVariantsAndStartsOneBodyWithAnOptionalExpression(@TempDir Path root) throws Exception {
        Path pack = Files.createDirectories(root.resolve("dance"));
        for (String name : List.of("body.vmd", "tda/body.vmd", "face.vmd", "cameras/view.vmd")) {
            Path file = pack.resolve(name);
            Files.createDirectories(file.getParent());
            Files.createFile(file);
        }
        StagePack stage = StagePack.scan(root.toFile(), path -> new boolean[] {
                path.endsWith("view.vmd"), path.endsWith("body.vmd"), !path.endsWith("view.vmd")}).get(0);
        assertEquals(4, stage.getVmdFiles().size());
        assertEquals(List.of("body.vmd"), names(stage.selectMotion(null, null)));
        assertEquals(List.of("tda/body.vmd", "face.vmd"), names(stage.selectMotion("tda/body.vmd", "face.vmd")));
        assertEquals(List.of("body.vmd"), names(stage.selectMotion("body.vmd", "tda/body.vmd")));
        assertTrue(stage.selectMotion("gone.vmd", "face.vmd").isEmpty());
    }

    private static List<String> names(List<StagePack.VmdFileInfo> clips) {
        return clips.stream().map(file -> file.name).toList();
    }
}
