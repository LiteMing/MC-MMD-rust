package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.api.BodyPreview;
import com.shiroha.mmdskin.player.sync.BodyPreviewClient;
import com.mojang.blaze3d.platform.InputConstants;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.config.ModelConfigData.ArrangementAnchor;
import com.shiroha.mmdskin.config.ModelConfigData.ClayStroke;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.RenderType;
import com.shiroha.mmdskin.compat.vr.VivecraftReflectionBridge;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.backend.gpu.GpuSkinningModelInstance;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.render.shader.ShaderConstants;
import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import com.shiroha.mmdskin.ui.selector.ClayHistoryPanel;
import com.shiroha.mmdskin.ui.selector.ModelGrabView;
import com.shiroha.mmdskin.ui.selector.BodyInteractionScreen;
import com.shiroha.mmdskin.ui.stage.StagePlaybackControlsScreen;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Matrix4dc;
import org.joml.Matrix4fc;
import org.joml.Vector2d;
import org.joml.Vector3d;
import org.lwjgl.glfw.GLFW;
import java.util.ArrayList;
import java.util.List;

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
    private static final float[] BONE_BUFFER = new float[16];
    private static final float[] CONTACT_BUFFER = new float[3];
    private static final long RETRY_NS = 150_000_000L;
    private static final long LOST_TARGET_NS = 350_000_000L;
    private static final float[] RAY_BUFFER = new float[6];
    private static final float[] HIT_BUFFER = new float[5];
    private static Grab held;
    private static ClayDrag clayDrag;

    private static final class ClayDrag {
        final Grab grab;
        final String bone;
        final int flags;
        final float patchRadius;
        final float sphereRadius;
        final Matrix4d boneFromWorld;
        final boolean bodyInteraction;
        final HeadDragConstraint headConstraint;
        final Vector3d offset = new Vector3d();

        ClayDrag(Grab grab, String bone, int flags, float patchRadius, float sphereRadius,
                 Matrix4d boneFromWorld, boolean bodyInteraction, HeadDragConstraint headConstraint) {
            this.grab = grab;
            this.bone = bone;
            this.flags = flags;
            this.patchRadius = patchRadius;
            this.sphereRadius = sphereRadius;
            this.boneFromWorld = boneFromWorld;
            this.bodyInteraction = bodyInteraction;
            this.headConstraint = headConstraint;
        }
    }

    public static ClayStroke finishClay(long handle) {
        ClayDrag drag = clayDrag;
        if (drag == null || drag.grab.handle() != handle) {
            clear();
            return null;
        }
        if (drag.bodyInteraction) {
            com.shiroha.mmdskin.ui.selector.TouchMacroManager.finishRecordingIfActive();
            NativeFunc.GetInst().ClearBodyInteractionGrab(handle, 0, true);
            clayDrag = null;
            clear();
            return null;
        }
        if (drag.offset.lengthSquared() < 0.0004) {
            clear();
            return null;
        }
        float[] anchor = new float[7];
        ArrangementAnchor releasedPose = null;
        if (NativeFunc.GetInst().ReleaseModelArrangement(handle, anchor)) {
            releasedPose = new ArrangementAnchor(anchor[0], anchor[1], anchor[2], anchor[3], anchor[4], anchor[5], anchor[6]);
            clayDrag = null;
        }
        clear();
        Vec3 contact = drag.grab.contact();
        return new ClayStroke(drag.bone,
                (float) drag.offset.x, (float) drag.offset.y, (float) drag.offset.z, 1f, drag.flags,
                drag.patchRadius, drag.sphereRadius, (float) contact.x, (float) contact.y, (float) contact.z)
                .withReleasedPose(releasedPose);
    }
    private static Input previousInput;
    private static long nextProbe;
    private static long lastSeen;

    private ModelGrabController() {}

    private enum Input { MOUSE, EDITOR, STAGE_TOUCH, STAGE_ARRANGEMENT, MAIN_HAND, OFF_HAND }
    private record Ray(Vec3 origin, Vec3 direction) {
        Vec3 at(double distance) {
            return origin.add(direction.scale(distance));
        }
    }

    private record Grab(LivingEntity entity, BaseModelInstance model, long handle, int bone, int material,
                        Vec3 contact, Vec3 modelPoint, double distance) {}

    static Pass begin(Camera camera, Matrix4fc view, Matrix4fc projection) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.isPaused() || !mc.isWindowActive()) {
            clear();
            return null;
        }

        boolean vr = FirstPersonManager.vrRuntime().isLocalPlayerInVr();
        var editor = mc.screen instanceof ModelGrabView viewScreen ? viewScreen : null;
        var stage = mc.screen instanceof StagePlaybackControlsScreen controls ? controls : null;
        if (mc.screen != null && editor == null && stage == null) {
            clear();
            return null;
        }
        Input input;
        if (stage != null) {
            input = stage.grabMousePosition(false) == null ? null
                    : stage.isArranging() ? Input.STAGE_ARRANGEMENT : Input.STAGE_TOUCH;
        } else if (editor != null && editor.grabMousePosition(false) != null) {
            input = Input.EDITOR;
        } else if (vr) {
            input = VR_MAIN.isDown() ? Input.MAIN_HAND : VR_OFF.isDown() ? Input.OFF_HAND : null;
        } else if (editor != null) {
            input = null;
        } else {
            input = MOUSE.isDown() && mc.mouseHandler.isMouseGrabbed() ? Input.MOUSE : null;
        }
        if (input == null) {
            clear();
            return null;
        }
        if (previousInput != input) {
            clear();
            previousInput = input;
        }
        long now = System.nanoTime();
        boolean sliding = editor instanceof BodyInteractionScreen body && body.sliding();
        if (!(editor instanceof BodyInteractionScreen) && held == null && now < nextProbe) return null;

        Ray ray;
        Ray dragRay = null;
        if (input == Input.MAIN_HAND || input == Input.OFF_HAND) {
            var hand = VivecraftReflectionBridge.getHandRay(mc.player, input == Input.OFF_HAND);
            if (hand == null) {
                clear();
                return null;
            }
            ray = new Ray(hand.origin(), hand.direction().normalize());
        } else {
            Vector2d pixel = stage != null ? stage.grabMousePosition(true)
                    : editor != null ? editor.grabMousePosition(true) : new Vector2d();
            if (pixel == null) return null;
            ray = viewRay(camera.getPosition(), view, projection, pixel);
            if (stage != null || editor != null) {
                Vector2d cursor = stage != null ? stage.grabMousePosition(false) : editor.grabMousePosition(false);
                if (cursor != pixel) dragRay = viewRay(camera.getPosition(), view, projection, cursor);
            }
        }
        if (ray == null || ray.direction().lengthSqr() < 0.9) return null;

        double reach = stage != null ? Math.max(REACH, mc.options.getEffectiveRenderDistance() * 16.0 * Math.sqrt(2.0))
                : editor != null ? 32.0 : vr ? VR_REACH : REACH;
        if (editor instanceof BodyInteractionScreen) {
            // The editor camera can orbit away from the player's eye.
            reach = Math.max(reach, camera.getPosition().distanceTo(mc.player.getEyePosition())
                    + com.shiroha.mmdskin.api.BodyInteractionApi.entityReach(mc.player));
        }
        Ray occlusionRay = held != null && dragRay != null ? dragRay : ray;
        if (held != null && stage != null) reach = Math.min(reach, held.distance() + stage.sphereRadius());
        var block = mc.level.clip(new ClipContext(occlusionRay.origin(), occlusionRay.at(reach),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
        double maxDistance = block.getType() == HitResult.Type.MISS ? reach
                : occlusionRay.origin().distanceTo(block.getLocation());
        if (held == null) nextProbe = now + RETRY_NS;
        return new Pass(ray, dragRay == null ? ray : dragRay, maxDistance, editor, stage, sliding ? null : held,
                camera.getPosition(), new Matrix4d(view));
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
            com.shiroha.mmdskin.ui.selector.TouchMacroManager.finishRecordingIfActive();
            NativeFunc.GetInst().SetModelTouch(held.handle(), -1, CONTACT_BUFFER, RAY_BUFFER, 0);
            held = null;
        }
        if (clayDrag != null) {
            if (clayDrag.bodyInteraction) {
                com.shiroha.mmdskin.ui.selector.TouchMacroManager.finishRecordingIfActive();
                NativeFunc.GetInst().ClearBodyInteractionGrab(clayDrag.grab.handle(), 0, true);
            } else {
                NativeFunc.GetInst().SetModelArrangementPreview(clayDrag.grab.handle(), -1, 0, 0, 0, 0,
                        0, 0, 0, 0, 0);
            }
            clayDrag = null;
        }
        previousInput = null;
        nextProbe = 0;
        lastSeen = 0;
    }

    static final class Pass {
        private final Ray ray;
        private final Ray dragRay;
        private final double reach;
        private final ModelGrabView editor;
        private final StagePlaybackControlsScreen stage;
        private final Grab initial;
        private Grab candidate;
        private Matrix4d modelFromWorld;
        private final Vec3 camera;
        private final Matrix4d view;
        private record BodyDraw(LivingEntity entity, BaseModelInstance model, Matrix4dc world, RenderScene scene) {}
        private final List<BodyDraw> bodyDraws;

        Pass(Ray ray, Ray dragRay, double reach, ModelGrabView editor, StagePlaybackControlsScreen stage,
             Grab initial, Vec3 camera, Matrix4d view) {
            this.camera = camera;
            this.view = view;
            this.ray = ray;
            this.dragRay = dragRay;
            this.reach = reach;
            this.editor = editor;
            this.stage = stage;
            bodyDraws = editor instanceof BodyInteractionScreen ? new ArrayList<>() : null;
            this.initial = initial;
        }

        void consider(LivingEntity entity, BaseModelInstance model, Matrix4dc worldFromModel, RenderScene scene) {
            if (editor instanceof BodyInteractionScreen body) {
                if (body.canPick(model.getModelHandle())) bodyDraws.add(new BodyDraw(entity, model, worldFromModel, scene));
                return;
            }
            considerHit(entity, model, worldFromModel, scene);
        }

        private void considerHit(LivingEntity entity, BaseModelInstance model, Matrix4dc worldFromModel, RenderScene scene) {
            long handle = model.getModelHandle();
            if (handle == 0 || (editor != null && !editor.grabsModel(handle))) return;
            if (initial != null && (initial.entity() != entity || initial.model() != model || initial.handle() != handle)) return;

            double nearest = candidate == null ? reach : candidate.distance();
            if (initial == null && stage == null && !(editor instanceof BodyInteractionScreen)) {
                var bounds = entity.getBoundingBox().inflate(0.85);
                if (!bounds.contains(ray.origin()) && bounds.clip(ray.origin(), ray.at(nearest)).isEmpty()) return;
            }

            Matrix4d inverse = new Matrix4d(worldFromModel).invert();
            if (!inverse.isFinite()) return;
            if (initial != null) {
                if (editor instanceof BodyInteractionScreen && reach < initial.distance() - 0.02) return;
                candidate = initial;
                modelFromWorld = inverse;
                return;
            }
            if (editor instanceof BodyInteractionScreen body) {
                var hit = body.grabHit();
                if (hit == null) return;
                var world = worldFromModel.transformPosition(new Vector3d(hit.point().x, hit.point().y, hit.point().z));
                double distance = ray.origin.distanceTo(new Vec3(world.x, world.y, world.z));
                if (distance > nearest || !Double.isFinite(distance)) return;
                candidate = new Grab(entity, model, handle, hit.bone(), hit.material(), hit.local(), hit.point(), distance);
                modelFromWorld = inverse;
                return;
            }
            Vector3d start = toModel(inverse, ray.origin());
            Vector3d end = toModel(inverse, ray.at(nearest));
            if (stage != null && !intersectsModelBounds(model, start, end)) return;
            RAY_BUFFER[0] = (float) start.x;
            RAY_BUFFER[1] = (float) start.y;
            RAY_BUFFER[2] = (float) start.z;
            RAY_BUFFER[3] = (float) end.x;
            RAY_BUFFER[4] = (float) end.y;
            RAY_BUFFER[5] = (float) end.z;
            HIT_BUFFER[4] = -1;
            int bone = NativeFunc.GetInst().RaycastModelGrab(handle, RAY_BUFFER, scene.isFirstPerson(), HIT_BUFFER);
            if (bone >= 0) {
                candidate = new Grab(entity, model, handle, bone, (int)HIT_BUFFER[4], new Vec3(HIT_BUFFER[0], HIT_BUFFER[1], HIT_BUFFER[2]),
                        Vec3.ZERO, nearest * HIT_BUFFER[3]);
                modelFromWorld = inverse;
            }
        }

        void finish() {
            try {
                if (editor instanceof BodyInteractionScreen body) {
                    // Resolve the frontmost visible PMX only after all eligible actors have drawn.
                    ModelPartPicker.finishFrame(body);
                    for (var draw : bodyDraws) considerHit(draw.entity(), draw.model(), draw.world(), draw.scene());
                }
                applyInteraction();
                if (editor instanceof BodyInteractionScreen body && candidate != null && held == candidate) {
                    body.confirmGrab();
                }
            } finally {
                if (stage != null) stage.finishModelDrag();
                else if (editor != null) editor.finishModelDrag();
            }
        }

        private void applyInteraction() {
            if (candidate == null) {
                if (editor instanceof BodyInteractionScreen body && body.sliding()) {
                    body.rejectStrokeHit();
                    return;
                }
                if (initial != null && (initial.entity().isRemoved()
                        || initial.model().getModelHandle() != initial.handle()
                        || (clayDrag == null || editor instanceof BodyInteractionScreen) && System.nanoTime() - lastSeen >= LOST_TARGET_NS)) {
                    clear();
                    if (editor instanceof BodyInteractionScreen body) body.lostGrab();
                }
                return;
            }
            if (editor instanceof BodyInteractionScreen body
                    && (!body.allowsDeformation(candidate.entity().getUUID())
                        || body.isClayMode() && !body.allowsPullPreview())) return;
            lastSeen = System.nanoTime();
            if ((stage != null && stage.isArranging()) || (editor != null && editor.isClayMode())) {
                previewClay();
                return;
            }
            double probeRadius = stage != null ? stage.sphereRadius()
                    : editor == null ? ClayHistoryPanel.defaultSphereRadius() : editor.sphereRadius();
            if (reach <= probeRadius) {
                clear();
                return;
            }
            // Place the ball partly outside the surface on contact. Preserve depth while dragging.
            double depth = Math.min(candidate.distance() - probeRadius * 0.6, reach - probeRadius);
            Vec3 center = dragRay.at(Math.max(0.0, depth));
            Vector3d local = toModel(modelFromWorld, center);
            Vec3 direction = dragRay.direction();
            Vector3d inward = modelFromWorld.transformDirection(new Vector3d(direction.x, direction.y, direction.z));
            float radius = (float) (inward.length() * probeRadius);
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
            if (editor instanceof BodyInteractionScreen body) {
                if (held == null || held.handle() != candidate.handle()) BodyPreviewClient.yieldPhysical(candidate.entity().getUUID());
                String bone = NativeFunc.GetInst().GetBoneName(candidate.handle(), candidate.bone());
                body.previewPhysical(new BodyPreview.Stroke(bone,
                        new Point(CONTACT_BUFFER[0], CONTACT_BUFFER[1], CONTACT_BUFFER[2]),
                        new Point(RAY_BUFFER[0], RAY_BUFFER[1], RAY_BUFFER[2]),
                        new Point(RAY_BUFFER[3], RAY_BUFFER[4], RAY_BUFFER[5]), radius));
            }
            NativeFunc.GetInst().SetModelTouch(candidate.handle(), candidate.bone(), CONTACT_BUFFER, RAY_BUFFER, radius);
            if (editor instanceof BodyInteractionScreen body) {
                com.shiroha.mmdskin.ui.selector.TouchMacroManager.yieldForManualInteraction(candidate.entity().getUUID());
                com.shiroha.mmdskin.ui.selector.TouchMacroManager.recordTouchFrame(
                        candidate.entity(), body.selectedModelName(), candidate.handle(), candidate.bone(),
                        CONTACT_BUFFER[0], CONTACT_BUFFER[1], CONTACT_BUFFER[2],
                        RAY_BUFFER[0], RAY_BUFFER[1], RAY_BUFFER[2],
                        RAY_BUFFER[3], RAY_BUFFER[4], RAY_BUFFER[5], radius);
            }
            held = candidate;
            if (!(editor != null && editor.cursorOnly() || stage != null && stage.cursorOnly())) {
                drawProbe(center.subtract(camera), probeRadius);
            }
        }

        private void previewClay() {
            double depth = Math.min(candidate.distance(), reach);
            Vec3 point = dragRay.at(depth);
            NativeFunc nativeFunc = NativeFunc.GetInst();
            if (clayDrag == null) {
                String bone = nativeFunc.GetBoneName(candidate.handle(), candidate.bone());
                if (!nativeFunc.GetBoneTransformByIndex(candidate.handle(), candidate.bone(), BONE_BUFFER)) return;
                Matrix4d boneFromWorld = new Matrix4d(new org.joml.Matrix4f().set(BONE_BUFFER))
                        .invert().mul(modelFromWorld);
                if (!boneFromWorld.isFinite()) return;
                if (stage != null) {
                    var models = ClientRenderRuntime.get().modelDiagnostics().loadedModels();
                    var target = models.stream().filter(model -> model.modelInstance() == candidate.model()
                                    && model.modelInstance().getModelHandle() == candidate.handle())
                            .findFirst().orElse(null);
                    if (target == null || target.modelName().isBlank()) return;
                    stage.showArrangement(target);
                }
                float patchRadius = stage != null ? stage.patchRadius() : editor.patchRadius();
                float sphereRadius = stage != null ? stage.sphereRadius() : editor.sphereRadius();
                int flags = (stage != null ? stage.arrangementFlags() : editor.arrangementFlags()) | ClayStroke.LINKED_PULL;
                boolean bodyInteraction = editor instanceof BodyInteractionScreen;
                HeadDragConstraint headConstraint = bodyInteraction
                        ? HeadDragConstraint.create(nativeFunc, candidate.handle(), bone,
                                new Matrix4d(new org.joml.Matrix4f().set(BONE_BUFFER)), System.nanoTime())
                        : null;
                Vec3 direction = ray.direction();
                double scale = modelFromWorld.transformDirection(new Vector3d(direction.x, direction.y, direction.z)).length();
                clayDrag = new ClayDrag(candidate, bone, flags,
                        (float) (patchRadius * scale), (float) (sphereRadius * scale), boneFromWorld,
                        bodyInteraction, headConstraint);
            }
            // Stage motion can move the camera while the left button is down.
            Vec3 delta = point.subtract(ray.at(depth));
            double maxPull = (clayDrag.flags & ClayStroke.STRETCH) != 0 ? 0.65 : 1.5;
            if (delta.lengthSqr() > maxPull * maxPull) delta = delta.normalize().scale(maxPull);
            clayDrag.boneFromWorld.transformDirection(new Vector3d(delta.x, delta.y, delta.z), clayDrag.offset);
            if (!clayDrag.offset.isFinite()) {
                clear();
                return;
            }
            if (editor instanceof BodyInteractionScreen body) {
                Vector3d modelDelta = modelFromWorld.transformDirection(new Vector3d(delta.x, delta.y, delta.z));
                if (!modelDelta.isFinite()) {
                    clear();
                    return;
                }
                Vector3d pull = new Vector3d(modelDelta);
                if (clayDrag.headConstraint != null) {
                    Vector3d constrained = clayDrag.headConstraint.constrainLocalOffset(clayDrag.offset, System.nanoTime());
                    pull = clayDrag.headConstraint.toModelDirection(constrained);
                }
                BodyPullPose.posedFromRest(candidate.handle()).transformInverse(pull);
                body.samplePull(new Point((float) pull.x, (float) pull.y, (float) pull.z));
                if (body.isArmPull()) {
                    BodyPreviewClient.end();
                    nativeFunc.ClearBodyInteractionGrab(candidate.handle(), 0, false);
                    held = candidate;
                    return;
                }
                Vec3 contact = clayDrag.grab.contact();
                Vec3 hitModel = clayDrag.grab.modelPoint();
                double scale = modelFromWorld.transformDirection(new Vector3d(1.0, 0.0, 0.0)).length();
                float clothRadiusModel = (float) (body.clothGrabRadius() * (Double.isFinite(scale) && scale > 1e-4 ? scale : 11.11));
                body.previewPhysical(new BodyPreview.Grab(clayDrag.bone,
                        new Point((float) modelDelta.x, (float) modelDelta.y, (float) modelDelta.z),
                        new Point((float) hitModel.x, (float) hitModel.y, (float) hitModel.z),
                        new Point((float) contact.x, (float) contact.y, (float) contact.z), clothRadiusModel));
                nativeFunc.SetBodyInteractionGrab(candidate.handle(), 0, candidate.bone(),
                        (float) modelDelta.x, (float) modelDelta.y, (float) modelDelta.z,
                        (float) hitModel.x, (float) hitModel.y, (float) hitModel.z,
                        (float) contact.x, (float) contact.y, (float) contact.z,
                        clothRadiusModel);
                com.shiroha.mmdskin.ui.selector.TouchMacroManager.yieldForManualInteraction(candidate.entity().getUUID());
                com.shiroha.mmdskin.ui.selector.TouchMacroManager.recordGrabFrame(
                        candidate.entity(), body.selectedModelName(), candidate.handle(), candidate.bone(),
                        (float) modelDelta.x, (float) modelDelta.y, (float) modelDelta.z,
                        (float) hitModel.x, (float) hitModel.y, (float) hitModel.z,
                        (float) contact.x, (float) contact.y, (float) contact.z,
                        clothRadiusModel);
                held = candidate;
                return;
            }
            Vec3 contact = clayDrag.grab.contact();
            nativeFunc.SetModelArrangementPreview(candidate.handle(), candidate.bone(),
                    (float) clayDrag.offset.x, (float) clayDrag.offset.y, (float) clayDrag.offset.z, clayDrag.flags,
                    clayDrag.patchRadius, clayDrag.sphereRadius, (float) contact.x, (float) contact.y, (float) contact.z);
            held = candidate;
        }

        private void drawProbe(Vec3 relative, double radius) {
            var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
            var lines = RenderType.debugLineStrip(1.5);
            var pose = new PoseStack();
            pose.mulPoseMatrix(new org.joml.Matrix4f().set(view));
            for (int axis = 0; axis < 3; axis++) {
                var vertices = buffers.getBuffer(lines);
                for (int i = 0; i <= 24; i++) {
                    double angle = i * (2 * Math.PI / 24);
                    double u = Math.cos(angle) * radius;
                    double v = Math.sin(angle) * radius;
                    float x = (float) (relative.x + (axis == 0 ? 0 : u));
                    float y = (float) (relative.y + (axis == 0 ? u : axis == 1 ? 0 : v));
                    float z = (float) (relative.z + (axis == 2 ? 0 : v));
                    vertices.vertex(pose.last().pose(), x, y, z).color(155, 222, 255, 185).endVertex();
                }
                buffers.endBatch(lines);
            }
        }

        private static boolean intersectsModelBounds(BaseModelInstance model, Vector3d start, Vector3d end) {
            boolean gpu = model instanceof GpuSkinningModelInstance;
            float[] bounds = model.renderBounds(gpu ? ShaderConstants.MAX_BONES : 0, gpu ? Integer.MAX_VALUE : 0);
            if (bounds == null) return true;
            var box = new AABB(bounds[0], bounds[1], bounds[2], bounds[3], bounds[4], bounds[5]).inflate(0.01);
            var from = new Vec3(start.x, start.y, start.z);
            return box.contains(from) || box.clip(from, new Vec3(end.x, end.y, end.z)).isPresent();
        }

        private static Vector3d toModel(Matrix4d modelFromWorld, Vec3 pos) {
            return modelFromWorld.transformPosition(new Vector3d(pos.x, pos.y, pos.z));
        }
    }
}
