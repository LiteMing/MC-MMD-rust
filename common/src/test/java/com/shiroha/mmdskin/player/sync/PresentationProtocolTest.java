package com.shiroha.mmdskin.player.sync;

import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PresentationProtocolTest {
    @Test
    void snapshotRetainsHashesPlaybackClockAndVisualState() {
        var owner = UUID.randomUUID();
        var state = new PlayerPresentationState("幽々子", "a".repeat(64), "b".repeat(64),
                "#gesture:0:1:10:60:120:wave", 175, true, "preset:smile",
                PlayerPresentationState.Stance.BATTLE, PlayerPresentationState.Height.SHORT,
                "c".repeat(64), "wave", "d".repeat(64));
        var snapshot = PresentationPacket.snapshot(owner, 245, state);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            snapshot.write(buffer);
            assertEquals(snapshot, PresentationPacket.read(buffer));
            assertFalse(buffer.isReadable());
        } finally { buffer.release(); }
    }

    @Test
    void helloCarriesTheServerUploadLimits() {
        var hello = PresentationPacket.hello(true, 4 * 1024 * 1024, 2);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            hello.write(buffer);
            assertEquals(hello, PresentationPacket.read(buffer));
            assertFalse(buffer.isReadable());
        } finally { buffer.release(); }
    }

    @Test
    void cancelsAnUploadOnAGapAndAllowsARestartFromZero() {
        int chunk = PresentationAssetPacket.CHUNK_BYTES;
        var owner = UUID.randomUUID();
        var observer = UUID.randomUUID();
        var kind = PresentationAssetPacket.Kind.MOTION;
        String hash = "c".repeat(64);
        int size = 4 * chunk;
        var request = PresentationAssetPacket.request(kind, owner, hash);
        var replies = new ArrayList<PresentationAssetPacket>();
        try {
            PresentationAssetServer.grantUpload(observer, request, 10);
            PresentationAssetServer.acceptUploadChunk(
                    PresentationAssetPacket.chunk(kind, owner, hash, 0, size, new byte[chunk]), 11, replies::add);
            PresentationAssetServer.acceptUploadChunk(
                    PresentationAssetPacket.chunk(kind, owner, hash, 2 * chunk, size, new byte[chunk]), 11, replies::add);
            PresentationAssetServer.acceptUploadChunk(
                    PresentationAssetPacket.chunk(kind, owner, hash, 3 * chunk, size, new byte[chunk]), 11, replies::add);
            assertEquals(1, replies.size());
            assertEquals(PresentationAssetPacket.Type.CANCEL, replies.get(0).type());
            assertEquals(hash, replies.get(0).hash());
            assertEquals(owner, replies.get(0).owner());
            assertEquals(kind, replies.get(0).kind());

            PresentationAssetServer.grantUpload(observer, request, 12);
            PresentationAssetServer.acceptUploadChunk(
                    PresentationAssetPacket.chunk(kind, owner, hash, 0, size, new byte[chunk]), 13, replies::add);
            PresentationAssetServer.acceptUploadChunk(
                    PresentationAssetPacket.chunk(kind, owner, hash, chunk, size, new byte[chunk]), 13, replies::add);
            assertEquals(1, replies.size());
        } finally {
            PresentationAssetServer.disconnect(owner);
        }
    }

    @Test
    void acceptsAFourTickBurstThenCancelsWhenTheBudgetIsExhausted() {
        int chunk = PresentationAssetPacket.CHUNK_BYTES;
        var owner = UUID.randomUUID();
        var kind = PresentationAssetPacket.Kind.MODEL;
        String hash = "d".repeat(64);
        int size = 40 * chunk;
        var request = PresentationAssetPacket.request(kind, owner, hash);
        var replies = new ArrayList<PresentationAssetPacket>();
        byte[] bytes = new byte[chunk];
        try {
            PresentationAssetServer.grantUpload(UUID.randomUUID(), request, 10);
            for (int i = 0; i < 32; i++) {
                PresentationAssetServer.acceptUploadChunk(
                        PresentationAssetPacket.chunk(kind, owner, hash, i * chunk, size, bytes), 11, replies::add);
            }
            assertTrue(replies.isEmpty());
            PresentationAssetServer.acceptUploadChunk(
                    PresentationAssetPacket.chunk(kind, owner, hash, 32 * chunk, size, bytes), 11, replies::add);
            assertEquals(1, replies.size());
            assertEquals(PresentationAssetPacket.Type.CANCEL, replies.get(0).type());
        } finally {
            PresentationAssetServer.disconnect(owner);
        }
    }

    @Test
    void assetChunksAreBoundedAndOnlyMatchTheAdvertisedKind() {
        var owner = UUID.randomUUID();
        String hash = "a".repeat(64);
        var packet = PresentationAssetPacket.chunk(PresentationAssetPacket.Kind.MOTION, owner, hash,
                0, 7, new byte[7]);
        assertTrue(packet.valid());
        assertFalse(PresentationAssetPacket.chunk(PresentationAssetPacket.Kind.MOTION, owner, hash,
                1, 8, new byte[7]).valid());
        assertFalse(PresentationAssetPacket.chunk(PresentationAssetPacket.Kind.MOTION, owner, hash,
                0, 600000, new byte[PresentationAssetPacket.CHUNK_BYTES]).valid());
        assertFalse(packet.authorizedBy(PlayerPresentationState.EMPTY));
        assertEquals("", PlayerPresentationState.hash("../cache"));
        assertFalse(PlayerPresentationState.action("../../config"));
        assertFalse(PlayerPresentationState.morph("vpd:../foo"));
    }
}
