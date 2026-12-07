package com.shiroha.mmdskin.ui.selector;

import com.mojang.math.Axis;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.api.BodyPullGuides.Guide;
import com.shiroha.mmdskin.api.BodyPullGuides.PartMask;
import com.shiroha.mmdskin.api.BodyPullGuides.PoseGuide;
import com.shiroha.mmdskin.api.BodyPullGuides.Reply;
import com.shiroha.mmdskin.api.BodyPullGuides.Request;
import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.player.render.BodyPullPose;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper.AlphaResolver;
import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import com.shiroha.mmdskin.render.shader.MorphCenterOverlay.Marker;
import com.shiroha.mmdskin.render.shader.MorphSurface;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import net.minecraft.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import static org.lwjgl.opengl.GL33C.*;
import static org.lwjgl.opengl.GL31C.GL_COPY_READ_BUFFER;
import static org.lwjgl.opengl.GL42C.GL_COPY_READ_BUFFER_BINDING;

/** Discovery anchors follow the posed mesh and prerequisite markers follow the live bones. */
final class ClientPullGuides {
    private static Predicate<Request> transport = request -> false;
    private static final long QUERY_INTERVAL = 350;
    private static final long HOVER_INTERVAL = 80;
    private static final int COLOR = 0xff8acbff;
    private final BodyInteractionScreen owner;
    private final Map<Long, Target> targets = new LinkedHashMap<>();
    private final List<Cue> discovery = new ArrayList<>();
    private final List<PoseCue> poses = new ArrayList<>();
    private long started, session, nextHover;
    private int sampleX, sampleY;
    private ModelPartPicker.Hit hover;

    ClientPullGuides(BodyInteractionScreen owner) { this.owner = owner; }

    static void bind(Predicate<Request> sender) { transport = sender; }

    void accept(Reply reply) {
        var request = reply.request();
        for (var target : targets.values()) {
            if (!target.actor.uuid().equals(request.target()) || !target.actor.modelName().equals(request.model())) continue;
            if (request.session() != 0 && request.session() != target.request) continue;
            target.deniedAlt = reply.deniedAlt();
            if (!target.poseGuides.equals(reply.poseGuides())) {
                target.poseGuides = reply.poseGuides();
                poses.clear();
            }
            if (!target.rules.equals(reply.guides())) {
                target.rules = reply.guides();
                target.selectors = target.rules.stream().map(Selector::new).toList();
                target.meshes = null;
            }
            if (!target.deniedPull.equals(reply.deniedPull())) {
                target.deniedPull = reply.deniedPull();
                target.blockedSurfaces = target.deniedPull.stream().map(SurfaceSelector::new).toList();
                target.meshes = null;
                discovery.clear();
            }
            if (request.session() == 0) {
                target.request = target.nextQuery = 0;
                discovery.clear();
            }
        }
    }

    boolean knowsPolicy(long handle) {
        var target = targets.get(handle);
        return target != null && target.deniedAlt != null;
    }

    boolean allowsAlt(long handle, int index) {
        var target = targets.get(handle);
        if (target == null || target.deniedAlt == null) return false;
        if (target.deniedAlt.isEmpty()) return true;
        var inputs = morphInputs(handle, index);
        return !inputs.isEmpty() && inputs.stream().noneMatch(target.deniedAlt::contains);
    }

    List<String> morphInputs(long handle, int index) {
        var target = targets.get(handle);
        if (target == null) return List.of();
        return target.morphInputs.computeIfAbsent(index, id -> resolveMorphInputs(handle, id));
    }

    private static List<String> resolveMorphInputs(long handle, int index) {
        var nativeFunc = NativeFunc.GetInst();
        int[] dependencies = nativeFunc.GetMorphInputDependencies(handle, index);
        if (dependencies == null) return List.of();
        var result = new ArrayList<String>(dependencies.length);
        for (int dependency : dependencies) {
            String morph = nativeFunc.GetMorphName(handle, dependency);
            if (morph != null && !morph.isBlank() && morph.length() <= 128) result.add(morph);
        }
        return List.copyOf(result);
    }

    void updatePolicies(Map<Long, ModelEntityTarget> nearby) {
        long now = Util.getMillis();
        targets.keySet().removeIf(handle -> !nearby.containsKey(handle) || !owner.canShowMorphCenters(handle));
        nearby.forEach((handle, actor) -> {
            if (!owner.canShowMorphCenters(handle)) return;
            var target = targets.compute(handle, (key, previous) ->
                    previous != null && previous.actor.uuid().equals(actor.uuid()) && previous.actor.modelName().equals(actor.modelName())
                            ? previous : new Target(actor));
            if (now >= target.nextQuery) {
                target.nextQuery = now + QUERY_INTERVAL;
                target.request = BodyInteractionScreen.ContactAttempt.nextId();
                transport.test(new Request(target.request, actor.uuid(), actor.modelName()));
            }
        });
    }

    boolean requested(long handle, boolean showDiscovery) {
        var target = targets.get(handle);
        return target != null && (showsPoses(target) || showDiscovery && discovers(target));
    }

    private boolean showsPoses(Target target) {
        return !target.poseGuides.isEmpty() && owner.isPoseGuideTarget(target.actor);
    }

    private boolean discovers(Target target) {
        return started != 0 && !target.selectors.isEmpty()
                && MorphDragGesture.guideAlpha(Util.getMillis() - started) >= 4;
    }

    void draw(GuiGraphics graphics, Font font, boolean showDiscovery, boolean showPoses, int x, int y) {
        if (!showDiscovery) {
            if (showPoses) drawPoses(graphics);
            stop();
            return;
        }
        long now = Util.getMillis();
        if (started == 0) {
            started = now;
            session = BodyInteractionScreen.ContactAttempt.nextId();
        }
        if (now >= nextHover || !near(x, y)) {
            long expected = session;
            if (ModelPartPicker.requestPullHover(owner, x, y, hit -> {
                if (session != expected) return;
                sampleX = x;
                sampleY = y;
                hover = hit;
            })) nextHover = now + HOVER_INTERVAL;
        }
        int alpha = MorphDragGesture.guideAlpha(now - started);
        Cue current = near(x, y) ? hoveredCue() : null;
        if (alpha >= 4) {
            for (Cue cue : discovery) {
                if (current != null && current.arrow.near(cue.arrow.x, cue.arrow.y, 12)) continue;
                if (poses.stream().anyMatch(pose -> pose.arrow.near(cue.arrow.x, cue.arrow.y, 12))) continue;
                cue.arrow.draw(graphics, alpha, cue.guide.ready(), false);
            }
        }
        discovery.clear();
        drawPoses(graphics);
        var pose = poses.stream().filter(cue -> cue.arrow.near(x, y, 9)).findFirst().orElse(null);
        if (current != null && pose == null) current.arrow.draw(graphics, 255, current.guide.ready(), false);
        if (current != null || pose != null) {
            String name = pose == null ? current.label() : pose.arrow.label(pose.label);
            var at = pose == null ? current.arrow : pose.arrow;
            long model = pose == null ? hover.surface().model() : pose.model;
            var label = new MorphCallouts.Label(new Marker(model, 0, at.x, at.y, 0), name, font.width(name));
            MorphCallouts.draw(graphics, font, MorphCallouts.layout(List.of(label), owner.width, owner.height,
                    font.lineHeight + 6, (left, top) -> top >= 32));
        }
        poses.clear();
    }

    private void drawPoses(GuiGraphics graphics) {
        for (PoseCue cue : poses) cue.arrow.draw(graphics, 255, true, true);
    }

    void stop() {
        started = session = nextHover = 0;
        hover = null;
        discovery.clear();
        poses.clear();
    }

    private boolean near(int x, int y) {
        return Math.abs(x - sampleX) <= 4 && Math.abs(y - sampleY) <= 4;
    }

    private Cue hoveredCue() {
        if (hover == null || hover.surface() == null) return null;
        var surface = hover.surface();
        long model = surface.model();
        var target = targets.get(model);
        if (target == null || target.selectors.isEmpty()) return null;
        var nativeFunc = NativeFunc.GetInst();
        String material = nativeFunc.GetMaterialName(model, hover.material());
        var bary = surface.barycentric();
        int boneIndex = nativeFunc.GetTriangleContactBone(model, hover.firstIndex(), bary.x, bary.y, bary.z);
        String bone = boneIndex >= 0 ? nativeFunc.GetBoneName(model, boneIndex) : "";
        if (target.blockedSurfaces.stream().anyMatch(mask -> mask.matches(hover.material(), material, bone, hover.restPosition())))
            return null;
        Cue locked = null;
        var posedFromRest = BodyPullPose.posedFromRest(model);
        for (Selector selector : target.selectors) {
            if (!selector.surface.matches(hover.material(), material, bone, hover.restPosition())) continue;
            Guide guide = selector.guide;
            var delta = surface.clipFromModel().transform(posedDirection(guide.direction(), guide.threshold(), posedFromRest));
            if (!delta.isFinite()) continue;
            var cue = new Cue(arrow(sampleX, sampleY, surface.clipPoint(), delta), guide);
            if (guide.ready()) return cue;
            if (locked == null) locked = cue;
        }
        return locked;
    }

    void capture(long handle, int positions, int indexSize, ByteBuffer meshes, int meshCount,
                 AlphaResolver alpha, FloatBuffer view, FloatBuffer projection, boolean showDiscovery) {
        if (!requested(handle, showDiscovery)) return;
        Target target = targets.get(handle);
        var clipFromModel = new Matrix4f().set(0, projection).mul(new Matrix4f().set(0, view));
        var posedFromRest = BodyPullPose.posedFromRest(handle);
        if (showsPoses(target)) {
            var matrix = new float[16];
            var nativeFunc = NativeFunc.GetInst();
            for (PoseGuide guide : target.poseGuides) {
                if (!nativeFunc.GetBoneTransform(handle, guide.bone(), matrix)) continue;
                var point = new Vector4f(matrix[12], matrix[13], matrix[14], 1);
                var marker = project(clipFromModel, point, posedDirection(guide.direction(), guide.threshold(), posedFromRest));
                if (marker != null) poses.add(new PoseCue(handle, marker, guide.label()));
            }
        }
        if (!showDiscovery || !discovers(target) || positions == 0) return;
        var visible = new ArrayList<Integer>();
        for (int mesh = 0; mesh < meshCount; mesh++) {
            int base = mesh * 20;
            if (meshes.get(base + 16) != 0 && alpha.resolve(meshes.getInt(base), meshes.getFloat(base + 12)) >= .02f) {
                visible.add(mesh);
            }
        }
        if (!visible.equals(target.meshes)) {
            target.anchors = resolveAnchors(handle, indexSize, meshes, visible, target.selectors, target.blockedSurfaces);
            target.meshes = visible;
        }
        if (target.anchors.isEmpty()) return;
        int previous = glGetInteger(GL_COPY_READ_BUFFER_BINDING);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            glBindBuffer(GL_COPY_READ_BUFFER, positions);
            var xyz = stack.mallocFloat(3);
            for (Anchor anchor : target.anchors) {
                var point = new Vector4f(0, 0, 0, 1);
                for (int vertex : new int[]{anchor.a, anchor.b, anchor.c}) {
                    glGetBufferSubData(GL_COPY_READ_BUFFER, vertex * 12L, xyz);
                    point.add(xyz.get(0) / 3, xyz.get(1) / 3, xyz.get(2) / 3, 0);
                }
                var guide = anchor.guide;
                var marker = project(clipFromModel, point, posedDirection(guide.direction(), guide.threshold(), posedFromRest));
                if (marker != null) discovery.add(new Cue(marker, guide));
            }
        } finally {
            glBindBuffer(GL_COPY_READ_BUFFER, previous);
        }
    }

    private Arrow project(Matrix4f clipFromModel, Vector4f point, Vector4f direction) {
        var origin = clipFromModel.transform(point);
        var delta = clipFromModel.transform(direction);
        if (!origin.isFinite() || origin.w <= 1e-6f || Math.abs(origin.x) >= origin.w || Math.abs(origin.y) >= origin.w
                || Math.abs(origin.z) > origin.w || !delta.isFinite()) return null;
        int x = (int) ((1 + origin.x / origin.w) * owner.width * .5f);
        int y = (int) ((1 - origin.y / origin.w) * owner.height * .5f);
        return y < 32 ? null : arrow(x, y, origin, delta);
    }

    private Arrow arrow(int x, int y, Vector4f origin, Vector4f delta) {
        return new Arrow(x, y, MorphSurface.screenTangent(origin, delta, owner.width, owner.height), delta.w);
    }

    private static Vector4f posedDirection(Point direction, float threshold, Quaternionfc posedFromRest) {
        var posed = posedFromRest.transform(new Vector3f(direction.x(), direction.y(), direction.z())).mul(threshold);
        return new Vector4f(posed.x, posed.y, posed.z, 0);
    }

    private record Selector(Guide guide, SurfaceSelector surface) {
        Selector(Guide guide) {
            this(guide, new SurfaceSelector(new PartMask(guide.material(), guide.bone(), guide.materialIndex(), guide.min(), guide.max())));
        }
    }

    private record SurfaceSelector(PartMask part, Pattern material, Pattern bone) {
        SurfaceSelector(PartMask part) {
            this(part, part.material().isEmpty() ? null : Pattern.compile(part.material()),
                    part.bone().isEmpty() ? null : Pattern.compile(part.bone()));
        }

        boolean matches(int index, String materialName, String boneName, Vec3 point) {
            return materialMatches(index, materialName) && boneMatches(boneName) && contains(point);
        }

        boolean materialMatches(int index, String name) {
            return (part.materialIndex() < 0 || part.materialIndex() == index)
                    && (material == null || name != null && material.matcher(name).matches());
        }
        boolean boneMatches(String name) { return bone == null || name != null && bone.matcher(name).matches(); }
        boolean contains(Vec3 point) {
            var min = part.min();
            var max = part.max();
            return min == null || point != null && point.x >= min.x() && point.x <= max.x()
                    && point.y >= min.y() && point.y <= max.y() && point.z >= min.z() && point.z <= max.z();
        }
    }

    private static final class Target {
        final ModelEntityTarget actor;
        long nextQuery, request;
        Set<String> deniedAlt;
        List<PartMask> deniedPull = List.of();
        List<SurfaceSelector> blockedSurfaces = List.of();
        final Map<Integer, List<String>> morphInputs = new java.util.HashMap<>();
        List<Guide> rules = List.of();
        List<PoseGuide> poseGuides = List.of();
        List<Selector> selectors = List.of();
        List<Integer> meshes;
        List<Anchor> anchors = List.of();
        Target(ModelEntityTarget actor) { this.actor = actor; }
    }

    private record Anchor(Guide guide, int a, int b, int c, Vec3 center) {}

    private static List<Anchor> resolveAnchors(long handle, int indexSize, ByteBuffer meshes,
                                               List<Integer> visible, List<Selector> selectors,
                                               List<SurfaceSelector> blocked) {
        var nativeFunc = NativeFunc.GetInst();
        long indexAddress = nativeFunc.GetIndices(handle);
        long count = nativeFunc.GetIndexCount(handle), vertices = nativeFunc.GetVertexCount(handle);
        if (indexAddress == 0 || count <= 0 || count > Integer.MAX_VALUE / indexSize
                || vertices <= 0 || vertices > Integer.MAX_VALUE / 12) return List.of();
        // The indices are immutable for the model currently executing its render call.
        var indices = MemoryUtil.memByteBuffer(indexAddress, (int)count * indexSize).order(ByteOrder.nativeOrder());
        var buffer = MemoryUtil.memAlloc((int)vertices * 12);
        try {
            if (nativeFunc.CopyOriginalPositionsToBuffer(handle, buffer, (int)vertices) != vertices) return List.of();
            return resolveAnchors(handle, indexSize, meshes, visible, selectors, blocked, indices, buffer.asFloatBuffer(), count, vertices);
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }

    private static List<Anchor> resolveAnchors(long handle, int indexSize, ByteBuffer meshes, List<Integer> visible,
                                               List<Selector> selectors, List<SurfaceSelector> blocked,
                                               ByteBuffer indices, FloatBuffer positions,
                                               long count, long vertices) {
        var nativeFunc = NativeFunc.GetInst();
        var result = new ArrayList<Anchor>();
        for (Selector selector : selectors) {
            var matches = new ArrayList<Anchor>();
            double x = 0, y = 0, z = 0;
            var boneNames = new java.util.HashMap<Integer, String>();
            for (int mesh : visible) {
                int base = mesh * 20, material = meshes.getInt(base);
                String materialName = nativeFunc.GetMaterialName(handle, material);
                if (!selector.surface.materialMatches(material, materialName)) continue;
                var matchingMasks = blocked.stream().filter(mask -> mask.materialMatches(material, materialName)).toList();
                boolean checkBone = selector.surface.bone != null || matchingMasks.stream().anyMatch(mask -> mask.bone != null);
                int start = meshes.getInt(base + 4), end = start + meshes.getInt(base + 8);
                if (start < 0 || end > count) continue;
                for (int first = start; first + 2 < end; first += 3) {
                    int a = index(indices, indexSize, first), b = index(indices, indexSize, first + 1);
                    int c = index(indices, indexSize, first + 2);
                    if (a < 0 || b < 0 || c < 0 || a >= vertices || b >= vertices || c >= vertices) continue;
                    var center = new Vec3(mean(positions, a,b,c,0), mean(positions,a,b,c,1), mean(positions,a,b,c,2));
                    if (!selector.surface.contains(center)) continue;
                    String boneName = "";
                    if (checkBone) {
                        int bone = nativeFunc.GetTriangleContactBone(handle, first, 1f/3, 1f/3, 1f/3);
                        boneName = boneNames.computeIfAbsent(bone, index -> index < 0 ? "" : nativeFunc.GetBoneName(handle, index));
                    }
                    String matchedBone = boneName;
                    if (!selector.surface.boneMatches(boneName) || matchingMasks.stream()
                            .anyMatch(mask -> mask.boneMatches(matchedBone) && mask.contains(center))) continue;
                    matches.add(new Anchor(selector.guide, a,b,c, center));
                    x += center.x; y += center.y; z += center.z;
                }
            }
            if (!matches.isEmpty()) {
                var average = new Vec3(x / matches.size(), y / matches.size(), z / matches.size());
                matches.stream().min(java.util.Comparator.comparingDouble(anchor -> anchor.center.distanceToSqr(average)))
                        .ifPresent(result::add);
            }
        }
        return result;
    }

    private static int index(ByteBuffer indices, int size, int i) {
        return switch (size) {
            case 1 -> Byte.toUnsignedInt(indices.get(i));
            case 2 -> Short.toUnsignedInt(indices.getShort(i * 2));
            case 4 -> indices.getInt(i * 4);
            default -> -1;
        };
    }

    private static float mean(FloatBuffer positions, int a, int b, int c, int axis) {
        return (positions.get(a * 3 + axis) + positions.get(b * 3 + axis) + positions.get(c * 3 + axis)) / 3;
    }

    private record Cue(Arrow arrow, Guide guide) {
        String label() {
            if (!guide.missingAction().isEmpty()) return Component.translatable(
                    "gui.mmdskin.body.pull_requires_action", guide.label(), guide.missingAction()).getString();
            if (!guide.missingMorph().isEmpty()) return Component.translatable(
                    "gui.mmdskin.body.pull_requires_morph", guide.label(), guide.missingMorph()).getString();
            if (guide.missingPose()) return Component.translatable("gui.mmdskin.body.pull_requires_pose", guide.label()).getString();
            return arrow.label(guide.label());
        }
    }

    private record PoseCue(long model, Arrow arrow, String label) {}

    private record Arrow(int x, int y, org.joml.Vector2f tangent, float depth) {
        boolean near(int otherX, int otherY, int radius) {
            return Math.hypot(x - otherX, y - otherY) < radius;
        }

        String label(String label) {
            if (tangent.length() >= .8f || depth == 0) return label;
            String direction = Component.translatable(depth > 0
                    ? "gui.mmdskin.body.pull_away" : "gui.mmdskin.body.pull_toward").getString();
            return label + "  " + direction;
        }

        void draw(GuiGraphics graphics, int alpha, boolean ready, boolean priority) {
            int rgb = (ready ? COLOR : 0xe7c085) & 0x00ffffff;
            int color = rgb | alpha << 24;
            int radius = priority ? 5 : 3;
            graphics.fill(x - radius, y - radius, x + radius + 1, y + radius + 1, rgb | (alpha / 5) << 24);
            graphics.fill(x - 1, y - 1, x + 2, y + 2, color);
            if (!ready) return;
            float distance = tangent.length();
            if (!(distance >= 0.8f) || !Float.isFinite(distance)) return;
            int length = Math.max(12, Math.min(34, Math.round(distance)));
            var pose = graphics.pose();
            pose.pushPose();
            pose.translate(x + 0.5f, y + 0.5f, 0);
            pose.mulPose(Axis.ZP.rotation((float) Math.atan2(tangent.y, tangent.x)));
            graphics.fill(4, 0, length, 1, color);
            for (int i = 1; i <= 4; i++) {
                graphics.fill(length - i, -i, length - i + 1, -i + 1, color);
                graphics.fill(length - i, i, length - i + 1, i + 1, color);
            }
            pose.popPose();
        }
    }
}
