package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.api.BodyInteractionApi.Sample;
import com.shiroha.mmdskin.api.BodyMorphTransitionApi.Snapshot;
import io.netty.buffer.ByteBufUtil;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

/** Manual edits only. Animation, script previews and expression playback never travel on this channel. */
public final class MorphEdit {
    public static final int MAX_KEYS = 1024;
    public static final int MAX_INPUTS = 256;
    // Stay below the serverbound custom-payload limit, including the Forge message discriminator.
    private static final int MAX_REQUEST_BYTES = 32_766;
    private MorphEdit() {}

    /** The touched part is supplied only by the in-world interaction screen. */
    public record Surface(String material, String bone, Point rest, int materialIndex) {
        boolean valid() {
            return material != null && material.length() <= 128 && bone != null && bone.length() <= 128;
        }

        void write(FriendlyByteBuf out) {
            out.writeUtf(material, 128).writeUtf(bone, 128);
            out.writeNullable(rest, (buf, point) -> point.write(buf));
            out.writeVarInt(materialIndex);
        }
        static Surface read(FriendlyByteBuf in) {
            return new Surface(in.readUtf(128), in.readUtf(128), in.readNullable(Point::read), in.readVarInt());
        }
    }

    public record Change(String name, float before, float weight, List<String> inputs) {
        public Change { inputs = List.copyOf(inputs); }
        void write(FriendlyByteBuf out) {
            out.writeUtf(name, 128).writeFloat(before).writeFloat(weight);
            out.writeCollection(inputs, (buf, key) -> buf.writeUtf(key, 128));
        }
        static Change read(FriendlyByteBuf in) {
            return new Change(in.readUtf(128), in.readFloat(), in.readFloat(),
                    in.readCollection(FriendlyByteBuf.limitValue(ArrayList::new, MAX_INPUTS), buf -> buf.readUtf(128)));
        }
        boolean valid() {
            return BodyMorphTransitionApi.validMorphName(name) && before >= 0 && before <= 1
                    && weight >= 0 && weight <= 1 && before != weight && inputs.size() <= MAX_INPUTS
                    && inputs.stream().allMatch(BodyMorphTransitionApi::validMorphName);
        }
    }

    public record Request(long id, UUID target, String model, List<Change> changes, Surface surface) {
        public Request { changes = List.copyOf(changes); }
        public void write(FriendlyByteBuf out) {
            out.writeVarLong(id).writeUUID(target).writeUtf(model, ModelStateApi.MAX_ID_LENGTH);
            out.writeCollection(changes, (buf, change) -> change.write(buf));
            out.writeNullable(surface, (buf, hit) -> hit.write(buf));
        }
        public static Request read(FriendlyByteBuf in) {
            return new Request(in.readVarLong(), in.readUUID(), in.readUtf(ModelStateApi.MAX_ID_LENGTH),
                    in.readCollection(FriendlyByteBuf.limitValue(ArrayList::new, MAX_KEYS), Change::read),
                    in.readNullable(Surface::read));
        }
        public boolean valid() {
            if (id <= 0 || target == null || !ModelStateApi.isValidId(model) || changes.isEmpty()
                    || changes.size() > MAX_KEYS || surface != null && (changes.size() != 1 || !surface.valid())) return false;
            var seen = new HashSet<String>();
            for (var change : changes) if (!change.valid() || !seen.add(change.name())) return false;
            return surface == null || sample("begin").valid();
        }

        /** Upper bound for valid requests. A reset must fit in one atomic transaction. */
        public boolean fitsPacket() { return fitsPacket(0); }

        boolean fitsPacket(int extraBytes) {
            // VarLong, UUID, model, change count and optional surface flag. All UTF lengths fit two bytes.
            int bytes = extraBytes + 10 + 16 + 2 + ByteBufUtil.utf8Bytes(model) + 2 + 1;
            if (surface != null) bytes += 4 + ByteBufUtil.utf8Bytes(surface.material())
                    + ByteBufUtil.utf8Bytes(surface.bone()) + 1 + 12 + 5;
            for (Change change : changes) {
                bytes += 2 + ByteBufUtil.utf8Bytes(change.name()) + 8 + 2;
                for (String input : change.inputs()) bytes += 2 + ByteBufUtil.utf8Bytes(input);
                if (bytes > MAX_REQUEST_BYTES) return false;
            }
            return true;
        }

        Sample sample(String phase) {
            var key = changes.get(0);
            var hit = surface == null ? new Surface("", "", null, -1) : surface;
            return new Sample(target, "adjust", phase, model, hit.material(), hit.bone(), key.name(),
                    key.before(), key.weight(), null, null, hit.rest(), hit.materialIndex(), null, id, key.inputs());
        }
    }

    public record Reply(long id, boolean accepted, Snapshot state) {
        public void write(FriendlyByteBuf out) {
            out.writeVarLong(id).writeBoolean(accepted);
            out.writeNullable(state, (buf, snapshot) -> snapshot.write(buf));
        }
        public static Reply read(FriendlyByteBuf in) {
            return new Reply(in.readVarLong(), in.readBoolean(), in.readNullable(Snapshot::read));
        }
    }

    /** Server thread. Never trust a supplied model, previous weight, or entity outside reach. */
    public static Reply receive(ServerPlayer player, Request request) {
        if (!BodyInteractionApi.currentPlayer(player) || !request.valid() || !request.fitsPacket()
                || !(player.serverLevel().getEntity(request.target()) instanceof LivingEntity target)
                || !BodyInteractionApi.canReach(player, target)
                || !request.model().equals(BodyMorphTransitionApi.effectiveModel(target))) {
            return new Reply(request.id(), false, null);
        }
        boolean accepted = BodyPreviewServer.canEdit(player, target, request)
                && BodyInteractionApi.applyMorphEdit(player, target, request);
        BodyPreviewServer.finishEdit(player, request);
        return new Reply(request.id(), accepted, BodyMorphTransitionApi.snapshot(target, request.model()));
    }
}
