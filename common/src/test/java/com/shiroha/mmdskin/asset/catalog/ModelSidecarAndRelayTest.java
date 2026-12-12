package com.shiroha.mmdskin.asset.catalog;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ModelSidecarAndRelayTest {
    @Test
    void acceptsOnlyExplicitBoundedGarmentRoots() {
        assertTrue(ModelSidecar.EMPTY.physics().sleeveRoots().isEmpty());
        assertTrue(ModelSidecar.EMPTY.physics().skirtRoots().isEmpty());
        var side = ModelSidecar.parse("""
                {"physics":{"sleeveRoots":["fabric A","fabric B"],"skirtRoots":["a","b","c"]}}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(java.util.List.of("fabric A", "fabric B"), side.physics().sleeveRoots());
        assertEquals(java.util.List.of("a", "b", "c"), side.physics().skirtRoots());
        var tooMany = java.util.stream.IntStream.range(0, 33).mapToObj(i -> "\"root" + i + "\"")
                .collect(java.util.stream.Collectors.joining(","));
        var invalid = "{\"physics\":{\"skirtRoots\":[" + tooMany + "]}}";
        assertTrue(ModelSidecar.parse(invalid.getBytes(java.nio.charset.StandardCharsets.UTF_8)).physics().skirtRoots().isEmpty());
        for (String names : java.util.List.of("[1]", "[\"a\",\"a\"]", "[\"a\",\"b\",\"c\"]", "[\"x\\ny\"]", "[\"\"]")) {
            var json = "{\"physics\":{\"sleeveRoots\":" + names + "}}";
            assertTrue(ModelSidecar.parse(json.getBytes(java.nio.charset.StandardCharsets.UTF_8)).physics().sleeveRoots().isEmpty());
        }
    }

    @Test
    void parsesSidecarAndDefaultsToPrivate() {
        var data = """
                {"scale":{"multiplier":0.82,"height":"short"},
                 "materials":{"顔":{"face":true,"noRain":true}},
                 "physics":{"collisionExclusions":[[2,4]],"inertiaMultiplier":0.5},
                 "sockets":{"back":{"bone":"Chest","offset":[1,2,3],"rot":[4,5,6],"scale":1.25}}}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var a = ModelSidecar.parse(data);
        assertEquals(a.hash(), ModelSidecar.parse(data).hash());
        assertEquals(ModelSidecar.SharingPolicy.PRIVATE, a.sharingPolicy());
        assertEquals(0.82f, a.scale().multiplier());
        assertEquals(ModelSidecar.Height.SHORT, a.scale().height());
        assertTrue(a.materials().get("顔").noRain());
        assertArrayEquals(new int[]{2,4}, a.physics().exclusions());
        assertEquals(0.5f, a.physics().inertia());
        assertEquals("Chest", a.sockets().get("back").bone());
    }

    @Test
    void shrinksTextureWithoutChangingCoreAndProducesStablePackage(@TempDir Path folder) throws IOException {
        Path core = folder.resolve("original.pmx");
        byte[] original = minimalPmx("tex/oversized.png");
        Files.write(core, original);
        Path texture = folder.resolve("oversized.png");
        ImageIO.write(new java.awt.image.BufferedImage(2048, 1024, java.awt.image.BufferedImage.TYPE_INT_ARGB),
                "PNG", texture.toFile());
        var content = new ModelContent(core, Map.of("tex/oversized.png", texture), "");
        byte[] packed = RelayModelBundle.pack(content);
        assertArrayEquals(packed, RelayModelBundle.pack(content));
        Path unpacked = Files.createDirectory(folder.resolve("unpacked"));
        RelayModelBundle.unpack(packed, unpacked);
        assertArrayEquals(original, Files.readAllBytes(unpacked.resolve("model.pmx")));
        assertArrayEquals(original, Files.readAllBytes(core));
        assertEquals(1024, ImageIO.read(unpacked.resolve("tex/oversized.png").toFile()).getWidth());
    }

    private static byte[] minimalPmx(String texture) {
        var buffer = java.nio.ByteBuffer.allocate(512).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buffer.put(new byte[]{80,77,88,32}).putFloat(2).put(new byte[]{8,1,0,1,1,1,1,1,1});
        for (int i = 0; i < 6; i++) buffer.putInt(0);
        byte[] path = texture.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        buffer.putInt(1).putInt(path.length).put(path);
        buffer.putInt(1).putInt(0).putInt(0);
        buffer.put(new byte[65]).put((byte) 0).put((byte) -1).put((byte) 0)
                .put((byte) 1).put((byte) 0).putInt(0).putInt(0);
        return java.util.Arrays.copyOf(buffer.array(), buffer.position());
    }

    @Test
    void rejectsTextureDimensionsBeyondTheRelayBudget(@TempDir Path folder) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("model.pmx"));
            zip.write(minimalPmx("large.png"));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("large.png"));
            ImageIO.write(new java.awt.image.BufferedImage(1025, 1, java.awt.image.BufferedImage.TYPE_INT_ARGB),
                    "PNG", zip);
        }
        assertThrows(IOException.class, () -> RelayModelBundle.unpack(out.toByteArray(), folder));
    }

    @Test
    void rejectsArchivePathsOutsideTheCache(@TempDir Path folder) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("../escape.png"));
            zip.write(7);
        }
        Path unpacked = Files.createDirectory(folder.resolve("unpacked"));
        assertThrows(IOException.class, () -> RelayModelBundle.unpack(out.toByteArray(), unpacked));
        assertFalse(Files.exists(folder.resolve("escape.png")));
    }
}
