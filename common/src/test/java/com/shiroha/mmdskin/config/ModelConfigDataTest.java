/* 文件职责：验证模型独立配置的归一化和防御性复制。 */
package com.shiroha.mmdskin.config;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotSame;

class ModelConfigDataTest {

    @Test
    void shouldNormalizeOutOfRangeValuesAndHiddenMaterials() {
        ModelConfigData config = new ModelConfigData();
        config.eyeMaxAngle = Float.NaN;
        config.modelScale = 100.0f;
        config.heldItemScale = -1.0f;
        config.hiddenMaterials = new HashSet<>(Set.of(-2, 3));

        ModelConfigData normalized = config.normalizedCopy();

        assertEquals(ModelConfigData.DEFAULT_EYE_MAX_ANGLE, normalized.eyeMaxAngle);
        assertEquals(ModelConfigData.MAX_MODEL_SCALE, normalized.modelScale);
        assertEquals(ModelConfigData.MIN_HELD_ITEM_SCALE, normalized.heldItemScale);
        assertEquals(Set.of(3), normalized.hiddenMaterials);
    }

    @Test
    void shouldCopyHiddenMaterialsDefensively() {
        ModelConfigData config = new ModelConfigData();
        config.hiddenMaterials.add(7);

        ModelConfigData copied = config.copy();
        copied.hiddenMaterials.add(9);

        assertNotSame(config.hiddenMaterials, copied.hiddenMaterials);
        assertEquals(Set.of(7), config.hiddenMaterials);
        assertEquals(Set.of(7, 9), copied.hiddenMaterials);
    }

    @Test
    void normalPullReturnsToPhysicsAndCanLaterBePinnedAtItsReleasePose(@TempDir Path directory) {
        var release = new ModelConfigData.ArrangementAnchor(2f, 4f, 1f, 0f, 0f, 0f, 1f);
        var config = new ModelConfigData();
        var stroke = new ModelConfigData.ClayStroke("sleeve", 1f, 0f, 0f, 1f,
                ModelConfigData.ClayStroke.LINKED_PULL | ModelConfigData.ClayStroke.COLLISION);
        assertFalse(stroke.holdsPose());
        config.clayStrokes.add(stroke.withReleasedPose(release));
        var file = directory.resolve("model.json").toFile();
        config.save(file);
        var restored = ModelConfigData.load(file).clayStrokes.get(0);
        assertFalse(restored.holdsPose());
        assertEquals(release, restored.releasedPose());
        var pinned = restored.toggle(ModelConfigData.ClayStroke.LOCK_POSITION, restored.releasedPose());
        assertTrue(pinned.holdsPose());
        assertEquals(release, pinned.anchor());
        assertFalse(pinned.toggle(ModelConfigData.ClayStroke.LOCK_POSITION, null).holdsPose());
        var direction = restored.toggle(ModelConfigData.ClayStroke.LOCK_DIRECTION, release);
        assertTrue(direction.holdsPose());
        assertFalse(direction.withStrength(0).holdsPose());
        assertTrue(stroke.toggle(ModelConfigData.ClayStroke.STRETCH, null).holdsPose());
    }

    @Test
    void loadsPreviousClayAsStretchAndSavesIndividualPoseLocks(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("model.json");
        java.nio.file.Files.writeString(file, """
                {"clayStrokes":[{"bone":"sleeve","x":1,"y":0,"z":0,"strength":1}]}
                """);
        var model = ModelConfigData.load(file.toFile());
        assertEquals(ModelConfigData.ClayStroke.STRETCH, model.clayStrokes.get(0).flags());

        var config = new ModelConfigData.ClayStroke("sleeve", 2f, 0f, 0f, 1f,
                ModelConfigData.ClayStroke.COLLISION | ModelConfigData.ClayStroke.LINKED_PULL, 1.5f, 0.8f, 0f, 1f, 2f);
        var first = new ModelConfigData.ArrangementAnchor(1, 2, 3, 0, 0, 0, 1);
        var second = new ModelConfigData.ArrangementAnchor(4, 5, 6, 0, 1, 0, 0);
        var locked = config.toggle(ModelConfigData.ClayStroke.LOCK_POSITION, first)
                .toggle(ModelConfigData.ClayStroke.LOCK_DIRECTION, second).withStrength(0.7f);
        assertEquals(ModelConfigData.ClayStroke.LINKED_PULL, locked.flags() & ModelConfigData.ClayStroke.LINKED_PULL);
        assertEquals(1f, locked.anchor().px());
        assertEquals(1f, locked.anchor().qy());
        model.clayStrokes.add(locked);
        model.save(file.toFile());
        assertEquals(locked, ModelConfigData.load(file.toFile()).clayStrokes.get(1));
    }

    @Test
    void shouldPreserveClayEditsInOrderWhenReloaded(@TempDir Path directory) {
        var first = new ModelConfigData.ClayStroke("Skirt A", 0.12f, 0f, -0.3f, 1f, ModelConfigData.ClayStroke.COLLISION);
        var second = new ModelConfigData.ClayStroke("Skirt A", 0f, 0.2f, 0f, 0.5f, ModelConfigData.ClayStroke.COLLISION);
        var third = new ModelConfigData.ClayStroke("Skirt B", 0f, -0.3f, 0f, 1f, ModelConfigData.ClayStroke.COLLISION);
        var config = new ModelConfigData();
        config.clayStrokes.addAll(List.of(first, second, third));
        config.hiddenMaterials.add(3);
        File file = directory.resolve("model.json").toFile();

        config.save(file);
        var loaded = ModelConfigData.load(file);
        assertEquals(List.of(first, second, third), loaded.clayStrokes);

        var adjusted = first.withStrength(0.7f);
        loaded.clayStrokes.remove(1);
        loaded.clayStrokes.set(0, adjusted);
        loaded.save(file);

        var reopened = ModelConfigData.load(file);
        assertEquals(List.of(adjusted, third), reopened.clayStrokes);
        assertEquals(Set.of(3), reopened.hiddenMaterials);
    }

    @Test
    void shouldLoadLegacyHeldBlockScaleField() {
        File tempFile = new File("build/tmp/test-legacy-model-config.json");
        tempFile.getParentFile().mkdirs();
        ModelConfigData legacy = new ModelConfigData();
        legacy.heldItemScale = 1.0f;
        legacy.save(tempFile);

        String legacyJson = """
                {
                  "firstPersonHeldBlockScale": 0.6
                }
                """;
        tempFile.delete();
        try {
            java.nio.file.Files.writeString(tempFile.toPath(), legacyJson, java.nio.charset.StandardCharsets.UTF_8);
            ModelConfigData loaded = ModelConfigData.load(tempFile);
            assertEquals(0.6f, loaded.heldItemScale);
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        } finally {
            tempFile.delete();
        }
    }
}
