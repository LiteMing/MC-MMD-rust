package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;

/** Transient, model-space interaction data. Handles and bone indices are local to each renderer. */
public final class BodyPreview {
    private BodyPreview() {}

    public sealed interface Frame permits Weight, Grab, Pinch, Stroke {
        boolean valid();
    }

    public record Weight(float value) implements Frame {
        public boolean valid() { return value >= 0 && value <= 1; }
    }

    public record Grab(String bone, Point delta, Point hit, Point local, float radius) implements Frame {
        public boolean valid() {
            return validBone(bone) && bounded(delta, 32) && bounded(hit, 256) && bounded(local, 256)
                    && radius > 0 && radius <= 16;
        }
    }

    public record Pinch(String bone, Point center, Point normal, Point axis, float minSpan, float span,
                        float squeeze, float twist) implements Frame {
        public boolean valid() {
            return validBone(bone) && bounded(center, 256) && unit(normal) && unit(axis)
                    && Math.abs(dot(normal, axis)) < 0.1f && minSpan > 0 && span >= minSpan && span <= 16
                    && squeeze >= 0 && squeeze <= 1 && Math.abs(twist) <= 1.31f;
        }
    }

    public record Stroke(String bone, Point local, Point origin, Point direction, float radius) implements Frame {
        public boolean valid() {
            return validBone(bone) && bounded(local, 256) && bounded(origin, 256) && unit(direction)
                    && radius > 0 && radius <= 16;
        }
    }

    private static boolean validBone(String name) {
        return name != null && !name.isBlank() && name.length() <= 128 && name.chars().noneMatch(Character::isISOControl);
    }

    private static boolean bounded(Point p, float limit) {
        return p != null && Math.abs(p.x()) <= limit && Math.abs(p.y()) <= limit && Math.abs(p.z()) <= limit;
    }

    private static float dot(Point a, Point b) { return a.x()*b.x() + a.y()*b.y() + a.z()*b.z(); }
    private static boolean unit(Point p) { return p != null && Math.abs(dot(p, p) - 1) < 0.02f; }

    public record Start(UUID target, int entityId, String model, MorphEdit.Change key, MorphEdit.Surface surface) {
        boolean valid(Frame first) {
            if (target == null || !ModelStateApi.isValidId(model)) return false;
            if (key == null) return surface == null && !(first instanceof Weight);
            if (!(first instanceof Weight weight) || weight.value != key.weight() || surface == null) return false;
            var edit = new MorphEdit.Request(1, target, model, List.of(key), surface);
            // Reserve room for the entity id, preview sequence, type and initial weight.
            return edit.valid() && edit.fitsPacket(32);
        }

        void write(FriendlyByteBuf out) {
            out.writeUUID(target).writeVarInt(entityId).writeUtf(model, ModelStateApi.MAX_ID_LENGTH);
            out.writeNullable(key, (buf, change) -> change.write(buf));
            out.writeNullable(surface, (buf, hit) -> hit.write(buf));
        }

        static Start read(FriendlyByteBuf in) {
            return new Start(in.readUUID(), in.readVarInt(), in.readUtf(ModelStateApi.MAX_ID_LENGTH),
                    in.readNullable(MorphEdit.Change::read), in.readNullable(MorphEdit.Surface::read));
        }
    }

    /** Sequence zero opens a stream. A null frame closes only the matching stream. */
    public record Request(long id, int sequence, Start start, Frame frame) {
        public boolean valid() {
            if (id <= 0 || sequence < 0 || (sequence == 0) != (start != null)) return false;
            if (frame == null) return start == null;
            return frame.valid() && (start == null || start.valid(frame));
        }

        public void write(FriendlyByteBuf out) {
            out.writeVarLong(id).writeVarInt(sequence);
            out.writeNullable(start, (buf, value) -> value.write(buf));
            writeFrame(out, frame);
        }

        public static Request read(FriendlyByteBuf in) {
            return new Request(in.readVarLong(), in.readVarInt(), in.readNullable(Start::read), readFrame(in));
        }
    }

    /** Server-authored absolute samples allow an observer to join mid-gesture. */
    public record Update(long revision, UUID actor, long id, UUID target, int entityId, String model,
                         String key, float before, Frame frame, boolean conflict) {
        public void write(FriendlyByteBuf out) {
            out.writeVarLong(revision).writeUUID(actor).writeVarLong(id).writeUUID(target).writeVarInt(entityId);
            out.writeUtf(model, ModelStateApi.MAX_ID_LENGTH).writeUtf(key, 128).writeFloat(before).writeBoolean(conflict);
            writeFrame(out, frame);
        }

        public static Update read(FriendlyByteBuf in) {
            long revision = in.readVarLong();
            UUID actor = in.readUUID();
            long id = in.readVarLong();
            UUID target = in.readUUID();
            int entityId = in.readVarInt();
            String model = in.readUtf(ModelStateApi.MAX_ID_LENGTH);
            String key = in.readUtf(128);
            float before = in.readFloat();
            boolean conflict = in.readBoolean();
            return new Update(revision, actor, id, target, entityId, model, key, before, readFrame(in), conflict);
        }
    }

    private static void writeFrame(FriendlyByteBuf out, Frame frame) {
        if (frame == null) {
            out.writeByte(0);
        } else if (frame instanceof Weight weight) {
            out.writeByte(1).writeFloat(weight.value);
        } else if (frame instanceof Grab grab) {
            out.writeByte(2);
            out.writeUtf(grab.bone, 128);
            grab.delta.write(out);
            grab.hit.write(out);
            grab.local.write(out);
            out.writeFloat(grab.radius);
        } else if (frame instanceof Pinch pinch) {
            out.writeByte(3);
            out.writeUtf(pinch.bone, 128);
            pinch.center.write(out);
            pinch.normal.write(out);
            pinch.axis.write(out);
            out.writeFloat(pinch.minSpan).writeFloat(pinch.span).writeFloat(pinch.squeeze).writeFloat(pinch.twist);
        } else if (frame instanceof Stroke stroke) {
            out.writeByte(4);
            out.writeUtf(stroke.bone, 128);
            stroke.local.write(out);
            stroke.origin.write(out);
            stroke.direction.write(out);
            out.writeFloat(stroke.radius);
        }
    }

    private static Frame readFrame(FriendlyByteBuf in) {
        return switch (in.readUnsignedByte()) {
            case 0 -> null;
            case 1 -> new Weight(in.readFloat());
            case 2 -> new Grab(in.readUtf(128), Point.read(in), Point.read(in), Point.read(in), in.readFloat());
            case 3 -> new Pinch(in.readUtf(128), Point.read(in), Point.read(in), Point.read(in),
                    in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat());
            case 4 -> new Stroke(in.readUtf(128), Point.read(in), Point.read(in), Point.read(in), in.readFloat());
            default -> throw new IllegalArgumentException("Invalid body preview type");
        };
    }
}
