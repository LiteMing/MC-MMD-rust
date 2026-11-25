package com.shiroha.mmdskin.player.sync;

import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;

/** One ordered stream per connection. A hash is verified before exposing complete bytes to consumers. */
public record PresentationAssetPacket(Type type, Kind kind, UUID owner, String hash, int offset, int total, byte[] bytes) {
    public static final int CHUNK_BYTES = 24 * 1024;
    public enum Type { REQUEST, CHUNK, CANCEL }
    public enum Kind {
        SIDECAR(32 * 1024), MOTION(512 * 1024), MODEL(12 * 1024 * 1024);
        public final int maximum;
        Kind(int maximum) { this.maximum = maximum; }
    }

    public static PresentationAssetPacket request(Kind kind, UUID owner, String hash) {
        return new PresentationAssetPacket(Type.REQUEST, kind, owner, hash, 0, 0, new byte[0]);
    }

    public static PresentationAssetPacket cancel(Kind kind, UUID owner, String hash) {
        return new PresentationAssetPacket(Type.CANCEL, kind, owner, hash, 0, 0, new byte[0]);
    }

    public static PresentationAssetPacket chunk(Kind kind, UUID owner, String hash, int offset, int total, byte[] bytes) {
        return new PresentationAssetPacket(Type.CHUNK, kind, owner, hash, offset, total, bytes);
    }

    public boolean valid() {
        return !PlayerPresentationState.hash(hash).isEmpty() && (type != Type.CHUNK
                || total > 0 && total <= kind.maximum && offset >= 0 && offset < total
                && offset % CHUNK_BYTES == 0 && bytes.length == Math.min(CHUNK_BYTES, total - offset));
    }

    public void write(FriendlyByteBuf out) {
        out.writeEnum(type).writeEnum(kind).writeUUID(owner).writeUtf(hash, 64);
        if (type == Type.CHUNK) out.writeVarInt(offset).writeVarInt(total).writeByteArray(bytes);
    }

    public static PresentationAssetPacket read(FriendlyByteBuf in) {
        Type type = in.readEnum(Type.class);
        Kind kind = in.readEnum(Kind.class);
        UUID owner = in.readUUID();
        String hash = in.readUtf(64);
        return switch (type) {
            case REQUEST -> request(kind, owner, hash);
            case CANCEL -> cancel(kind, owner, hash);
            case CHUNK -> chunk(kind, owner, hash, in.readVarInt(), in.readVarInt(), in.readByteArray(CHUNK_BYTES));
        };
    }

    String advertisedBy(PlayerPresentationState state) {
        if (state == null) return "";
        return switch (kind) {
            case SIDECAR -> state.sidecarHash();
            case MOTION -> state.animationHash();
            case MODEL -> state.relayHash();
        };
    }

    boolean authorizedBy(PlayerPresentationState state) {
        return !hash.isEmpty() && hash.equals(advertisedBy(state));
    }
}
