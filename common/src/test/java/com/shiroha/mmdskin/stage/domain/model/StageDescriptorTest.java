package com.shiroha.mmdskin.stage.domain.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StageDescriptorTest {

    @Test
    void actorTrackOverridesAndNetworkRoundTripPreserveTheCommonOrigin() {
        StageOrigin origin = new StageOrigin(-2048.125, 62.5, 400.25);
        var host = new StageDescriptor("stage", List.of("lead.vmd"), null, null);
        host.setOrigin(origin);
        var partner = host.copy();
        partner.setMotionFiles(List.of("partner.vmd"));
        var packet = new com.shiroha.mmdskin.stage.protocol.StagePacket(
                com.shiroha.mmdskin.stage.protocol.StagePacketType.PLAYBACK_START);
        packet.descriptor = partner;
        var decoded = com.shiroha.mmdskin.stage.protocol.StagePacketCodec.decode(
                com.shiroha.mmdskin.stage.protocol.StagePacketCodec.encode(packet));
        assertEquals(origin, decoded.descriptor.getOrigin());
        assertEquals(origin, host.getOrigin());
        assertEquals(List.of("partner.vmd"), decoded.descriptor.getMotionFiles());
    }

    @Test
    void shouldCopyDescriptor() {
        StageDescriptor descriptor = new StageDescriptor(
                "demo_pack",
                List.of("dance_a.vmd", "dance_b.vmd"),
                "camera.vmd",
                "music.ogg"
        );

        StageDescriptor copy = descriptor.copy();

        assertTrue(copy.isValid());
        assertEquals("demo_pack", copy.getPackName());
        assertEquals(List.of("dance_a.vmd", "dance_b.vmd"), copy.getMotionFiles());
        assertEquals("camera.vmd", copy.getCameraFile());
        assertEquals("music.ogg", copy.getAudioFile());
    }

    @Test
    void shouldResolveAudioPath(@TempDir Path tempDir) throws IOException {
        StageDescriptor descriptor = new StageDescriptor(
                "demo_pack",
                List.of("dance_a.vmd"),
                "camera.vmd",
                "music.ogg"
        );

        Path music = java.nio.file.Files.createDirectory(tempDir.resolve("audio")).resolve("music.ogg");
        java.nio.file.Files.createFile(music);
        descriptor.setAudioFile("audio/music.ogg");
        assertTrue(descriptor.isValid());
        assertEquals(music.toRealPath().toString(), descriptor.resolveAudioPath(tempDir.toFile()));

        descriptor.setAudioFile("audio/../music.ogg");
        assertFalse(descriptor.isValid());
        org.junit.jupiter.api.Assertions.assertNull(descriptor.resolveAudioPath(tempDir.toFile()));
    }

    @Test
    void shouldKeepNestedVmdRolesAndRejectEscapingPaths(@TempDir Path tempDir) throws IOException {
        Path clip = java.nio.file.Files.createDirectories(tempDir.resolve("tda")).resolve("dance.vmd");
        java.nio.file.Files.createFile(clip);
        var descriptor = new StageDescriptor("demo", List.of("tda/dance.vmd", "sub/face.vmd"), "sub/camera.vmd", null);
        String actor = java.util.UUID.randomUUID().toString();
        descriptor.setEntityMotions(java.util.Map.of(actor, "lat/dance.vmd"));
        descriptor.setEntityExpressions(java.util.Map.of(actor, "sub/face.vmd"));
        assertTrue(descriptor.isValid());
        assertEquals(descriptor.getEntityExpressions(), descriptor.copy().getEntityExpressions());
        assertEquals(clip.toRealPath().toString(), StageDescriptor.resolveMotionPath(tempDir.toFile(), "tda/dance.vmd"));
        for (String bad : List.of("../outside.vmd", "tda/../../outside.vmd", "/outside.vmd", "D:/outside.vmd", "sound.ogg")) {
            assertFalse(StageDescriptor.isMotionFileName(bad));
            org.junit.jupiter.api.Assertions.assertNull(StageDescriptor.resolveMotionPath(tempDir.toFile(), bad));
        }
    }

    @Test
    void shouldRejectUnsafeDescriptor() {
        StageDescriptor descriptor = new StageDescriptor("../pack", List.of("dance.vmd"), null, null);

        assertFalse(descriptor.isValid());
    }

    @Test
    void shouldRejectDescriptorWithoutMotion() {
        StageDescriptor descriptor = new StageDescriptor("demo_pack", List.of(), "camera.vmd", null);
        assertFalse(descriptor.isValid());
    }
}
