package com.shiroha.mmdskin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MmdClientResourceBootstrapTest {
    @Test
    void whitelistsLegacyReStMotionsIncludingTheOpenMouthIdle() {
        Map<String, Set<String>> hashes = MmdClientResourceBootstrap.loadReplacedMotionHashes();

        assertTrue(hashes.get("idle.vmd").contains("7ea919ea72021cd88c4eb0c52f09e080315bae0da9c4201118c64c8b3f593162"));
        assertTrue(hashes.get("idle.vmd").contains("6a938972c44d4128ec0087275c3925e7f7232ef600f803c835b5c523d4c57f75"));
        assertTrue(hashes.get("jump.vmd").contains("fd1069ec93b574d91419419c87ccfbc2d5300bf2cccc90f60ba1632531fa2ece"));
        assertTrue(hashes.get("air.vmd").contains("4df8a8bedd7fcc7d34d55aff6b7c518888bc5f1726df940eee3cf001bc6cd931"));
    }

    @Test
    void upgradesThePreviousBattleAndReadyPoses() {
        var hashes = MmdClientResourceBootstrap.loadReplacedMotionHashes();
        assertTrue(hashes.get("idle_battle.vmd").contains("5158d86f092dd5ae719afc8722fa15973fee079e544a6a48263d7911c9b4aa85"));
        assertTrue(hashes.get("readyRight.vmd").contains("ea76372be23e87d10e92dde7196de0539d235053bae79bd77b62906d9429552b"));
        assertTrue(hashes.get("readyLeft.vmd").contains("91d560df2ca11d3681033ab928b2b7aa98ff7372bcb6bd5c766a755177c39e4d"));
    }

    @Test
    void upgradesThePreviousPackagedSwingAndSneakMotions() {
        var hashes = MmdClientResourceBootstrap.loadReplacedMotionHashes();
        assertTrue(hashes.get("sneak.vmd").contains("47adb3d1e56fba17b292e5b8dfacb3b0dfb00e8ca90637b969174f2731cc4d2e"));
        assertTrue(hashes.get("swingRight.vmd").contains("73c3ed23302f75ab54e95278258a837d1234cf3d4aa82aec1df29ccc1c09cd90"));
        assertTrue(hashes.get("itemActive_minecraft.iron_sword_Right_swinging.vmd")
                .contains("7c7d66093c502513b88a41e4e4f63b428316b7a8ec183b6d13f0474f22e64331"));
    }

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
