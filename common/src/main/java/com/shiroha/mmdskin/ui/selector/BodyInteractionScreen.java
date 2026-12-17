package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import com.shiroha.mmdskin.render.pipeline.BodyMorphTransitionClient;

import com.mojang.blaze3d.platform.InputConstants;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.api.BodyContactWatch;
import com.shiroha.mmdskin.api.BodyInteractionApi;
import com.shiroha.mmdskin.api.BodyPullGuides;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.api.BodyInteractionApi.GestureDecision;
import com.shiroha.mmdskin.api.BodyInteractionApi.GestureStatus;
import com.shiroha.mmdskin.api.BodyInteractionApi.PullFeedback;
import com.shiroha.mmdskin.api.BodyInteractionApi.Sample;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.entity.NearbyMmdEntities;
import com.shiroha.mmdskin.player.render.ModelGrabController;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper.AlphaResolver;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import com.shiroha.mmdskin.ui.CursorOnlyScreen;
import com.shiroha.mmdskin.util.KeyMappingUtil;
import net.minecraft.client.KeyMapping;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector2d;
import org.joml.Vector3f;
import java.util.UUID;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.HashSet;
import java.util.Set;
import java.util.Map;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

public final class BodyInteractionScreen extends CursorOnlyScreen implements ModelGrabView {
    private static final double BROWSE_RANGE = 4.0;
    static final float DEFAULT_TOUCH_SPHERE_RADIUS = 0.04f;
    static final float MIN_TOUCH_SPHERE_RADIUS = 0.005f;
    static final float MAX_TOUCH_SPHERE_RADIUS = 0.40f;
    static final float DEFAULT_CLOTH_GRAB_RADIUS = 0.55f;
    static final float MIN_CLOTH_GRAB_RADIUS = 0.10f;
    static final float MAX_CLOTH_GRAB_RADIUS = 1.20f;
    private static final long TOUCH_RADIUS_HINT_MS = 1200L;
    private static float touchSphereRadius = DEFAULT_TOUCH_SPHERE_RADIUS;
    private static float clothGrabRadius = DEFAULT_CLOTH_GRAB_RADIUS;
    public static final KeyMapping OPEN = new KeyMapping("key.mmdskin.body_interaction",
            InputConstants.Type.MOUSE, org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_MIDDLE, "key.categories.mmdskin");
    private static final HotkeyPress HOTKEY = new HotkeyPress();
    private static Consumer<Sample> transport = sample -> {};
    public static void bindTransport(Consumer<Sample> send) { transport = send; }
    private static Predicate<BodyContactWatch.Request> watchTransport = request -> false;
    public static void bindContactWatch(Predicate<BodyContactWatch.Request> send) { watchTransport = send; }

    public static void receiveContactWatch(BodyContactWatch.Decision decision) {
        if (Minecraft.getInstance().screen instanceof BodyInteractionScreen body) body.onContactWatch(decision);
    }

    public static void receivePullFeedback(PullFeedback feedback) {
        if (Minecraft.getInstance().screen instanceof BodyInteractionScreen body) body.onPullFeedback(feedback);
    }

    public static void receiveGestureDecision(GestureDecision decision) {
        if (Minecraft.getInstance().screen instanceof BodyInteractionScreen body) body.onGestureDecision(decision);
    }

    public static void bindPullGuides(Predicate<BodyPullGuides.Request> send) { ClientPullGuides.bind(send); }

    public static void receivePullGuides(BodyPullGuides.Reply reply) {
        if (Minecraft.getInstance().screen instanceof BodyInteractionScreen body) body.pullGuides.accept(reply);
    }

    private final Map<Long, ModelEntityTarget> nearby = new LinkedHashMap<>();
    private long handle;
    private ModelEntityTarget selection;
    private ModelEntityTarget interactionTarget;
    private final LocalModelFade localModelFade = new LocalModelFade();
    private final ClientLevel level;
    private final SkinEditorCamera camera;
    private final MorphDragGesture morph = new MorphDragGesture(this);
    private final BodyPinchGesture pinch = new BodyPinchGesture(this);
    private final ClientPullGuides pullGuides = new ClientPullGuides(this);
    private final ContactAttempt attempt = new ContactAttempt();
    private final float[] matrix = new float[16];
    private Vector2d start, cursor;
    private boolean pulling, released, waitForReleasePose, processedRelease;
    private Point pull;
    private boolean sampledPull;
    private Sample contact;
    private boolean manipulationAdmitted, awaitingRelease;
    private int decisionTimeout;
    private PullFeedback pullFeedback;
    private String outlinedMorph = "";
    private int outlinedMorphIndex;
    private int lastSend, lastDraw;
    private boolean newStrokePoint;
    private ModelPartPicker.Hit surface;
    private GrabHit grab;
    private int morphIndex = -1;
    private float morphPreview = Float.NaN;
    private String material = "", bone = "";
    private UUID checkedTarget;
    private int checkedTick;
    private boolean targetAllowed;
    private BodyContactWatch.Request watch;
    private boolean watchAllowed;
    private boolean externalHold;
    private long touchRadiusHintUntil;
    private long clothRadiusHintUntil;

    public record GrabHit(int bone, int material, Vec3 point, Vec3 local) {}

    public record SurfacePoint(LivingEntity entity, String modelId, String modelFolder, Vec3 local, Vec3 world) {}

    /** Position on the deformed mesh in model units, and the same pixel in world coordinates. */
    public record ModelSurface(LivingEntity entity, String modelId, Vec3 modelPosition, Vec3 world, int material,
                               String materialName, Vec3 restPosition, String boneName, Vec3 normal) {
        /** {@code normal} is the visible triangle's world normal facing the camera, or null. */
        public ModelSurface(LivingEntity entity, String modelId, Vec3 modelPosition, Vec3 world, int material,
                            String materialName, Vec3 restPosition, String boneName) {
            this(entity, modelId, modelPosition, world, material, materialName, restPosition, boneName, null);
        }
        public ModelSurface(LivingEntity entity, String modelId, Vec3 modelPosition, Vec3 world, int material,
                            String materialName, Vec3 restPosition) {
            this(entity, modelId, modelPosition, world, material, materialName, restPosition, "");
        }
        public ModelSurface(LivingEntity entity, String modelId, Vec3 modelPosition, Vec3 world, int material, String materialName) {
            this(entity,modelId,modelPosition,world,material,materialName,null);
        }
        public ModelSurface(LivingEntity entity, String modelId, Vec3 modelPosition, Vec3 world, int material) {
            this(entity, modelId, modelPosition, world, material, "");
        }
    }

    public boolean pickSurface(double x, double y, Consumer<ModelSurface> callback) {
        return requestSurface(x, y, false, modelSurface(callback));
    }

    /**
     * Per-frame pick for another mod's tool. It uses its own slot, so it neither waits for nor displaces this
     * screen's gesture picks, and it is also served while a gesture is active.
     */
    public boolean pickSurfaceExternal(double x, double y, Consumer<ModelSurface> callback) {
        return requestSurface(x, y, true, modelSurface(callback));
    }

    private SurfaceCallback modelSurface(Consumer<ModelSurface> callback) {
        return (entity, actor, hit) -> {
            if (hit == null) {
                callback.accept(null);
                return;
            }
            long model = hit.surface().model();
            var nativeFunc = NativeFunc.GetInst();
            int bone = contactBone(hit);
            callback.accept(new ModelSurface(entity, actor.modelName(), new Vec3(hit.surface().modelPosition()),
                    hit.position(), hit.material(), nativeFunc.GetMaterialName(model, hit.material()), hit.restPosition(),
                    bone < 0 ? "" : nativeFunc.GetBoneName(model, bone), hit.normal()));
        };
    }

    /** Asynchronous visible pixel, relative to an evaluated bone, and in Minecraft world coordinates. */
    public boolean pickSurface(String boneName, double x, double y, Consumer<SurfacePoint> callback) {
        return requestSurface(x, y, false, (entity, actor, hit) -> {
            SurfacePoint point = null;
            if (hit != null && NativeFunc.GetInst().GetBoneTransform(hit.surface().model(), boneName, matrix)) {
                var local = new Matrix4f().set(matrix).invert().transformPosition(hit.surface().modelPosition());
                if (local.isFinite()) point = new SurfacePoint(entity, actor.modelName(),
                        com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry.folderNameForId(actor.modelName()),
                        new Vec3(local), hit.position());
            }
            callback.accept(point);
        });
    }

    @FunctionalInterface
    private interface SurfaceCallback {
        void accept(LivingEntity entity, ModelEntityTarget actor, ModelPartPicker.Hit hit);
    }

    private boolean requestSurface(double x, double y, boolean external, SurfaceCallback callback) {
        if (minecraft.screen != this || cursorOnly() || (!external && (start != null || morph.active() || pinch.active()))) return false;
        Consumer<ModelPartPicker.Hit> resolve = hit -> {
            if (minecraft.screen == this && minecraft.player != null && minecraft.level == level
                    && hit != null && hit.surface() != null && hit.position() != null) {
                var actor = nearby.get(hit.surface().model());
                if (actor != null && level.getEntity(actor.entityId()) instanceof LivingEntity entity
                        && entity.getUUID().equals(actor.uuid()) && BodyInteractionApi.canReach(minecraft.player, entity)) {
                    watchTarget(actor);
                    callback.accept(entity, actor, hit);
                    return;
                }
            }
            callback.accept(null, null, null);
        };
        if (!external) return ModelPartPicker.requestSurface(this, x, y, resolve);
        ModelPartPicker.requestExternalSurface(this, x, y, resolve);
        return true;
    }

    private BodyInteractionScreen(Minecraft mc, ModelEntityTarget focus, Map<Long, ModelEntityTarget> nearby) {
        super(Component.translatable("key.mmdskin.body_interaction"));
        this.level = mc.level;
        this.nearby.putAll(nearby);
        this.camera = new SkinEditorCamera(focus.uuid(), true);
        this.interactionTarget = focus;
        localModelFade.select(focus.uuid(), mc.player.getUUID(), Util.getMillis());
    }

    public static void openFromHotkey(Minecraft mc) {
        if (sharesPickButton(mc)) return;
        boolean clicked = HotkeyPress.drainClicks(OPEN::consumeClick);
        if (!HOTKEY.poll(clicked, hotkeyDown(mc)) || mc.screen != null || mc.player == null) return;
        UUID aimed = mc.hitResult instanceof EntityHitResult hit ? hit.getEntity().getUUID() : null;
        if (!open(mc, aimed, true)) {
            mc.gui.setOverlayMessage(Component.translatable("gui.mmdskin.body.no_target"), false);
        }
    }

    private static boolean sharesPickButton(Minecraft mc) {
        var key = KeyMappingUtil.getBoundKey(OPEN);
        return key.getType() == InputConstants.Type.MOUSE && mc.options.keyPickItem.matchesMouse(key.getValue());
    }

    /** Both mappings can receive the same click on Forge, while vanilla can queue just one. */
    public static void handleSharedPick(Minecraft mc, Runnable vanillaPick) {
        if (!sharesPickButton(mc) || mc.screen != null || mc.player == null) return;
        if (!HOTKEY.pollShared(OPEN::consumeClick, mc.options.keyPickItem::consumeClick, hotkeyDown(mc))
                || mc.player.isUsingItem()) return;
        HitResult hit = mc.hitResult;
        if (hit instanceof EntityHitResult entity && open(mc, entity.getEntity().getUUID(), false)) return;
        if ((hit == null || hit.getType() == HitResult.Type.MISS) && open(mc, null, true)) return;
        vanillaPick.run();
    }

    public static boolean open(UUID id) {
        var mc = Minecraft.getInstance();
        return id != null && open(mc, id, false);
    }

    private static boolean hotkeyDown(Minecraft mc) {
        return KeyMappingUtil.isPhysicallyDown(OPEN, mc.getWindow().getWindow());
    }

    private static boolean open(Minecraft mc, UUID id, boolean fallback) {
        if (!mc.isSameThread() || mc.level == null || mc.player == null || mc.screen != null) return false;
        Map<Long, ModelEntityTarget> actors = new LinkedHashMap<>();
        collect(mc, actors);
        var eligible = actors.values().stream().filter(actor -> canReach(mc, actor)).toList();
        ModelEntityTarget focus = eligible.stream().filter(entry -> entry.uuid().equals(id)).findFirst()
                .orElseGet(() -> fallback && !eligible.isEmpty() ? eligible.get(0) : null);
        if (focus == null) return false;
        HOTKEY.held = hotkeyDown(mc);
        mc.setScreen(new BodyInteractionScreen(mc, focus, actors));
        return true;
    }

    private static boolean canReach(Minecraft mc, ModelEntityTarget actor) {
        return mc.player != null && mc.level.getEntity(actor.entityId()) instanceof LivingEntity entity
                && actor.uuid().equals(entity.getUUID()) && BodyInteractionApi.canReach(mc.player, entity);
    }

    private static void collect(Minecraft mc, Map<Long, ModelEntityTarget> actors) {
        actors.clear();
        double browseRange = Math.max(BROWSE_RANGE, BodyInteractionApi.entityReach(mc.player));
        for (var entry : NearbyMmdEntities.scan(false, browseRange)) {
            if (!(mc.level.getEntity(entry.entityId()) instanceof LivingEntity living)) continue;
            boolean browseNearby = mc.player.distanceToSqr(living) <= BROWSE_RANGE * BROWSE_RANGE
                    && (mc.player == living || mc.player.hasLineOfSight(living));
            if (!browseNearby && !BodyInteractionApi.canReach(mc.player, living)) continue;
            var ctx = ModelSelectorServices.materialVisibility().createEntityContext(entry).orElse(null);
            if (ctx == null || ctx.modelHandle() == 0 || !(ctx.model() instanceof BaseModelInstance base)
                    || !base.supportsPmxInteraction()) continue;
            if (entry.player()) {
                String model = PlayerModelSyncService.bodyModel(entry.uuid(), entry.modelName());
                if (model == null) continue;
                entry = new ModelEntityTarget(entry.entityId(), entry.uuid(), entry.displayName(), model,
                        true, entry.localPlayer(), entry.distanceSquared());
            }
            actors.put(ctx.modelHandle(), entry);
        }
    }
    @Override public void tick() {
        super.tick();
        if (minecraft.level != level || !canReach(minecraft, interactionTarget)) {
            onClose();
            return;
        }
        watchTarget(interactionTarget);
        collect(minecraft, nearby);
        if (selection != null && !sameActor(nearby.get(handle), selection)) {
            if (contact != null) denyTarget(selection.uuid());
            else if (sliding()) leaveSurface();
            else cancelGesture();
        }
        if (!minecraft.isWindowActive() || (contact != null && minecraft.player.tickCount - lastDraw > 7)) cancelGesture();
        if (contact != null && contact.attempt() > 0 && (!manipulationAdmitted || awaitingRelease)
                && minecraft.player.tickCount >= decisionTimeout) cancelGesture();
        if (contact != null) allowsDeformation(contact.npc());
        morph.retryPermission();
        if (!hasAltDown() && !pinch.active()) {
            pinch.resetPreviewSpan();
        }
        pinch.tick();
        if (sliding() && !released) {
            double x = (1 + cursor.x) * width * 0.5;
            double y = (1 - cursor.y) * height * 0.5;
            ModelPartPicker.requestSurface(this, x, y, this::pickGrab);
        }
    }
    @Override protected void init() { camera.open(minecraft); }
    @Override protected void interfaceVisibilityChanged() { ModelPartPicker.clearSelection(this); }
    @Override public boolean isPauseScreen() { return false; }
    @Override public SkinEditorCamera editorCamera() { return camera; }
    /** The interaction subject that this screen was opened for, including hotkey fallback selection. */
    public UUID focusEntityId() { return camera.subjectId(); }
    /** The actor last picked or touched in this screen. Falls back to {@link #focusEntityId()} before any pick. */
    public UUID currentTargetId() { return interactionTarget == null ? focusEntityId() : interactionTarget.uuid(); }

    /**
     * Another mod holds an item on the cursor. Left-button gestures and the Alt/Ctrl guides are suspended so the
     * modifiers belong to that tool. Call every tick while holding; a new screen starts released.
     */
    public void setExternalHold(boolean hold) {
        if (hold && !externalHold && (start != null || morph.active() || pinch.active())) cancelGesture();
        externalHold = hold;
    }
    public boolean externalHold() { return externalHold; }

    private static LocalModelFade activeLocalModelFade(Entity entity) {
        var mc = Minecraft.getInstance();
        return mc.screen instanceof BodyInteractionScreen body && entity == mc.player
                && ConfigManager.hideOwnModelWhenTouchingOthers() ? body.localModelFade : null;
    }

    public static boolean hidesVanillaPlayer(Entity entity) {
        var fade = activeLocalModelFade(entity);
        return fade != null && fade.hidesVanillaPlayer();
    }

    public static float localModelOpacity(Entity entity, RenderScene scene) {
        var fade = scene != null && scene.isWorldScene() ? activeLocalModelFade(entity) : null;
        return fade == null ? 1.0f : fade.opacity(Util.getMillis());
    }

    static final class LocalModelFade {
        private static final float DURATION_MS = 500.0f;
        private boolean hiding;
        private long start;

        void select(UUID target, UUID player, long now) {
            boolean hide = !player.equals(target);
            if (hide && !hiding) start = now;
            hiding = hide;
        }

        float opacity(long now) {
            return hiding ? 1.0f - net.minecraft.util.Mth.clamp((now - start) / DURATION_MS, 0.0f, 1.0f) : 1.0f;
        }

        boolean hidesVanillaPlayer() {
            return hiding;
        }
    }

    /** Client-thread identifier for the current contact attempt, or zero before the first gesture. */
    public long contactAttempt() { return attempt.id; }

    static final class ContactAttempt {
        private static long sequence;
        private final Set<UUID> blockedTargets = new HashSet<>();
        private long id;
        private UUID target;
        private boolean leftSurface;

        static long nextId() { return ++sequence; }

        void begin() {
            id = nextId();
            target = null;
            leftSurface = false;
            blockedTargets.clear();
        }

        boolean blocked(UUID target) {
            return blockedTargets.contains(target);
        }

        void block(UUID target) {
            blockedTargets.add(target);
        }

        void leaveSurface() {
            leftSurface = target != null;
        }

        long hit(UUID actualTarget) {
            if (target != null && (leftSurface || !target.equals(actualTarget))) id = nextId();
            target = actualTarget;
            leftSurface = false;
            return id;
        }
    }

    static final class HotkeyPress {
        private boolean held;

        static boolean drainClicks(BooleanSupplier consume) {
            if (!consume.getAsBoolean()) return false;
            while (consume.getAsBoolean()) {
                // Repeats queued in the same tick represent one interaction request.
            }
            return true;
        }

        boolean pollShared(BooleanSupplier touch, BooleanSupplier pick, boolean down) {
            boolean touchClicked = drainClicks(touch);
            boolean pickClicked = drainClicks(pick);
            return poll(touchClicked || pickClicked, down);
        }

        // A held world key can enqueue repeats while entry is pending.
        boolean poll(boolean clicked, boolean physicallyDown) {
            boolean fresh = clicked && !held;
            held = physicallyDown && (held || fresh);
            return fresh;
        }

    }
    static float touchSphereRadius() { return touchSphereRadius; }

    static float adjustTouchSphereRadius(double delta) {
        if (!Double.isFinite(delta) || delta == 0.0) return touchSphereRadius;
        double scaled = touchSphereRadius * Math.pow(1.15, -delta);
        touchSphereRadius = (float) Math.max(MIN_TOUCH_SPHERE_RADIUS, Math.min(MAX_TOUCH_SPHERE_RADIUS, scaled));
        return touchSphereRadius;
    }

    static void setTouchSphereRadiusForTest(float radius) {
        touchSphereRadius = Math.max(MIN_TOUCH_SPHERE_RADIUS, Math.min(MAX_TOUCH_SPHERE_RADIUS, radius));
    }

    public String selectedModelName() {
        return selection == null ? "" : selection.modelName();
    }

    public float clothGrabRadius() { return clothGrabRadius; }

    static float adjustClothGrabRadius(double delta) {
        if (!Double.isFinite(delta) || delta == 0.0) return clothGrabRadius;
        double scaled = clothGrabRadius * Math.pow(1.15, -delta);
        clothGrabRadius = (float) Math.max(MIN_CLOTH_GRAB_RADIUS, Math.min(MAX_CLOTH_GRAB_RADIUS, scaled));
        return clothGrabRadius;
    }

    static void setClothGrabRadiusForTest(float radius) {
        clothGrabRadius = Math.max(MIN_CLOTH_GRAB_RADIUS, Math.min(MAX_CLOTH_GRAB_RADIUS, radius));
    }

    private boolean isTabDown() {
        return minecraft != null && minecraft.isWindowActive()
                && InputConstants.isKeyDown(minecraft.getWindow().getWindow(), org.lwjgl.glfw.GLFW.GLFW_KEY_TAB);
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == org.lwjgl.glfw.GLFW.GLFW_KEY_TAB) return true;
        return super.keyPressed(key, scanCode, modifiers);
    }

    ModelEntityTarget resolveReachableActor(long modelHandle) {
        if (minecraft.player == null || minecraft.level != level) return null;
        ModelEntityTarget actor = nearby.get(modelHandle);
        if (actor == null || !canReach(minecraft, actor)) return null;
        return actor;
    }

    int resolveContactBone(ModelPartPicker.Hit hit) {
        return contactBone(hit);
    }

    boolean admitPinchTarget(long modelHandle, UUID targetId) {
        ModelEntityTarget actor = resolveReachableActor(modelHandle);
        if (actor == null || !actor.uuid().equals(targetId)) return false;
        if (modelHandle != handle || !sameActor(actor, selection)) {
            handle = modelHandle;
            selection = actor;
            lastDraw = minecraft.player.tickCount;
        }
        watchTarget(actor);
        return allowsDeformation(targetId);
    }

    boolean awaitingPinchWatch(UUID targetId) {
        return watch != null && targetId != null && targetId.equals(watch.target()) && !watchAllowed;
    }

    void reportPinchSample(String phase, UUID npcId, String modelName, String matName, int matIndex,
                           String boneName, float twistRatio, float squeeze, Vec3 originModel, Vec3 restPos) {
        if (minecraft.player == null || minecraft.getConnection() == null) return;
        Point origin = originModel == null ? null : new Point((float) originModel.x, (float) originModel.y, (float) originModel.z);
        Point rest = restPos == null ? null : new Point((float) restPos.x, (float) restPos.y, (float) restPos.z);
        Sample sample = new Sample(npcId, "pinch", phase, clean(modelName, 240), clean(matName, 128),
                clean(boneName, 128), "", twistRatio, squeeze, origin, origin, rest,
                rest == null ? -1 : matIndex, null, 0, List.of());
        transport.accept(sample);
    }

    public void drawWorldOverlay(net.minecraft.client.Camera camera, Matrix4f view, Map<Long, org.joml.Matrix4d> worldFromModels) {
        UUID focusId = this.camera.subjectId();
        for (var entry : nearby.entrySet()) {
            if (entry.getValue().uuid().equals(focusId)) {
                var wfm = worldFromModels.get(entry.getKey());
                if (wfm != null) this.camera.updateTorsoCapsuleFromModel(entry.getKey(), wfm);
                break;
            }
        }
        if (cursorOnly()) return;
        pinch.drawWorldOverlay(camera, view, worldFromModels);
    }

    @Override public boolean isClayMode() { return pulling; }
    @Override public boolean grabsModel(long model) { return model == handle && start != null; }
    @Override public float sphereRadius() { return touchSphereRadius; }
    public boolean canPick(long model) { return nearby.containsKey(model); }

    public boolean canShowMorphCenters(long model) {
        var actor = nearby.get(model);
        return actor != null && canReach(minecraft, actor) && !sleepTurning(actor);
    }

    private boolean sleepTurning(ModelEntityTarget actor) {
        return level.getEntity(actor.entityId()) instanceof LivingEntity entity && actor.uuid().equals(entity.getUUID())
                && BodyMorphTransitionClient.sleepTurning(entity, actor.modelName());
    }

    private static boolean sameActor(ModelEntityTarget a, ModelEntityTarget b) {
        return a != null && b != null && a.uuid().equals(b.uuid()) && a.modelName().equals(b.modelName());
    }

    private boolean selectHit(ModelPartPicker.Hit hit) {
        if (hit == null || hit.surface() == null || minecraft.player == null || minecraft.level != level) return false;
        long picked = hit.surface().model();
        ModelEntityTarget actor = nearby.get(picked);
        if (actor == null || !(level.getEntity(actor.entityId()) instanceof LivingEntity entity)
                || !entity.getUUID().equals(actor.uuid())) return false;
        if (!BodyInteractionApi.canReach(minecraft.player, entity)) return false;
        if (picked != handle || !sameActor(actor, selection)) {
            if (selection != null) clearSurface();
            handle = picked;
            selection = actor;
            lastDraw = minecraft.player.tickCount;
        }
        watchTarget(actor);
        return true;
    }

    /** Called for the resolved entity before writing any deformation. */
    public boolean allowsDeformation(UUID target) {
        if (minecraft.screen != this || minecraft.player == null || selection == null
                || !selection.uuid().equals(target)) return false;
        if (attempt.blocked(target)) return false;
        if ((pulling || morph.active()) && sleepTurning(selection)) {
            cancelGesture();
            return false;
        }
        if (!canReach(minecraft, selection)) {
            denyTarget(target);
            return false;
        }
        long currentAttempt = attempt.hit(target);
        watchTarget(selection);
        if (!watchAllowed) return false;
        int tick = minecraft.player.tickCount;
        if (tick != checkedTick || !target.equals(checkedTarget)) {
            boolean allowed = BodyInteractionApi.allowsClientContact(target);
            if (minecraft.screen != this || selection == null || !selection.uuid().equals(target)
                    || contactAttempt() != currentAttempt) return false;
            checkedTarget = target;
            checkedTick = tick;
            targetAllowed = allowed;
        }
        if (!targetAllowed && contact != null) {
            denyTarget(target);
        }
        return targetAllowed;
    }

    private void onContactWatch(BodyContactWatch.Decision decision) {
        if (watch == null || !watch.matches(decision)) return;
        if (decision.allowed()) watchAllowed = true;
        else onClose();
    }

    private void watchTarget(ModelEntityTarget target) {
        interactionTarget = target;
        localModelFade.select(target.uuid(), minecraft.player.getUUID(), Util.getMillis());
        if (watch != null && target.uuid().equals(watch.target())) return;
        stopWatching();
        watch = new BodyContactWatch.Request(ContactAttempt.nextId(), target.uuid());
        watchAllowed = !watchTransport.test(watch);
    }

    private void denyTarget(UUID target) {
        attempt.block(target);
        if (sliding()) leaveSurface();
        else cancelGesture();
    }

    private void stopWatching() {
        if (watch != null) {
            watchTransport.test(new BodyContactWatch.Request(watch.attempt(), null));
            watch = null;
        }
    }

    boolean allowsSelectedDeformation() {
        return selection != null && allowsDeformation(selection.uuid());
    }
    public boolean sliding() { return start != null && !pulling; }
    @Override public Vector2d grabMousePosition(boolean initial) { return initial && pulling ? start : cursor; }
    private Vector2d ndc(double x, double y) { return new Vector2d(2*x/width-1, 1-2*y/height); }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (button != 0) return super.mouseClicked(x,y,button);
        if (externalHold) return true;
        if (!isTabDown() && hasAltDown()) {
            cancelNonPinchGestures();
            attempt.begin();
            pinch.press(x, y);
            return true;
        }
        cancelGesture();
        if (isTabDown()) {
            attempt.begin();
            morph.press(0, null, x, y, null);
        } else if (hasShiftDown() || hasControlDown()) {
            attempt.begin();
            pulling = hasControlDown();
            start = cursor = ndc(x,y);
            if (pulling) ModelPartPicker.requestSurfaceClick(this, x, y, this::pickGrab);
            else ModelPartPicker.requestSurface(this, x, y, this::pickGrab);
        }
        return true;
    }
    @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (button == 1) camera.orbit(dx,dy);
        else if (button == 2) camera.pan(dx,dy,height);
        else if (button == 0 && morph.active()) morph.move(x,y);
        else if (button == 0 && pinch.active()) pinch.drag(y);
        else if (button == 0 && start != null) cursor = ndc(x,y);
        return true;
    }
    @Override public boolean mouseReleased(double x, double y, int button) {
        if (button == 0 && morph.active()) morph.release(x,y);
        else if (button == 0 && pinch.active()) pinch.release();
        else if (button == 0 && start != null) {
            if (pulling && !manipulationAdmitted || contact == null && selection != null && (!watchAllowed
                    || selection.uuid().equals(checkedTarget) && !targetAllowed)) {
                cancelGesture();
                return true;
            }
            cursor = ndc(x,y);
            released = true;
            clearPullOutline();
            waitForReleasePose = pulling;
        }
        return true;
    }
    @Override public boolean mouseScrolled(double x, double y, double delta) {
        if (sliding() && !released) {
            adjustTouchSphereRadius(delta);
            touchRadiusHintUntil = Util.getMillis() + TOUCH_RADIUS_HINT_MS;
            return true;
        }
        if (pulling && !released) {
            adjustClothGrabRadius(delta);
            clothRadiusHintUntil = Util.getMillis() + TOUCH_RADIUS_HINT_MS;
            return true;
        }
        if (pinch.scroll(delta, showAltPinchHover())) return true;
        if (!morph.scroll(delta)) camera.zoom(delta);
        return true;
    }
    @Override public void render(GuiGraphics gui, int x, int y, float tick) {
        ModelPartPicker.finishFrame(this);
        // A release may arrive before the first hit or while the target is culled.
        if (released && !processedRelease) finishPhysicalGesture(false);
        processedRelease = false;
        if (!cursorOnly() && pullFeedback != null) drawPullOutline();
        boolean tabDown = isTabDown();
        boolean showMorphs = !cursorOnly() && !externalHold && minecraft.isWindowActive()
                && tabDown && !hasAltDown() && start == null && !pinch.active();
        boolean showPulls = showPullGuides();
        boolean showPinchHover = showAltPinchHover();
        if (showMorphs || showPulls || morph.active() || pulling) pullGuides.updatePolicies(nearby);
        morph.drawGuides(gui, font, showMorphs, 0, x, y, (left, top) -> top >= 32, tabDown);
        pullGuides.draw(gui, font, showPulls, x, y);
        pinch.updateHover(showPinchHover, x, y);
        if (cursorOnly()) return;
        if (selection != null) gui.drawString(font, selection.displayName(), 10, 10, 0xffffff);
        else gui.drawString(font, Component.translatable("key.mmdskin.body_interaction"), 10, 10, 0xffffff);
        if (contact != null && (contact.attempt() == 0 || manipulationAdmitted)) {
            gui.drawString(font, Component.literal(String.join("  ", material, bone, contact.morph()).strip()), 10, 22, 0xffffff);
        }
        long now = Util.getMillis();
        if (pinch.active() || pinch.hovering()) {
            pinch.drawHud(gui, font, false);
        } else if (pulling || now < clothRadiusHintUntil) {
            String radiusText = Component.translatable("gui.mmdskin.clay.patch_radius").getString()
                    + "  " + (Math.round(clothGrabRadius * 1000f) / 10f) + " cm";
            gui.drawString(font, radiusText, 10, 34, 0x9bdeff);
        } else if (sliding() || now < touchRadiusHintUntil) {
            String radiusText = Component.translatable("gui.mmdskin.clay.sphere_radius").getString()
                    + "  " + (Math.round(touchSphereRadius * 1000f) / 10f) + " cm";
            gui.drawString(font, radiusText, 10, 34, 0x9bdeff);
        }
        if (TouchMacroManager.isArmedOrRecording()) {
            gui.drawString(font, "● REC", 10, 46, 0xff5555);
        }
        morph.draw(gui, font);
    }

    private boolean showPullGuides() {
        return !cursorOnly() && !externalHold && minecraft.isWindowActive() && hasControlDown()
                && !hasAltDown() && !isTabDown() && start == null && !morph.active() && !pinch.active();
    }

    private boolean showAltPinchHover() {
        return !cursorOnly() && !externalHold && minecraft.isWindowActive() && hasAltDown() && !isTabDown()
                && !hasControlDown() && start == null && !morph.active() && !pinch.active();
    }

    public boolean requestsPullGuides(long model) {
        return showPullGuides() && pullGuides.requested(model);
    }

    public void capturePullGuides(long model, int positions, int indexSize, ByteBuffer meshes, int meshCount,
                                  AlphaResolver alpha, FloatBuffer view, FloatBuffer projection) {
        if (showPullGuides()) pullGuides.capture(model, positions, indexSize, meshes, meshCount, alpha, view, projection);
    }

    private void pickGrab(ModelPartPicker.Hit hit) {
        if (start == null) return;
        if (sliding()) {
            grab = null;
            newStrokePoint = false;
        }
        if (!selectHit(hit)) {
            if (sliding()) leaveSurface();
            return;
        }
        int index = identify(hit);
        if (index < 0 || !NativeFunc.GetInst().GetBoneTransformByIndex(handle, index, matrix)) {
            if (sliding()) leaveSurface();
            return;
        }
        var point = hit.surface().modelPosition();
        var local = new Matrix4f().set(matrix).invert().transformPosition(new Vector3f(point));
        if (!local.isFinite() || !point.isFinite()) {
            if (sliding()) leaveSurface();
            return;
        }
        surface = hit;
        grab = new GrabHit(index, hit.material(), new Vec3(point), new Vec3(local));
        newStrokePoint = sliding();
    }

    public GrabHit grabHit() { return grab; }

    public void samplePull(Point input) {
        pull = input;
        sampledPull = true;
    }

    private void onPullFeedback(PullFeedback feedback) {
        if (!pulling || released || contact == null || grab == null || feedback.attempt() != contact.attempt()) return;
        float progress = feedback.progress();
        if (feedback.morph().isEmpty() || !Float.isFinite(progress) || progress <= 0.5f) {
            clearPullOutline();
            return;
        }
        pullFeedback = feedback;
    }

    private void onGestureDecision(GestureDecision decision) {
        if (contact == null || decision.attempt() != contact.attempt()) return;
        if (decision.status() == GestureStatus.CANCELLED) {
            cancelGesture();
        } else if (decision.status() == GestureStatus.ADMITTED) {
            manipulationAdmitted = true;
            if (morphIndex >= 0) {
                awaitingRelease = true;
                decisionTimeout = minecraft.player.tickCount + 20;
                send("release");
            } else {
                morph.retryPermission();
            }
        } else if (awaitingRelease) {
            if (pulling) ModelGrabController.finishClay(handle);
            if (morphIndex >= 0 && Float.isFinite(morphPreview)) {
                NativeFunc.GetInst().SetModelMorphOverride(handle, morphIndex, morphPreview);
            }
            clearContact();
            if (pulling) lostGrab();
        }
    }

    boolean knowsAltPolicy(long model) { return pullGuides.knowsPolicy(model); }
    boolean allowsAlt(long model, int morph) { return pullGuides.allowsAlt(model, morph); }

    public boolean allowsPullPreview() {
        if (awaitingRelease) return false;
        if (contact == null) confirmGrab();
        return manipulationAdmitted;
    }

    private void drawPullOutline() {
        if (!pullFeedback.morph().equals(outlinedMorph)) {
            outlinedMorph = pullFeedback.morph();
            var nativeFunc = NativeFunc.GetInst();
            long count = nativeFunc.GetMorphCount(handle);
            outlinedMorphIndex = -1;
            for (int i = 0; i < count; i++) {
                if (outlinedMorph.equals(nativeFunc.GetMorphName(handle, i))) {
                    outlinedMorphIndex = i;
                    break;
                }
            }
        }
        ModelPartPicker.select(this, handle, grab.material(), outlinedMorphIndex);
        boolean ready = pullFeedback.progress() >= 1.0f;
        float strength = (Math.min(pullFeedback.progress(), 1.0f) - 0.5f) * 2.0f;
        float opacity = strength * strength * (3.0f - 2.0f * strength);
        ModelPartPicker.drawOutline(this, ready ? 1.0f : 0.8f * opacity, ready ? 2.0f : 1.0f);
    }

    private void clearPullOutline() {
        if (pullFeedback != null) ModelPartPicker.clearSelection(this);
        pullFeedback = null;
        outlinedMorph = "";
    }

    public boolean isArmPull() {
        if (selection == null) return false;
        var snapshot = BodyMorphTransitionClient.get(selection.uuid(), selection.modelName());
        return snapshot != null && snapshot.arms().stream()
                .anyMatch(arm -> !arm.held() && arm.actor().equals(minecraft.player.getUUID()) && bone.equals(arm.grip()));
    }

    public void rejectStrokeHit() {
        if (sliding() && newStrokePoint) leaveSurface();
    }

    public void confirmGrab() {
        if (grab == null || contact != null && !newStrokePoint) return;
        boolean continuing = contact != null;
        newStrokePoint = false;
        Vec3 p = grab.point();
        record(pulling ? "pull" : "stroke", "", 0, 0, new Point((float)p.x, (float)p.y, (float)p.z));
        if (continuing && lastSend != minecraft.player.tickCount) send("update");
    }

    private void leaveSurface() {
        attempt.leaveSurface();
        clearSurface();
    }

    private void clearSurface() {
        ModelGrabController.clear();
        endContact();
        surface = null;
        grab = null;
        newStrokePoint = false;
        selection = null;
        handle = 0;
        checkedTarget = null;
    }

    public void lostGrab() {
        if (start == null) return;
        endContact();
        start = cursor = null;
        surface = null;
        grab = null;
        released = pulling = false;
        pull = null;
        sampledPull = false;
        waitForReleasePose = false;
    }

    public boolean observeDraw(long model) {
        if (model != handle || minecraft.player == null) return false;
        lastDraw = minecraft.player.tickCount;
        return morphIndex < 0 && contact != null && !sliding() && manipulationAdmitted && !awaitingRelease
                && (released || lastDraw != lastSend);
    }

    public void sampleDraw(long model, int positions, int indexSize) {
        if (!observeDraw(model)) return;
        if (surface != null) {
            var p = surface.surface().samplePosition(surface.firstIndex(), indexSize, positions);
            if (p.isFinite()) record(contact.gesture(), "", 0, 0, new Point(p.x, p.y, p.z));
        }
        if (!released && lastDraw != lastSend) send("update");
    }

    private int identify(ModelPartPicker.Hit hit) {
        var nf = NativeFunc.GetInst();
        material = clean(nf.GetMaterialName(handle, hit.material()), 128);
        int index = contactBone(hit);
        bone = clean(index >= 0 ? nf.GetBoneName(handle,index) : "",128);
        return index;
    }

    private static int contactBone(ModelPartPicker.Hit hit) {
        var b = hit.surface().barycentric();
        return NativeFunc.GetInst().GetTriangleContactBone(hit.surface().model(), hit.firstIndex(), b.x, b.y, b.z);
    }
    String morphSurface(ModelPartPicker.Hit hit) {
        if (!selectHit(hit)) return null;
        identify(hit);
        surface = hit;
        return selection.modelName();
    }
    void previewMorph(int index, float weight) {
        NativeFunc.GetInst().SetModelMorphDragPreview(handle, index, weight);
    }

    void clearMorphPreview() {
        NativeFunc.GetInst().SetModelMorphDragPreview(handle, -1, 0);
    }

    void commitMorph(String name, int index, float before, float weight) {
        if (selection == null || minecraft.player == null || morphIndex >= 0) return;
        morphIndex = index;
        morphPreview = weight;
        Point rest = surface == null || surface.restPosition() == null ? null
                : new Point((float)surface.restPosition().x, (float)surface.restPosition().y,
                        (float)surface.restPosition().z);
        List<String> inputs = pullGuides.morphInputs(handle, index);
        contact = new Sample(selection.uuid(), "adjust", "begin", clean(selection.modelName(), 240),
                material, bone, clean(name, 128), before, weight, null, null, rest,
                rest == null || surface == null ? -1 : surface.material(), null, contactAttempt(), inputs);
        decisionTimeout = minecraft.player.tickCount + 20;
        send("begin");
    }
    private void record(String gesture, String key, float before, float current, Point point) {
        boolean first = contact == null;
        Point origin = first ? point : contact.from();
        Point latest = origin == null ? null : point != null ? point : contact.to();
        Vec3 hit = surface == null ? null : surface.restPosition();
        Point rest = hit == null ? null : new Point((float)hit.x, (float)hit.y, (float)hit.z);
        contact = new Sample(selection.uuid(),gesture,first ? "begin" : "update",clean(selection.modelName(),240),
                material,bone,key,before,current,origin,latest,rest,hit == null ? -1 : surface.material(),pull,
                "stroke".equals(gesture) ? 0 : contactAttempt(),
                morphIndex < 0 ? List.of() : first ? pullGuides.morphInputs(handle, morphIndex) : contact.morphInputs());
        if (first) {
            decisionTimeout = minecraft.player.tickCount + 20;
            send("begin");
        }
    }
    private static String clean(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0,max);
    }
    private void send(String phase) {
        var c = contact;
        if (c == null || minecraft.player == null || minecraft.getConnection() == null) return;
        transport.accept(new Sample(c.npc(),c.gesture(),phase,c.model(),c.material(),c.bone(),c.morph(),
                c.fromWeight(),c.weight(),c.from(),c.to(),c.rest(),c.materialIndex(),pull,c.attempt(),c.morphInputs()));
        lastSend = minecraft.player.tickCount;
    }
    private void endContact() {
        send("end");
        clearContact();
    }

    private void clearContact() {
        clearPullOutline();
        contact = null;
        if (morphIndex >= 0) NativeFunc.GetInst().SetModelMorphDragPreview(handle, -1, 0);
        morphIndex = -1;
        morphPreview = Float.NaN;
        manipulationAdmitted = awaitingRelease = false;
    }

    private void requestRelease() {
        if (awaitingRelease) return;
        awaitingRelease = true;
        decisionTimeout = minecraft.player.tickCount + 20;
        send("release");
    }
    @Override public void finishModelDrag() {
        boolean sampled = sampledPull;
        sampledPull = false;
        if (!released) return;
        processedRelease = true;
        // Let the renderer publish the last drag preview before detaching the cloth.
        if (waitForReleasePose && contact != null) {
            waitForReleasePose = false;
            return;
        }
        finishPhysicalGesture(sampled);
    }

    private void finishPhysicalGesture(boolean sampled) {
        if (awaitingRelease) return;
        if (pulling && sampled && manipulationAdmitted) {
            requestRelease();
            return;
        }
        ModelGrabController.clear();
        lostGrab();
    }
    private void cancelGesture() {
        pinch.cancel(false);
        if (!hasAltDown()) pinch.resetPreviewSpan();
        cancelNonPinchGestures();
    }

    private void cancelNonPinchGestures() {
        pullGuides.stop();
        morph.cancel();
        ModelPartPicker.cancel(this);
        ModelGrabController.clear();
        endContact();
        start = cursor = null;
        surface = null;
        grab = null;
        pulling = released = false;
        pull = null;
        sampledPull = false;
        waitForReleasePose = processedRelease = false;
        bone = material = "";
        selection = null;
        handle = 0;
        checkedTarget = null;
    }

    @Override public void removed() {
        HOTKEY.held = hotkeyDown(minecraft);
        cancelGesture();
        stopWatching();
        camera.close(minecraft);
        super.removed();
    }
}
