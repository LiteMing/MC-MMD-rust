package com.shiroha.mmdskin;

import com.shiroha.mmdskin.config.PathConstants;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

final class MmdClientResourceBootstrap {
    private static final String MOTION_ASSETS = "/assets/mmdskin/default_anim/";
    private static final String[] DEFAULT_ANIM_FILES = {
            "Drink.vmd", "crawl.vmd", "die.vmd", "fly.vmd", "elytraFly.vmd", "idle.vmd", "idle_battle.vmd",
            "itemActive_minecraft.bow_Left_using.vmd", "itemActive_minecraft.iron_sword_Right_swinging.vmd",
            "itemActive_minecraft.shield_Left_using.vmd", "itemActive_minecraft.shield_Right_using.vmd",
            "itemActive_minecraft.trident_Left_using.vmd", "itemActive_minecraft.trident_Right_using.vmd",
            "itemActive_minecraft.trident_Left_swinging.vmd", "itemActive_minecraft.trident_Right_swinging.vmd",
            "itemSwingLeft.vmd", "itemSwingRight.vmd", "swordSwingLeft.vmd", "swordSwingRight.vmd",
            "axeSwingLeft.vmd", "axeSwingRight.vmd", "pickaxeSwingLeft.vmd", "pickaxeSwingRight.vmd",
            "shovelSwingLeft.vmd", "shovelSwingRight.vmd", "hoeSwingLeft.vmd", "hoeSwingRight.vmd",
            "shieldSwingLeft.vmd", "shieldSwingRight.vmd",
            "lieDown.vmd", "onClimbable.vmd", "onClimbableDown.vmd", "onClimbableUp.vmd",
            "onHorse.vmd", "ride.vmd", "sleep.vmd", "sneak.vmd",
            "sprint.vmd", "swim.vmd", "swingLeft.vmd", "swingRight.vmd", "walk.vmd",
            "air.vmd", "jump.vmd", "land.vmd", "sneakIdle.vmd", "sneakWalk.vmd", "wave.vmd",
            "blockLeft.vmd", "blockRight.vmd", "bowLeft.vmd", "bowRight.vmd",
            "crossbowLeft.vmd", "crossbowRight.vmd", "drinkLeft.vmd", "drinkRight.vmd",
            "eatLeft.vmd", "eatRight.vmd", "holdLeft.vmd", "holdRight.vmd", "carryLeft.vmd", "carryRight.vmd",
            "readyLeft.vmd", "readyRight.vmd", "shieldReadyLeft.vmd", "shieldReadyRight.vmd",
            "rangedCarryLeft.vmd", "rangedCarryRight.vmd", "polearmCarryLeft.vmd", "polearmCarryRight.vmd",
            "spearLeft.vmd", "spearRight.vmd", "strikeLeft.vmd", "strikeRight.vmd",
            "gaitWalkNorth.vmd", "gaitWalkNorthEast.vmd", "gaitWalkEast.vmd", "gaitWalkSouthEast.vmd",
            "gaitWalkSouth.vmd", "gaitWalkSouthWest.vmd", "gaitWalkWest.vmd", "gaitWalkNorthWest.vmd",
            "gaitRunNorth.vmd", "gaitRunNorthEast.vmd", "gaitRunEast.vmd", "gaitRunSouthEast.vmd",
            "gaitRunSouth.vmd", "gaitRunSouthWest.vmd", "gaitRunWest.vmd", "gaitRunNorthWest.vmd",
            "talk_explain.vmd", "talk_left.vmd", "talk_both.vmd", "talk_think.vmd", "talk_emphatic.vmd"
    };

    private MmdClientResourceBootstrap() {
    }

    static void initialize() {
        check3DSkinFolder();
        extractDefaultAnimIfNeeded();
        ensureEntityPlayerDirectory();
    }

    private static void ensureEntityPlayerDirectory() {
        PathConstants.ensureDirectoryExists(PathConstants.getEntityPlayerDir());
        PathConstants.ensureDirectoryExists(PathConstants.getCustomAnimDir());
        PathConstants.ensureDirectoryExists(PathConstants.getCustomMorphDir());
        PathConstants.ensureDirectoryExists(PathConstants.getDefaultMorphDir());
        PathConstants.ensureDirectoryExists(PathConstants.getSceneModelDir());
        PathConstants.ensureDirectoryExists(PathConstants.getEquipmentDir());
    }

    private static void extractDefaultAnimIfNeeded() {
        File defaultAnimDir = PathConstants.getDefaultAnimDir();
        PathConstants.ensureDirectoryExists(defaultAnimDir);

        Map<String, Set<String>> replaced = loadReplacedMotionHashes();
        for (String fileName : DEFAULT_ANIM_FILES) {
            Path target = defaultAnimDir.toPath().resolve(fileName);
            try {
                Set<String> oldHashes = replaced.get(fileName);
                if (!shouldExtractMotion(target, oldHashes)) continue;
                try (InputStream motion = MmdSkinClient.class.getResourceAsStream(MOTION_ASSETS + fileName)) {
                    if (motion == null) continue;
                    Path pending = Files.createTempFile(target.getParent(), ".mmdskin-", ".vmd");
                    try {
                        Files.copy(motion, pending, StandardCopyOption.REPLACE_EXISTING);
                        if (shouldExtractMotion(target, oldHashes)) {
                            Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                            MmdSkinClient.logger.info("Installed stock animation {}", fileName);
                        }
                    } finally {
                        Files.deleteIfExists(pending);
                    }
                }
            } catch (IOException e) {
                MmdSkinClient.logger.warn("Could not install stock animation {}", fileName, e);
            }
        }
    }

    static boolean shouldExtractMotion(Path target, Set<String> oldHashes) throws IOException {
        if (Files.notExists(target)) return true;
        if (oldHashes == null || !Files.isRegularFile(target)) return false;
        try (var data = new DigestInputStream(Files.newInputStream(target), MessageDigest.getInstance("SHA-256"))) {
            data.transferTo(OutputStream.nullOutputStream());
            return oldHashes.contains(HexFormat.of().formatHex(data.getMessageDigest().digest()));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static Map<String, Set<String>> loadReplacedMotionHashes() {
        InputStream resource = MmdSkinClient.class.getResourceAsStream(MOTION_ASSETS + "replaced-vmd.sha256");
        if (resource == null) return Map.of();
        Map<String, Set<String>> hashes = new HashMap<>();
        try (var reader = new BufferedReader(new InputStreamReader(resource, StandardCharsets.US_ASCII))) {
            for (String line; (line = reader.readLine()) != null; ) {
                String[] fields = line.split(" ", 2);
                if (fields.length == 2 && fields[1].matches("[0-9a-f]{64}")) {
                    hashes.computeIfAbsent(fields[0], name -> new HashSet<>()).add(fields[1]);
                }
            }
            return hashes;
        } catch (IOException e) {
            MmdSkinClient.logger.warn("Could not read previous stock animation hashes", e);
            return Map.of();
        }
    }

    private static void check3DSkinFolder() {
        PathConstants.ensureDirectoryExists(PathConstants.getSkinRootDir());
    }
}
