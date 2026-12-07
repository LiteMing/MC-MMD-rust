package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

/** Read-only server snapshot of authorized pull rules and their prerequisites. */
public final class BodyPullGuides {
    private static final int LIMIT = 32;

    private BodyPullGuides() {}

    public record Request(long session, UUID target, String model) {
        public void write(FriendlyByteBuf out) {
            out.writeVarLong(session).writeUUID(target).writeUtf(model, 128);
        }

        public static Request read(FriendlyByteBuf in) {
            return new Request(in.readVarLong(), in.readUUID(), in.readUtf(128));
        }
    }

    record Candidate(BodyMorphProfiles.Rule rule, String missingMorph, String missingAction, boolean missingPose,
                     List<BodyMorphProfiles.Rule> poseGuides) {}

    public record Guide(String label, String material, String bone, int materialIndex,
                        Point min, Point max, Point direction, float threshold, String missingMorph, String missingAction,
                        boolean missingPose, List<PoseGuide> poseGuides) {
        public boolean ready() { return missingMorph.isEmpty() && !missingPose; }

        void write(FriendlyByteBuf out) {
            out.writeUtf(label, 128).writeUtf(material).writeUtf(bone).writeVarInt(materialIndex);
            out.writeBoolean(min != null);
            if (min != null) {
                min.write(out);
                max.write(out);
            }
            direction.write(out);
            out.writeFloat(threshold);
            out.writeUtf(missingMorph, 128).writeUtf(missingAction, 128).writeBoolean(missingPose);
            out.writeCollection(poseGuides, (buf, pose) -> pose.write(buf));
        }

        static Guide read(FriendlyByteBuf in) {
            String label = in.readUtf(128), material = in.readUtf(), bone = in.readUtf();
            int index = in.readVarInt();
            boolean bounds = in.readBoolean();
            Point min = bounds ? Point.read(in) : null, max = bounds ? Point.read(in) : null;
            Point direction = Point.read(in);
            float threshold = in.readFloat();
            String missingMorph = in.readUtf(128), missingAction = in.readUtf(128);
            boolean missingPose = in.readBoolean();
            int poseCount = in.readVarInt();
            if (poseCount < 0 || poseCount > LIMIT) throw new IllegalArgumentException("Invalid body pose guide count");
            var poseGuides = new ArrayList<PoseGuide>(poseCount);
            for (int i = 0; i < poseCount; i++) poseGuides.add(PoseGuide.read(in));
            return new Guide(label, material, bone, index, min, max, direction, threshold, missingMorph, missingAction,
                    missingPose, List.copyOf(poseGuides));
        }
    }

    public record PoseGuide(String bone, Point direction, float threshold) {
        void write(FriendlyByteBuf out) {
            out.writeUtf(bone, 128);
            direction.write(out);
            out.writeFloat(threshold);
        }

        static PoseGuide read(FriendlyByteBuf in) {
            return new PoseGuide(in.readUtf(128), Point.read(in), in.readFloat());
        }
    }

    public record PartMask(String material, String bone, int materialIndex, Point min, Point max) {
        static PartMask of(BodyMorphProfiles.Part part) {
            return new PartMask(part.material() == null ? "" : part.material().pattern(),
                    part.bone() == null ? "" : part.bone().pattern(), part.materialIndex(), part.min(), part.max());
        }

        void write(FriendlyByteBuf out) {
            out.writeUtf(material).writeUtf(bone).writeVarInt(materialIndex);
            out.writeBoolean(min != null);
            if (min != null) {
                min.write(out);
                max.write(out);
            }
        }

        static PartMask read(FriendlyByteBuf in) {
            String material = in.readUtf(), bone = in.readUtf();
            int index = in.readVarInt();
            boolean bounds = in.readBoolean();
            return new PartMask(material, bone, index, bounds ? Point.read(in) : null, bounds ? Point.read(in) : null);
        }
    }

    public record Reply(Request request, List<Guide> guides, Set<String> deniedAlt, List<PartMask> deniedPull) {
        public void write(FriendlyByteBuf out) {
            request.write(out);
            out.writeVarInt(guides.size());
            guides.forEach(guide -> guide.write(out));
            out.writeCollection(deniedAlt, (buf, name) -> buf.writeUtf(name, 128));
            out.writeCollection(deniedPull, (buf, mask) -> mask.write(buf));
        }

        public static Reply read(FriendlyByteBuf in) {
            Request request = Request.read(in);
            int count = in.readVarInt();
            if (count < 0 || count > LIMIT) throw new IllegalArgumentException("Invalid body pull guide count");
            var guides = new ArrayList<Guide>(count);
            for (int i = 0; i < count; i++) guides.add(Guide.read(in));
            return new Reply(request, List.copyOf(guides), Set.copyOf(in.readList(buf -> buf.readUtf(128))),
                    List.copyOf(in.readList(PartMask::read)));
        }
    }

    public static Reply receive(ServerPlayer player, Request request) {
        if (player == null || request.session <= 0) return null;
        if (!(player.serverLevel().getEntity(request.target) instanceof LivingEntity entity)
                || !BodyInteractionApi.canReach(player, entity)) return null;
        int tick = player.serverLevel().getServer().getTickCount();
        var rules = BodyMorphProfiles.rules(request.model);
        var guides = BodyMorphTransitionApi.pullRules(player.getUUID(), entity, request.model, tick).stream()
                .filter(candidate -> !isPosePrerequisite(candidate.rule(), rules))
                .limit(LIMIT)
                .map(candidate -> {
                    var rule = candidate.rule();
                    var part = rule.part();
                    var poseGuides = candidate.poseGuides().stream()
                            .map(source -> new PoseGuide(source.pose().tip(), source.direction(), source.threshold()))
                            .distinct().limit(LIMIT).toList();
                    return new Guide(rule.guideLabel(), part == null || part.material() == null ? "" : part.material().pattern(),
                            part == null || part.bone() == null ? "" : part.bone().pattern(),
                            part == null ? -1 : part.materialIndex(), part == null ? null : part.min(),
                            part == null ? null : part.max(), rule.direction(), rule.threshold(),
                            candidate.missingMorph(), candidate.missingAction(), candidate.missingPose(), poseGuides);
                }).toList();
        return new Reply(request, guides, BodyManipulationApi.deniedAlt(player.getUUID(), request.target, request.model),
                BodyManipulationApi.deniedPull(player.getUUID(), request.target, request.model));
    }

    private static boolean isPosePrerequisite(BodyMorphProfiles.Rule source, List<BodyMorphProfiles.Rule> rules) {
        return source.pose() != null && rules.stream().anyMatch(rule -> rule.direction() != null
                && rule.profile().equals(source.profile()) && rule.requiredPoses().contains(source.id()));
    }
}
