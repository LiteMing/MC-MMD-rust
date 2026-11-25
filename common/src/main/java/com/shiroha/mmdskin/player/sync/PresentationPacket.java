package com.shiroha.mmdskin.player.sync;

import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;

/** Control messages are independent of sidecar, motion and model data. */
public record PresentationPacket(Type type, UUID owner, long serverTick, PlayerPresentationState state,
                                 boolean privateRelay, int modelByteLimit, int uploadChunksPerTick) {
    public enum Type { DECLARE, SNAPSHOT, FORGET, HELLO }

    public static PresentationPacket declare(PlayerPresentationState state) {
        return new PresentationPacket(Type.DECLARE, null, 0, state, false, 0, 0);
    }

    public static PresentationPacket snapshot(UUID owner, long tick, PlayerPresentationState state) {
        return new PresentationPacket(Type.SNAPSHOT, owner, tick, state, false, 0, 0);
    }

    public static PresentationPacket forget(UUID owner) {
        return new PresentationPacket(Type.FORGET, owner, 0, null, false, 0, 0);
    }

    public static PresentationPacket hello(boolean privateRelay, int modelByteLimit, int uploadChunksPerTick) {
        return new PresentationPacket(Type.HELLO, null, 0, null, privateRelay,
                Math.max(0, Math.min(modelByteLimit, PresentationAssetPacket.Kind.MODEL.maximum)),
                Math.max(1, Math.min(uploadChunksPerTick, 8)));
    }

    public void write(FriendlyByteBuf out) {
        out.writeEnum(type);
        switch (type) {
            case DECLARE -> state.write(out);
            case SNAPSHOT -> {
                out.writeUUID(owner).writeVarLong(serverTick);
                state.write(out);
            }
            case FORGET -> out.writeUUID(owner);
            case HELLO -> {
                out.writeBoolean(privateRelay);
                out.writeVarInt(modelByteLimit).writeVarInt(uploadChunksPerTick);
            }
        }
    }

    public static PresentationPacket read(FriendlyByteBuf in) {
        return switch (in.readEnum(Type.class)) {
            case DECLARE -> declare(PlayerPresentationState.read(in));
            case SNAPSHOT -> snapshot(in.readUUID(), in.readVarLong(), PlayerPresentationState.read(in));
            case FORGET -> forget(in.readUUID());
            case HELLO -> hello(in.readBoolean(), in.readVarInt(), in.readVarInt());
        };
    }
}
