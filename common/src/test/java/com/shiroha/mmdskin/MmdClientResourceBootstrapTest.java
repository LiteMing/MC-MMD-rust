package com.shiroha.mmdskin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MmdClientResourceBootstrapTest {
    @Test
    void replacesOnlyRecognizedStockMotions(@TempDir Path folder) throws Exception {
        Path motion = folder.resolve("jump.vmd");
        byte[] oldStock = {1, 4};
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(oldStock));
        Set<String> hashes = Set.of(hash);
        assertTrue(MmdClientResourceBootstrap.shouldExtractMotion(motion, hashes));
        Files.write(motion, oldStock);
        assertTrue(MmdClientResourceBootstrap.shouldExtractMotion(motion, hashes));
        assertFalse(MmdClientResourceBootstrap.shouldExtractMotion(motion, null));
        Files.write(motion, new byte[]{2, 5});
        assertFalse(MmdClientResourceBootstrap.shouldExtractMotion(motion, hashes));
    }
}
