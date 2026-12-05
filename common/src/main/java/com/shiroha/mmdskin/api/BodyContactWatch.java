package com.shiroha.mmdskin.api;

import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;

/** Tracks authoritative physical eligibility for a body interaction target. */
public final class BodyContactWatch {
    private BodyContactWatch() {}

    public record Request(long attempt, UUID target) {
        public boolean matches(Decision decision) {
            return attempt == decision.attempt && target != null && target.equals(decision.target);
        }

        public void write(FriendlyByteBuf out) {
            out.writeVarLong(attempt).writeNullable(target, FriendlyByteBuf::writeUUID);
        }

        public static Request read(FriendlyByteBuf in) {
            return new Request(in.readVarLong(), in.readNullable(FriendlyByteBuf::readUUID));
        }
    }

    public record Decision(long attempt, UUID target, boolean allowed) {
        public void write(FriendlyByteBuf out) {
            out.writeVarLong(attempt).writeUUID(target).writeBoolean(allowed);
        }

        public static Decision read(FriendlyByteBuf in) {
            return new Decision(in.readVarLong(), in.readUUID(), in.readBoolean());
        }
    }
}
