package com.shiroha.mmdskin.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

class SurfaceCanvasPacketTest {
    @Test void roundTripsEveryPacketKind() {
        for (int kind = SurfaceCanvasPacket.KIND_FULL_SYNC; kind <= SurfaceCanvasPacket.KIND_HEAT; kind++) {
            UUID entity = UUID.randomUUID(); CompoundTag data = new CompoundTag(); data.putInt("value", kind);
            SurfaceCanvasPacket packet = new SurfaceCanvasPacket(kind, entity, "model", "material", data, 1, 2, 3, 4, 5);
            FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
            packet.encode(buffer);
            SurfaceCanvasPacket decoded = SurfaceCanvasPacket.decode(buffer);
            assertEquals(packet, decoded);
            assertEquals(kind, buffer.getUnsignedByte(0));
            assertTrue(decoded.data().getInt("value") == kind);
        }
    }
}
