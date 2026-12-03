package com.shiroha.mmdskin.player.render;

import com.mojang.blaze3d.platform.InputConstants;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.ModelConfigData.ClayStroke;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.RenderType;
import com.shiroha.mmdskin.compat.vr.VivecraftReflectionBridge;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.ui.selector.MaterialVisibilityScreen;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Matrix4dc;
import org.joml.Matrix4fc;
import org.joml.Vector2d;
import org.joml.Vector3d;
import org.lwjgl.glfw.GLFW;

/** Client-local model manipulation. The render pass supplies the same transform used to draw the mesh. */
public final class ModelGrabController {
    private static final String KEY_CATEGORY = "key.categories.mmdskin";
    public static final KeyMapping MOUSE = new KeyMapping("key.mmdskin.grab_model",
            InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_4, KEY_CATEGORY);
    public static final KeyMapping VR_MAIN = new KeyMapping("key.mmdskin.grab_model_main",
            InputConstants.UNKNOWN.getValue(), KEY_CATEGORY);
    public static final KeyMapping VR_OFF = new KeyMapping("key.mmdskin.grab_model_off",
            InputConstants.UNKNOWN.getValue(), KEY_CATEGORY);

    private static final double REACH = 4d;
    private static final double VR_REACH = 0.45;
    private static final double PROBE_RADIUS = 0.095;
    private static final float[] BONE_BUFFER = new float[16];
    private static final float[] CONTACT_BUFFER = new float[3];
    private static final long RETRY_NS = 150_000_000L;
    private static final long LOST_TARGET_NS = 350_000_000L;
    private static final float[] RAY_BUFFER = new float[6];
    private static final float[] HIT_BUFFER = new float[4];
    private static Grab held;
    private static ClayDrag clayDrag;

    private static final class ClayDrag {
        final Grab grab;
        final Vec3 origin;
        final String bone;
        final Vector3d offset = new Vector3d();

        ClayDrag(Grab grab, Vec3 origin, String bone) {
            this.grab = grab;
            this.origin = origin;
            this.bone = bone;
        }
    }

    public static ClayStroke finishClay(long handle) {
        ClayDrag drag = clayDrag;
        clear();
        if (drag == null || drag.grab.handle() != handle || drag.offset.lengthSquared() < 0.0004) return null;
        return new ClayStroke(drag.bone,
                (float) drag.offset.x, (float) drag.offset.y, (float) drag.offset.z, 1f);
    }
    private static Input previousInput;
    private static long nextProbe;
    private static long lastSeen;

    private ModelGrabController() {}

    private enum Input { MOUSE, EDITOR, MAIN_HAND, OFF_HAND }
    private record Ray(Vec3 origin, Vec3 direction) {
        Vec3 at(double distance) {
            return origin.add(direction.scale(distance));
        }
    }

    private record Grab(LivingEntity entity, BaseModelInstance model, long handle, int bone,
                        Vec3 contact, double distance) {}

    static Pass begin(Camera camera, Matrix4fc view, Matrix4fc projection) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.isPaused() || !mc.isWindowActive()) {
            clear();
            return null;
        }

        boolean vr = FirstPersonManager.vrRuntime().isLocalPlayerInVr();
        var editor = mc.screen instanceof MaterialVisibilityScreen materialScreen ? materialScreen : null;
        if (mc.screen != null && editor == null) {
            clear();
            return null;
        }
        Input input = vr ? (VR_MAIN.isDown() ? Input.MAIN_HAND : VR_OFF.isDown() ? Input.OFF_HAND : null)
                : editor != null ? (editor.grabMousePosition() == null ? null : Input.EDITOR)
                : MOUSE.isDown() && mc.mouseHandler.isMouseGrabbed() ? Input.MOUSE : null;
        if (input == null) {
            clear();
            return null;
        }
        if (previousInput != input) {
            clear();
            previousInput = input;
        }
        long now = System.nanoTime();
        if (held == null && now < nextProbe) return null;

        Ray ray;
        if (input == Input.MAIN_HAND || input == Input.OFF_HAND) {
            var hand = VivecraftReflectionBridge.getHandRay(mc.player, input == Input.OFF_HAND);
            if (hand == null) {
                clear();
                return null;
            }
            ray = new Ray(hand.origin(), hand.direction().normalize());
        } else {
            Vector2d pixel = editor == null ? new Vector2d() : editor.grabMousePosition();
            if (pixel == null) return null;
            ray = viewRay(camera.getPosition(), view, projection, pixel);
        }
        if (ray == null || ray.direction().lengthSqr() < 0.9) return null;

        double reach = vr ? VR_REACH : REACH;
        var block = mc.level.clip(new ClipContext(ray.origin(), ray.at(reach),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
        double maxDistance = block.getType() == HitResult.Type.MISS ? reach : ray.origin().distanceTo(block.getLocation());
        if (held == null) nextProbe = now + RETRY_NS;
        return new Pass(ray, maxDistance, editor, held, camera.getPosition(), new Matrix4d(view));
    }

    private static Ray viewRay(Vec3 camera, Matrix4fc view, Matrix4fc projection, Vector2d ndc) {
        Matrix4d fromClip = new Matrix4d(projection).mul(new Matrix4d(view)).invert();
        Vector3d near = fromClip.transformProject(new Vector3d(ndc.x, ndc.y, -1));
        Vector3d farther = fromClip.transformProject(new Vector3d(ndc.x, ndc.y, 0.5));
        Vec3 origin = camera.add(near.x, near.y, near.z);
        Vec3 direction = new Vec3(farther.x - near.x, farther.y - near.y, farther.z - near.z).normalize();
        return direction.lengthSqr() > 0.9 ? new Ray(origin, direction) : null;
    }

    public static void clear() {
        if (held != null) {
            NativeFunc.GetInst().SetModelTouch(held.handle(), -1, CONTACT_BUFFER, RAY_BUFFER, 0);
            held = null;
        }
        if (clayDrag != null) {
            NativeFunc.GetInst().SetModelClayPreview(clayDrag.grab.handle(), -1, 0, 0, 0);
            clayDrag = null;
        }
        previousInput = null;
        nextProbe = 0;
        lastSeen = 0;
    }

    static final class Pass {
        private final Ray ray;
        private final double reach;
        private final MaterialVisibilityScreen editor;
        private final Grab initial;
        private Grab candidate;
        private Matrix4d modelFromWorld;
        private final Vec3 camera;
        private final Matrix4d view;

        Pass(Ray ray, double reach, MaterialVisibilityScreen editor, Grab initial, Vec3 camera, Matrix4d view) {
            this.camera = camera;
            this.view = view;
            this.ray = ray;
            this.reach = reach;
            this.editor = editor;
            this.initial = initial;
        }

        void consider(LivingEntity entity, BaseModelInstance model, Matrix4dc worldFromModel, RenderScene scene) {
            long handle = model.getModelHandle();
            if (handle == 0 || (editor != null && !editor.grabsModel(handle))) return;
            if (initial != null && (initial.entity() != entity || initial.model() != model || initial.handle() != handle)) return;

            double nearest = candidate == null ? reach : candidate.distance();
            if (initial == null) {
                var bounds = entity.getBoundingBox().inflate(0.85);
                if (!bounds.contains(ray.origin()) && bounds.clip(ray.origin(), ray.at(nearest)).isEmpty()) return;
            }

            Matrix4d inverse = new Matrix4d(worldFromModel).invert();
            if (!inverse.isFinite()) return;
            if (initial != null) {
                candidate = initial;
                modelFromWorld = inverse;
                return;
            }
            Vector3d start = toModel(inverse, ray.origin());
            Vector3d end = toModel(inverse, ray.at(nearest));
            RAY_BUFFER[0] = (float) start.x;
            RAY_BUFFER[1] = (float) start.y;
            RAY_BUFFER[2] = (float) start.z;
            RAY_BUFFER[3] = (float) end.x;
            RAY_BUFFER[4] = (float) end.y;
            RAY_BUFFER[5] = (float) end.z;
            int bone = NativeFunc.GetInst().RaycastModelGrab(handle, RAY_BUFFER, scene.isFirstPerson(), HIT_BUFFER);
            if (bone >= 0) {
                candidate = new Grab(entity, model, handle, bone, new Vec3(HIT_BUFFER[0], HIT_BUFFER[1], HIT_BUFFER[2]),
                        nearest * HIT_BUFFER[3]);
                modelFromWorld = inverse;
            }
        }

        void finish() {
            if (candidate == null) {
                if (initial != null && (initial.entity().isRemoved()
                        || initial.model().getModelHandle() != initial.handle()
                        || clayDrag == null && System.nanoTime() - lastSeen >= LOST_TARGET_NS)) {
                    clear();
                }
                return;
            }
            lastSeen = System.nanoTime();
            if (editor != null && editor.isClayMode()) {
                previewClay();
                return;
            }
            if (reach <= PROBE_RADIUS) {
                clear();
                return;
            }
            // Place the ball partly outside the surface on contact. Preserve depth while dragging.
            double depth = Math.min(candidate.distance() - PROBE_RADIUS * 0.6, reach - PROBE_RADIUS);
            Vec3 center = ray.at(Math.max(0.0, depth));
            Vector3d local = toModel(modelFromWorld, center);
            Vec3 direction = ray.direction();
            Vector3d inward = modelFromWorld.transformDirection(new Vector3d(direction.x, direction.y, direction.z));
            float radius = (float) (inward.length() * PROBE_RADIUS);
            inward.normalize();
            Vec3 contact = candidate.contact();
            CONTACT_BUFFER[0] = (float) contact.x;
            CONTACT_BUFFER[1] = (float) contact.y;
            CONTACT_BUFFER[2] = (float) contact.z;
            RAY_BUFFER[0] = (float) local.x;
            RAY_BUFFER[1] = (float) local.y;
            RAY_BUFFER[2] = (float) local.z;
            RAY_BUFFER[3] = (float) inward.x;
            RAY_BUFFER[4] = (float) inward.y;
            RAY_BUFFER[5] = (float) inward.z;
            NativeFunc.GetInst().SetModelTouch(candidate.handle(), candidate.bone(), CONTACT_BUFFER, RAY_BUFFER, radius);
            held = candidate;
            drawProbe(center.subtract(camera));
        }

        private void previewClay() {
            Vec3 point = ray.at(Math.min(candidate.distance(), reach));
            NativeFunc nativeFunc = NativeFunc.GetInst();
            if (clayDrag == null) {
                String bone = nativeFunc.GetBoneName(candidate.handle(), candidate.bone());
                if (bone == null || bone.isBlank()) return;
                clayDrag = new ClayDrag(candidate, point, bone);
            }
            if (!nativeFunc.GetBoneTransform(candidate.handle(), clayDrag.bone, BONE_BUFFER)) return;
            Vec3 delta = point.subtract(clayDrag.origin);
            if (delta.lengthSqr() > 0.65 * 0.65) delta = delta.normalize().scale(0.65);
            modelFromWorld.transformDirection(new Vector3d(delta.x, delta.y, delta.z), clayDrag.offset);
            new Matrix4d(new org.joml.Matrix4f().set(BONE_BUFFER)).invert().transformDirection(clayDrag.offset);
            if (!clayDrag.offset.isFinite()) {
                clear();
                return;
            }
            nativeFunc.SetModelClayPreview(candidate.handle(), candidate.bone(),
                    (float) clayDrag.offset.x, (float) clayDrag.offset.y, (float) clayDrag.offset.z);
            held = candidate;
        }

        private void drawProbe(Vec3 relative) {
            var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
            var lines = RenderType.debugLineStrip(1.5);
            var pose = new PoseStack();
            pose.mulPoseMatrix(new org.joml.Matrix4f().set(view));
            for (int axis = 0; axis < 3; axis++) {
                var vertices = buffers.getBuffer(lines);
                for (int i = 0; i <= 24; i++) {
                    double angle = i * (2 * Math.PI / 24);
                    double u = Math.cos(angle) * PROBE_RADIUS;
                    double v = Math.sin(angle) * PROBE_RADIUS;
                    float x = (float) (relative.x + (axis == 0 ? 0 : u));
                    float y = (float) (relative.y + (axis == 0 ? u : axis == 1 ? 0 : v));
                    float z = (float) (relative.z + (axis == 2 ? 0 : v));
                    vertices.vertex(pose.last().pose(), x, y, z).color(155, 222, 255, 185).endVertex();
                }
                buffers.endBatch(lines);
            }
        }

        private static Vector3d toModel(Matrix4d modelFromWorld, Vec3 pos) {
            return modelFromWorld.transformPosition(new Vector3d(pos.x, pos.y, pos.z));
        }
    }
}
