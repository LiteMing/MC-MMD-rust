package com.shiroha.mmdskin.surface;

import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;

/** Versioned incremental surface-canvas message carried by surface_canvas_v1. */
public record SurfaceCanvasPacket(int kind, UUID entity, String model, String material,
                                  CompoundTag data, float x, float y, float z, float radius, float strength) {
    public static final int KIND_FULL_SYNC = 0;
    public static final int KIND_STROKE = 1;
    public static final int KIND_SET_DECALS = 2;
    public static final int KIND_CLEAR = 3;
    public static final int KIND_HEAT = 4;

    public void encode(FriendlyByteBuf out) {
        out.writeByte(kind);
        out.writeUUID(entity);
        out.writeUtf(model, 256);
        out.writeUtf(material == null ? "*" : material, 256);
        out.writeNbt(data == null ? new CompoundTag() : data);
        out.writeFloat(x); out.writeFloat(y); out.writeFloat(z); out.writeFloat(radius); out.writeFloat(strength);
    }

    public static SurfaceCanvasPacket decode(FriendlyByteBuf in) {
        int kind = in.readUnsignedByte();
        if (kind < KIND_FULL_SYNC || kind > KIND_HEAT) throw new IllegalArgumentException("Unknown surface canvas packet kind " + kind);
        return new SurfaceCanvasPacket(kind, in.readUUID(), in.readUtf(256), in.readUtf(256), in.readNbt(),
                in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat());
    }
}
