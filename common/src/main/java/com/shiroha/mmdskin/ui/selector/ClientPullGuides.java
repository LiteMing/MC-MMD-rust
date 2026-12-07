package com.shiroha.mmdskin.ui.selector;

import com.mojang.math.Axis;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.api.BodyPullGuides.Guide;
import com.shiroha.mmdskin.api.BodyPullGuides.Reply;
import com.shiroha.mmdskin.api.BodyPullGuides.Request;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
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
import java.util.function.Predicate;
import java.util.regex.Pattern;
import net.minecraft.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import static org.lwjgl.opengl.GL33C.*;
import static org.lwjgl.opengl.GL31C.GL_COPY_READ_BUFFER;
import static org.lwjgl.opengl.GL42C.GL_COPY_READ_BUFFER_BINDING;

/** Discovery anchors follow the posed mesh. Persistent cues come from the pixel under the cursor. */
final class ClientPullGuides {
    private static Predicate<Request> transport = request -> false;
    private static final long QUERY_INTERVAL = 350;
    private static final long HOVER_INTERVAL = 80;
    private static final int COLOR = 0xff8acbff;
    private final BodyInteractionScreen owner;
    private final Map<Long, Target> targets = new LinkedHashMap<>();
    private final List<Cue> discovery = new ArrayList<>();
    private long started, session, nextHover;
    private int sampleX, sampleY;
    private ModelPartPicker.Hit hover;

    ClientPullGuides(BodyInteractionScreen owner) { this.owner = owner; }

    static void bind(Predicate<Request> sender) { transport = sender; }

    void accept(Reply reply) {
        var request = reply.request();
        if (request.session() != session) return;
        for (var target : targets.values()) {
            if (!target.actor.uuid().equals(request.target()) || !target.actor.modelName().equals(request.model())) continue;
            if (!target.rules.equals(reply.guides())) {
                target.rules = reply.guides();
                target.selectors = target.rules.stream().map(Selector::new).toList();
                target.meshes = null;
            }
        }
    }

    boolean requested(long handle) {
        var target = targets.get(handle);
        return started != 0 && target != null && !target.selectors.isEmpty()
                && MorphDragGesture.guideAlpha(Util.getMillis() - started) >= 4;
    }

    void draw(GuiGraphics graphics, Font font, boolean enabled, Map<Long, ModelEntityTarget> nearby, int x, int y) {
        if (!enabled) {
            stop();
            return;
        }
        long now = Util.getMillis();
        if (started == 0) {
            started = now;
            session = BodyInteractionScreen.ContactAttempt.nextId();
        }
        targets.keySet().removeIf(handle -> !nearby.containsKey(handle) || !owner.canShowMorphCenters(handle));
        nearby.forEach((handle, actor) -> {
            if (!owner.canShowMorphCenters(handle)) return;
            var target = targets.compute(handle, (key, previous) ->
                    previous != null && previous.actor.uuid().equals(actor.uuid()) && previous.actor.modelName().equals(actor.modelName())
                            ? previous : new Target(actor));
            if (now >= target.nextQuery) {
                target.nextQuery = now + QUERY_INTERVAL;
                transport.test(new Request(session, actor.uuid(), actor.modelName()));
            }
        });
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
                if (current != null && Math.hypot(current.x - cue.x, current.y - cue.y) < 12) continue;
                cue.draw(graphics, alpha);
            }
        }
        discovery.clear();
        if (current != null) {
            current.draw(graphics, 255);
            var name = current.label();
            var label = new MorphCallouts.Label(new Marker(hover.surface().model(), 0, current.x, current.y, 0), name, font.width(name));
            MorphCallouts.draw(graphics, font, MorphCallouts.layout(List.of(label), owner.width, owner.height,
                    font.lineHeight + 6, (left, top) -> top >= 32));
        }
    }

    void stop() {
        started = session = nextHover = 0;
        hover = null;
        targets.clear();
        discovery.clear();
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
        for (Selector selector : target.selectors) {
            if (!selector.materialMatches(hover.material(), material) || !selector.boneMatches(bone)
                    || !selector.contains(hover.restPosition())) continue;
            Guide guide = selector.guide;
            var direction = guide.direction();
            float step = guide.threshold();
            var delta = surface.clipFromModel().transform(new Vector4f(direction.x()*step, direction.y()*step, direction.z()*step, 0));
            if (delta.isFinite()) return new Cue(sampleX, sampleY, surface.clipPoint(), delta, guide, owner.width, owner.height);
        }
        return null;
    }

    void capture(long handle, int positions, int indexSize, ByteBuffer meshes, int meshCount,
                 AlphaResolver alpha, FloatBuffer view, FloatBuffer projection) {
        if (!requested(handle) || positions == 0) return;
        Target target = targets.get(handle);
        var visible = new ArrayList<Integer>();
        for (int mesh = 0; mesh < meshCount; mesh++) {
            int base = mesh * 20;
            if (meshes.get(base + 16) != 0 && alpha.resolve(meshes.getInt(base), meshes.getFloat(base + 12)) >= .02f) {
                visible.add(mesh);
            }
        }
        if (!visible.equals(target.meshes)) {
            target.anchors = resolveAnchors(handle, indexSize, meshes, visible, target.selectors);
            target.meshes = visible;
        }
        if (target.anchors.isEmpty()) return;
        var clipFromModel = new Matrix4f().set(0, projection).mul(new Matrix4f().set(0, view));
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
                var direction = anchor.guide.direction();
                float step = anchor.guide.threshold();
                var origin = clipFromModel.transform(point);
                var delta = clipFromModel.transform(new Vector4f(direction.x(), direction.y(), direction.z(), 0));
                if (!origin.isFinite() || origin.w <= 1e-6f || Math.abs(origin.x) >= origin.w || Math.abs(origin.y) >= origin.w
                        || Math.abs(origin.z) > origin.w || !delta.isFinite()) continue;
                int x = (int) ((1 + origin.x / origin.w) * owner.width * .5f);
                int y = (int) ((1 - origin.y / origin.w) * owner.height * .5f);
                if (y >= 32) discovery.add(new Cue(x, y, origin, delta.mul(step), anchor.guide, owner.width, owner.height));
            }
        } finally {
            glBindBuffer(GL_COPY_READ_BUFFER, previous);
        }
    }

    private record Selector(Guide guide, Pattern material, Pattern bone) {
        Selector(Guide guide) {
            this(guide, guide.material().isEmpty() ? null : Pattern.compile(guide.material()),
                    guide.bone().isEmpty() ? null : Pattern.compile(guide.bone()));
        }
        boolean materialMatches(int index, String name) {
            return (guide.materialIndex() < 0 || guide.materialIndex() == index)
                    && (material == null || name != null && material.matcher(name).matches());
        }
        boolean boneMatches(String name) { return bone == null || name != null && bone.matcher(name).matches(); }
        boolean contains(Vec3 point) {
            var min = guide.min();
            var max = guide.max();
            return min == null || point != null && point.x >= min.x() && point.x <= max.x()
                    && point.y >= min.y() && point.y <= max.y() && point.z >= min.z() && point.z <= max.z();
        }
    }

    private static final class Target {
        final ModelEntityTarget actor;
        long nextQuery;
        List<Guide> rules = List.of();
        List<Selector> selectors = List.of();
        List<Integer> meshes;
        List<Anchor> anchors = List.of();
        Target(ModelEntityTarget actor) { this.actor = actor; }
    }

    private record Anchor(Guide guide, int a, int b, int c, Vec3 center) {}

    private static List<Anchor> resolveAnchors(long handle, int indexSize, ByteBuffer meshes,
                                               List<Integer> visible, List<Selector> selectors) {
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
            return resolveAnchors(handle, indexSize, meshes, visible, selectors, indices, buffer.asFloatBuffer(), count, vertices);
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }

    private static List<Anchor> resolveAnchors(long handle, int indexSize, ByteBuffer meshes, List<Integer> visible,
                                               List<Selector> selectors, ByteBuffer indices, FloatBuffer positions,
                                               long count, long vertices) {
        var nativeFunc = NativeFunc.GetInst();
        var result = new ArrayList<Anchor>();
        for (Selector selector : selectors) {
            var matches = new ArrayList<Anchor>();
            double x = 0, y = 0, z = 0;
            var boneNames = new java.util.HashMap<Integer, String>();
            for (int mesh : visible) {
                int base = mesh * 20, material = meshes.getInt(base);
                if (!selector.materialMatches(material, nativeFunc.GetMaterialName(handle, material))) continue;
                int start = meshes.getInt(base + 4), end = start + meshes.getInt(base + 8);
                if (start < 0 || end > count) continue;
                for (int first = start; first + 2 < end; first += 3) {
                    int a = index(indices, indexSize, first), b = index(indices, indexSize, first + 1);
                    int c = index(indices, indexSize, first + 2);
                    if (a < 0 || b < 0 || c < 0 || a >= vertices || b >= vertices || c >= vertices) continue;
                    var center = new Vec3(mean(positions, a,b,c,0), mean(positions,a,b,c,1), mean(positions,a,b,c,2));
                    if (!selector.contains(center)) continue;
                    if (selector.bone != null) {
                        int bone = nativeFunc.GetTriangleContactBone(handle, first, 1f/3, 1f/3, 1f/3);
                        String name = boneNames.computeIfAbsent(bone, index -> index < 0 ? "" : nativeFunc.GetBoneName(handle, index));
                        if (!selector.boneMatches(name)) continue;
                    }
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

    private record Cue(int x, int y, org.joml.Vector2f tangent, float depth, Guide guide) {
        Cue(int x, int y, Vector4f origin, Vector4f delta, Guide guide, int width, int height) {
            this(x, y, MorphSurface.screenTangent(origin, delta, width, height), delta.w, guide);
        }

        String label() {
            if (tangent.length() >= .8f || depth == 0) return guide.label();
            String direction = Component.translatable(depth > 0
                    ? "gui.mmdskin.body.pull_away" : "gui.mmdskin.body.pull_toward").getString();
            return guide.label() + "  " + direction;
        }

        void draw(GuiGraphics graphics, int alpha) {
            int color = (COLOR & 0x00ffffff) | alpha << 24;
            graphics.fill(x - 3, y - 3, x + 4, y + 4, (COLOR & 0x00ffffff) | (alpha / 5) << 24);
            graphics.fill(x - 1, y - 1, x + 2, y + 2, color);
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
