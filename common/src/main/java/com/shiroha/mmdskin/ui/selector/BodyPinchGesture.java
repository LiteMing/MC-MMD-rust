package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.api.BodyPreview;
import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.player.sync.BodyPreviewClient;
import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.api.PinchOverlayClientApi;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import com.shiroha.mmdskin.render.shader.SurfaceCanvasClient;
import com.shiroha.mmdskin.surface.Decal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Alt-dedicated two-finger pinch & twist interaction for BodyInteractionScreen.
 * Hovering with Alt previews the two-finger span on the visible mesh; scrolling rotates the fingers;
 * holding Alt + left drag pulls downward to tighten, scrolls to twist, and leaves transient red marks on skin.
 */
final class BodyPinchGesture {
    static final float DEFAULT_SPAN_METERS = 0.05f;
    static final float MAX_SPAN_METERS = 0.15f;
    static final float MIN_FLAT_SPAN_METERS = 0.005f;
    private static final float SQUEEZE_DRAG_PIXELS = 150.0f;
    private static final float EXPAND_DRAG_PIXELS = 140.0f;
    private static final float MAX_TWIST_RAD = (float) Math.toRadians(75.0);
    private static final float ROTATE_STEP_RAD = (float) Math.toRadians(15.0);
    private static final float TWIST_STEP_RAD = (float) Math.toRadians(7.5);
    private static final long HOVER_MOVE_MS = 35L;
    private static final long HOVER_IDLE_MS = 90L;
    private static final float MARK_TRANSITION_MS = 180.0f;
    private static final long RELEASE_MARK_HOLD_MS = 2500L;
    private static final long RELEASE_MARK_FADE_MS = 12500L;
    private static final int BLUSH_RED_RGB = 0xf26b76;

    private static final Pattern SKIN_ALLOW = Pattern.compile(
            "(?i)(肌|身体|素体|顔|頬|耳|手|指|^体$|^首$|^脚$|skin|body|face|cheek|hand|finger|\\bear\\b)");
    private static final Pattern SKIN_DENY = Pattern.compile(
            "(?i)(目|眉|口|歯|舌|涙|汗|照れ|青ざめ|髪|衣|服|靴|絆創膏|ニプレス|eye|brow|mouth|tooth|teeth|tongue|blush|tear|sweat|hair|cloth|dress|shirt|skirt|shoe|sock|ribbon|hat)");

    private final BodyInteractionScreen owner;
    private final float[] pinchUniforms = new float[16];
    private final float[] boneMatrix = new float[16];

    private long hoverGeneration;
    private long nextHoverAt;
    private int lastHoverX = Integer.MIN_VALUE, lastHoverY = Integer.MIN_VALUE;
    private Hover hover;

    private float angleRad;
    private float previewSpanMeters = DEFAULT_SPAN_METERS;
    private boolean active;
    private boolean pendingClick;
    private boolean awaitingPermission;
    private long permissionDeadlineMs;
    private boolean nativeStarted;
    private double pressY;
    private double highestY;
    private float pressStartSpanMeters = DEFAULT_SPAN_METERS;
    private long activeHandle;
    private UUID activeTargetId;
    private String activeTargetName = "";
    private String activeModelName = "";
    private String activeMaterial = "";
    private int activeMaterialIndex = -1;
    private String activeBoneName = "";
    private int activeBone = -1;
    private Vec3 activeRestPos;
    private Vec3 activeOriginModel;
    private boolean eventBegun;
    private boolean pinchReactionPublished;
    private float lastReportedSqueeze = -1f;
    private float lastReportedTwist = -1f;
    private int lastReportedTick = Integer.MIN_VALUE;
    private float activePmxPerMeter = 11.11f;
    private float activeMaxSpanMeters = DEFAULT_SPAN_METERS;
    private float activeMinSpanMeters = MIN_FLAT_SPAN_METERS;
    private float squeeze;
    private float twistRad;
    private float markEnvelope;
    private float peakMark;
    private float peakTwistRatio;
    private long lastMarkTickMs = -1L;
    private float lastMarkHalfGapModel = 0.25f;
    private Vector3f lastRestAxis = new Vector3f(1, 0, 0);
    private Vector3f lastRestNormal = new Vector3f(0, 0, 1);
    private Vec3 pendingWorldNormal;
    private Vec3 pendingModelPos;
    private Vector3f anchorCenterLocal;
    private Vector3f anchorNormalLocal;
    private Vector3f anchorAxisLocal;

    private record Hover(long handle, UUID entityId, String entityName, String modelName, String material, int materialIndex,
                         int bone, String boneName, Vec3 worldPos, Vec3 modelPos, Vec3 restPos, Vec3 worldNormal) {}

    BodyPinchGesture(BodyInteractionScreen owner) {
        this.owner = owner;
    }

    boolean active() {
        return active;
    }

    boolean hovering() {
        return !active && hover != null;
    }

    /** J-shaped progressive response curve: gentle initial touch that deepens smoothly as you pull down. */
    static float applyJCurve(float linear) {
        float t = Mth.clamp(linear, 0.0f, 1.0f);
        return Mth.clamp(0.12f * t + 0.88f * (float) Math.pow(t, 2.5), 0.0f, 1.0f);
    }

    /** J-shaped red mark accumulation curve: barely perceptible early, deepening smoothly on sustained pinch. */
    static float applyRedMarkJCurve(float progress) {
        float p = Mth.clamp(progress, 0.0f, 1.0f);
        return Mth.clamp(0.08f * p + 0.92f * (float) Math.pow(p, 2.8), 0.0f, 1.0f);
    }

    static boolean isSkinMaterial(String materialName) {
        if (materialName == null || materialName.isBlank()) return false;
        return SKIN_ALLOW.matcher(materialName).find() && !SKIN_DENY.matcher(materialName).find();
    }

    void updateHover(boolean enabled, int mouseX, int mouseY) {
        if (!enabled || active) {
            if (!enabled) clearHover();
            return;
        }
        long now = Util.getMillis();
        boolean moved = Math.abs(mouseX - lastHoverX) > 2 || Math.abs(mouseY - lastHoverY) > 2;
        if (now < nextHoverAt && !moved) return;
        if (moved && now < nextHoverAt - (HOVER_IDLE_MS - HOVER_MOVE_MS)) return;

        long generation = hoverGeneration;
        if (ModelPartPicker.requestPullHover(owner, mouseX, mouseY, hit -> {
            if (generation != hoverGeneration || active) return;
            hover = resolveHover(hit);
        })) {
            lastHoverX = mouseX;
            lastHoverY = mouseY;
            nextHoverAt = now + (moved ? HOVER_MOVE_MS : HOVER_IDLE_MS);
        }
    }

    private Hover resolveHover(ModelPartPicker.Hit hit) {
        if (hit == null || hit.surface() == null || hit.position() == null) return null;
        long handle = hit.surface().model();
        ModelEntityTarget actor = owner.resolveReachableActor(handle);
        if (actor == null) return null;
        var nf = NativeFunc.GetInst();
        int bone = owner.resolveContactBone(hit);
        if (bone < 0) return null;
        String material = nf.GetMaterialName(handle, hit.material());
        if (material == null) material = "";
        String boneName = nf.GetBoneName(handle, bone);
        if (boneName == null) boneName = "";
        Vec3 worldNormal = hit.normal();
        if (worldNormal == null || worldNormal.lengthSqr() < 1e-6) {
            var cam = Minecraft.getInstance().gameRenderer.getMainCamera();
            worldNormal = cam.getPosition().subtract(hit.position()).normalize();
        } else {
            worldNormal = worldNormal.normalize();
        }
        return new Hover(handle, actor.uuid(), actor.displayName(), actor.modelName(), material, hit.material(), bone, boneName,
                hit.position(), new Vec3(hit.surface().modelPosition()), hit.restPosition(), worldNormal);
    }

    void resetPreviewSpan() {
        previewSpanMeters = DEFAULT_SPAN_METERS;
    }

    float previewSpanMeters() {
        return previewSpanMeters;
    }

    static float computeExpandedSpan(float startSpan, double upPixels) {
        if (upPixels <= 0.0) return Mth.clamp(startSpan, MIN_FLAT_SPAN_METERS, MAX_SPAN_METERS);
        double gain = (upPixels / EXPAND_DRAG_PIXELS) * (MAX_SPAN_METERS - DEFAULT_SPAN_METERS);
        return Mth.clamp((float) (startSpan + gain), MIN_FLAT_SPAN_METERS, MAX_SPAN_METERS);
    }

    /** Wider finger spans attenuate twisting: 100% at <= 5 cm, linearly down to 10% at 15 cm. */
    static float twistScaleForSpan(float spanMeters) {
        if (spanMeters <= DEFAULT_SPAN_METERS) return 1.0f;
        float t = Mth.clamp((spanMeters - DEFAULT_SPAN_METERS) / (MAX_SPAN_METERS - DEFAULT_SPAN_METERS), 0.0f, 1.0f);
        return 1.0f - 0.9f * t;
    }

    private float effectiveTwistRad() {
        return twistRad * twistScaleForSpan(currentSpanMeters());
    }

    void beginSpanTest(double y) {
        active = true;
        pressY = y;
        highestY = y;
        pressStartSpanMeters = previewSpanMeters;
        activeMaxSpanMeters = previewSpanMeters;
        activeMinSpanMeters = MIN_FLAT_SPAN_METERS;
        squeeze = 0f;
    }

    void press(double x, double y) {
        Hover existingHover = hover;
        cancel(false);
        active = true;
        pressY = y;
        highestY = y;
        pressStartSpanMeters = previewSpanMeters;
        activeMaxSpanMeters = previewSpanMeters;
        squeeze = 0f;
        twistRad = 0f;
        markEnvelope = 0f;
        peakMark = 0f;
        peakTwistRatio = 0f;
        lastMarkTickMs = -1L;
        if (existingHover != null) {
            startFromHover(existingHover);
            return;
        }
        pendingClick = true;
        long generation = ++hoverGeneration;
        ModelPartPicker.requestSurfaceClick(owner, x, y, hit -> {
            if (!active || !pendingClick || generation != hoverGeneration) return;
            pendingClick = false;
            Hover resolved = resolveHover(hit);
            if (resolved == null) {
                cancel(false);
                return;
            }
            startFromHover(resolved);
        });
    }

    private void startFromHover(Hover target) {
        activeHandle = target.handle();
        activeTargetId = target.entityId();
        activeTargetName = target.entityName();
        activeModelName = target.modelName();
        activeMaterial = target.material();
        activeMaterialIndex = target.materialIndex();
        activeBoneName = target.boneName();
        activeBone = target.bone();
        activeRestPos = target.restPos();
        activeOriginModel = target.modelPos();
        pendingWorldNormal = target.worldNormal();
        pendingModelPos = target.modelPos();
        hover = null;
        TouchMacroManager.yieldForManualInteraction(target.entityId());
        if (owner.admitPinchTarget(target.handle(), target.entityId())) {
            awaitingPermission = false;
        } else {
            // Follow BodyInteractionApi.registerClientContactGuard contract: a false result before
            // activation may mean an async watch or stealth probe is in flight; keep retrying in tick().
            awaitingPermission = true;
            permissionDeadlineMs = Util.getMillis() + 2000L;
        }
    }

    private void beginNativePinch(Matrix4d worldFromModel) {
        if (!active || awaitingPermission || nativeStarted || activeHandle == 0
                || pendingWorldNormal == null || pendingModelPos == null) return;
        Matrix4d modelFromWorld = new Matrix4d(worldFromModel).invert();
        if (!modelFromWorld.isFinite()) return;

        double scale = modelFromWorld.transformDirection(new Vector3d(1.0, 0.0, 0.0)).length();
        float pmxPerMeter = (Double.isFinite(scale) && scale > 1e-4) ? (float) scale : 11.11f;
        activePmxPerMeter = pmxPerMeter;

        Vec3 worldAxis = fingerAxisWorld(pendingWorldNormal, angleRad);
        Vector3d modelNormal = modelFromWorld.transformDirection(
                new Vector3d(pendingWorldNormal.x, pendingWorldNormal.y, pendingWorldNormal.z)).normalize();
        Vector3d modelAxis = modelFromWorld.transformDirection(
                new Vector3d(worldAxis.x, worldAxis.y, worldAxis.z)).normalize();
        if (!modelNormal.isFinite() || !modelAxis.isFinite()) return;

        var nf = NativeFunc.GetInst();
        if (nf.GetBoneTransformByIndex(activeHandle, activeBone, boneMatrix)) {
            Matrix4f invBone = new Matrix4f().set(boneMatrix).invert();
            if (invBone.isFinite()) {
                anchorCenterLocal = invBone.transformPosition(new Vector3f((float) pendingModelPos.x, (float) pendingModelPos.y, (float) pendingModelPos.z));
                anchorNormalLocal = invBone.transformDirection(new Vector3f((float) modelNormal.x, (float) modelNormal.y, (float) modelNormal.z)).normalize();
                anchorAxisLocal = invBone.transformDirection(new Vector3f((float) modelAxis.x, (float) modelAxis.y, (float) modelAxis.z)).normalize();
            }
        }

        float maxSpanModel = activeMaxSpanMeters * pmxPerMeter;
        float minFlatSpanModel = MIN_FLAT_SPAN_METERS * pmxPerMeter;
        BodyPreviewClient.yieldPhysical(activeTargetId);
        float measuredMinModel = nf.BeginBodyPinch(
                activeHandle, activeBone,
                (float) pendingModelPos.x, (float) pendingModelPos.y, (float) pendingModelPos.z,
                (float) modelNormal.x, (float) modelNormal.y, (float) modelNormal.z,
                (float) modelAxis.x, (float) modelAxis.y, (float) modelAxis.z,
                maxSpanModel, minFlatSpanModel);
        activeMinSpanMeters = Mth.clamp(measuredMinModel / pmxPerMeter,
                MIN_FLAT_SPAN_METERS, Math.max(MIN_FLAT_SPAN_METERS, activeMaxSpanMeters));
        TouchMacroManager.recordPinchBegin(activeTargetId, activeTargetName, activeModelName, activeBoneName,
                (float) pendingModelPos.x, (float) pendingModelPos.y, (float) pendingModelPos.z,
                (float) modelNormal.x, (float) modelNormal.y, (float) modelNormal.z,
                (float) modelAxis.x, (float) modelAxis.y, (float) modelAxis.z,
                maxSpanModel, minFlatSpanModel);
        nativeStarted = true;
        pendingWorldNormal = null;
        pendingModelPos = null;
        previewPinch();
        nf.UpdateBodyPinch(activeHandle, squeeze, effectiveTwistRad(), maxSpanModel);
        publishPinchEvent("begin");
    }

    float currentSpanMeters() {
        return Mth.clamp(Mth.lerp(squeeze, activeMaxSpanMeters, activeMinSpanMeters),
                MIN_FLAT_SPAN_METERS, MAX_SPAN_METERS);
    }

    void drag(double y) {
        if (!active) return;
        if (y < highestY) {
            // Dragging upward widens the grip up to 15 cm and remembers it while Alt stays held.
            highestY = y;
            activeMaxSpanMeters = computeExpandedSpan(pressStartSpanMeters, pressY - highestY);
            squeeze = 0.0f;
        } else {
            // Dragging downward from the highest point tightens along a smooth J-curve (down to 0.5 cm).
            float linear = Mth.clamp((float) ((y - highestY) / SQUEEZE_DRAG_PIXELS), 0.0f, 1.0f);
            squeeze = applyJCurve(linear);
        }
        // Track the live span (both widened AND narrowed) so releasing left-click keeps it while Alt stays held.
        previewSpanMeters = currentSpanMeters();
        if (activeHandle != 0 && nativeStarted) {
            float maxSpanModel = activeMaxSpanMeters * activePmxPerMeter;
            float effTwist = effectiveTwistRad();
            NativeFunc.GetInst().UpdateBodyPinch(activeHandle, squeeze, effTwist, maxSpanModel);
            TouchMacroManager.recordPinchFrame(squeeze, effTwist, maxSpanModel);
        }
    }

    boolean scroll(double delta, boolean altHoverActive) {
        if (!Double.isFinite(delta) || delta == 0.0) return false;
        if (active) {
            twistRad = Mth.clamp(twistRad + (float) (-delta) * TWIST_STEP_RAD, -MAX_TWIST_RAD, MAX_TWIST_RAD);
            if (activeHandle != 0 && nativeStarted) {
                float maxSpanModel = activeMaxSpanMeters * activePmxPerMeter;
                float effTwist = effectiveTwistRad();
                NativeFunc.GetInst().UpdateBodyPinch(activeHandle, squeeze, effTwist, maxSpanModel);
                TouchMacroManager.recordPinchFrame(squeeze, effTwist, maxSpanModel);
            }
            return true;
        }
        if (altHoverActive && hover != null) {
            angleRad += (float) (-delta) * ROTATE_STEP_RAD;
            return true;
        }
        return false;
    }

    void tick() {
        if (!active || activeHandle == 0 || pendingClick) return;
        long now = Util.getMillis();
        if (awaitingPermission) {
            if (activeTargetId != null && owner.admitPinchTarget(activeHandle, activeTargetId)) {
                awaitingPermission = false;
            } else if (owner.resolveReachableActor(activeHandle) == null || now >= permissionDeadlineMs) {
                cancel(false);
            }
            return;
        }
        if (activeTargetId == null || !owner.admitPinchTarget(activeHandle, activeTargetId)) {
            cancel(false);
            return;
        }
        if (!nativeStarted) return;
        TouchMacroManager.recordPinchFrame(squeeze, effectiveTwistRad(), activeMaxSpanMeters * activePmxPerMeter);
        publishPinchUpdateIfNeeded();
        previewPinch();
        updateLiveSkinMarkPreview(now);
    }

    private void previewPinch() {
        if (anchorCenterLocal != null && anchorNormalLocal != null && anchorAxisLocal != null) {
            owner.previewPhysical(new BodyPreview.Pinch(activeBoneName, point(anchorCenterLocal), point(anchorNormalLocal),
                    point(anchorAxisLocal), MIN_FLAT_SPAN_METERS * activePmxPerMeter, activeMaxSpanMeters * activePmxPerMeter,
                    squeeze, effectiveTwistRad()));
        }
    }

    private void updateLiveSkinMarkPreview(long now) {
        if (activeTargetId == null || activeRestPos == null || !isSkinMaterial(activeMaterial)) return;
        float dtMs = lastMarkTickMs < 0 ? 50.0f : Mth.clamp((float) (now - lastMarkTickMs), 1.0f, 120.0f);
        lastMarkTickMs = now;

        float effTwistRatio = Mth.clamp(Math.abs(effectiveTwistRad()) / MAX_TWIST_RAD, 0.0f, 1.0f);
        float targetDrive = Mth.clamp(squeeze * 0.95f + effTwistRatio * 0.90f, 0.0f, 1.0f);
        // Very short (~200 ms) smooth J-transition directly tracking pinch & twist distance.
        float alpha = 1.0f - (float) Math.exp(-dtMs / MARK_TRANSITION_MS);
        markEnvelope = Mth.lerp(alpha, markEnvelope, targetDrive);
        float liveMark = applyRedMarkJCurve(markEnvelope);
        peakMark = Math.max(peakMark, liveMark);
        peakTwistRatio = Math.max(peakTwistRatio, effTwistRatio);

        if (liveMark < 0.02f) {
            SurfaceCanvasClient.setPinchPreview(activeTargetId, activeModelName, null);
            return;
        }
        if (!sampleRestFrame()) return;

        float rx = (float) activeRestPos.x;
        float ry = (float) activeRestPos.y;
        float rz = (float) activeRestPos.z;
        float offset = Math.max(lastMarkHalfGapModel, activePmxPerMeter * 0.0025f);
        float tipR = Mth.clamp(activePmxPerMeter * 0.014f, 0.14f, 0.36f);
        float[] restN = new float[]{lastRestNormal.x, lastRestNormal.y, lastRestNormal.z};

        List<Decal> decals = new ArrayList<>(3);
        float ax = rx + lastRestAxis.x * offset, ay = ry + lastRestAxis.y * offset, az = rz + lastRestAxis.z * offset;
        float bx = rx - lastRestAxis.x * offset, by = ry - lastRestAxis.y * offset, bz = rz - lastRestAxis.z * offset;
        // Style 7 (PINCH_BLUSH) with jaggedness=1.0: noise-free pale inner press seamlessly grading into soft pink outer halo.
        float opacity = Mth.clamp(liveMark * 0.44f, 0.0f, 0.46f);
        decals.add(new Decal(activeMaterial, Decal.PINCH_BLUSH, ax, ay, az, tipR, tipR, tipR, BLUSH_RED_RGB, opacity, 1.0, 17,
                restN, null, null, 0, null, null, 0, 0));
        decals.add(new Decal(activeMaterial, Decal.PINCH_BLUSH, bx, by, bz, tipR, tipR, tipR, BLUSH_RED_RGB, opacity, 1.0, 31,
                restN, null, null, 0, null, null, 0, 0));
        if (effTwistRatio >= 0.10f) {
            float twistSpanR = Mth.clamp(offset + tipR * 0.55f, tipR, 0.85f);
            float twistOpacity = Mth.clamp(liveMark * effTwistRatio * 0.36f, 0.0f, 0.38f);
            decals.add(new Decal(activeMaterial, Decal.PINCH_BLUSH, rx, ry, rz, twistSpanR, tipR * 0.9f, tipR,
                    BLUSH_RED_RGB, twistOpacity, 0.85, 43, restN, null, null, 0, null, null, 0, 0));
        }
        SurfaceCanvasClient.setPinchPreview(activeTargetId, activeModelName, decals);
        if (!pinchReactionPublished) {
            pinchReactionPublished = true;
            PinchOverlayClientApi.publish(activeTargetId, activeModelName, activeMaterial, liveMark);
        }
    }

    private boolean sampleRestFrame() {
        var nf = NativeFunc.GetInst();
        if (!nf.GetBodyPinchUniforms(activeHandle, pinchUniforms)) return false;
        lastMarkHalfGapModel = pinchUniforms[7];
        Vector3f posedNormal = new Vector3f(pinchUniforms[4], pinchUniforms[5], pinchUniforms[6]);
        Vector3f posedAxis = new Vector3f(pinchUniforms[8], pinchUniforms[9], pinchUniforms[10]);
        if (posedAxis.lengthSquared() < 0.25f) return false;
        // Apply current effective twist to rest axis so twist marks match the visual finger orientation.
        Vec3 twisted = rotateAroundAxis(
                new Vec3(posedAxis.x, posedAxis.y, posedAxis.z),
                new Vec3(posedNormal.x, posedNormal.y, posedNormal.z).normalize(),
                pinchUniforms[12]);
        Vector3f restAxis = new Vector3f((float) twisted.x, (float) twisted.y, (float) twisted.z);
        Vector3f restNormal = new Vector3f(posedNormal);
        if (nf.GetBoneTransformByIndex(activeHandle, activeBone, boneMatrix)) {
            Matrix3f rotInv = new Matrix3f();
            new Matrix4f().set(boneMatrix).get3x3(rotInv);
            if (Math.abs(rotInv.determinant()) > 1e-6f) {
                rotInv.invert();
                rotInv.transform(restAxis);
                rotInv.transform(restNormal);
            }
        }
        if (restAxis.lengthSquared() < 1e-6f) restAxis.set(1, 0, 0); else restAxis.normalize();
        if (restNormal.lengthSquared() < 1e-6f) restNormal.set(0, 0, 1); else restNormal.normalize();
        lastRestAxis.set(restAxis);
        lastRestNormal.set(restNormal);
        return true;
    }

    /** On left-mouse release, immediately flip pale blanching into centre-richest Gaussian red marks that fade smoothly. */
    private void commitReleaseHyperemiaMarks() {
        if (activeTargetId == null || activeModelName.isEmpty()) return;
        SurfaceCanvasClient.setPinchPreview(activeTargetId, activeModelName, null);
        if (activeRestPos == null || !isSkinMaterial(activeMaterial) || peakMark < 0.05f) return;
        sampleRestFrame();

        float rx = (float) activeRestPos.x;
        float ry = (float) activeRestPos.y;
        float rz = (float) activeRestPos.z;
        float offset = Math.max(lastMarkHalfGapModel, activePmxPerMeter * 0.0025f);
        float tipR = Mth.clamp(activePmxPerMeter * 0.015f, 0.15f, 0.38f);
        float[] restN = new float[]{lastRestNormal.x, lastRestNormal.y, lastRestNormal.z};

        float ax = rx + lastRestAxis.x * offset, ay = ry + lastRestAxis.y * offset, az = rz + lastRestAxis.z * offset;
        float bx = rx - lastRestAxis.x * offset, by = ry - lastRestAxis.y * offset, bz = rz - lastRestAxis.z * offset;

        // Style 7 with jaggedness=0.0: pure noise-free Gaussian hyperemia, richest at the press centre, fading outward.
        List<Decal> released = new ArrayList<>(3);
        float tipOpacity = Mth.clamp(peakMark * 0.42f, 0.10f, 0.44f);
        released.add(new Decal(activeMaterial, Decal.PINCH_BLUSH, ax, ay, az, tipR, tipR, tipR, BLUSH_RED_RGB, tipOpacity, 0.0, 17,
                restN, null, null, 0, null, null, 0, 0));
        released.add(new Decal(activeMaterial, Decal.PINCH_BLUSH, bx, by, bz, tipR, tipR, tipR, BLUSH_RED_RGB, tipOpacity, 0.0, 31,
                restN, null, null, 0, null, null, 0, 0));
        if (peakTwistRatio >= 0.10f) {
            float twistSpanR = Mth.clamp(offset + tipR * 0.60f, tipR, 0.90f);
            float twistOpacity = Mth.clamp(peakTwistRatio * 0.36f, 0.09f, 0.38f);
            released.add(new Decal(activeMaterial, Decal.PINCH_BLUSH, rx, ry, rz, twistSpanR, tipR * 0.92f, tipR,
                    BLUSH_RED_RGB, twistOpacity, 0.0, 43, restN, null, null, 0, null, null, 0, 0));
        }
        SurfaceCanvasClient.addFadingPinchMarks(activeTargetId, activeModelName, released,
                RELEASE_MARK_HOLD_MS, RELEASE_MARK_FADE_MS);
    }

    private void publishPinchEvent(String phase) {
        if (activeTargetId == null || activeModelName.isEmpty()) return;
        float twistRatio = Mth.clamp(Math.abs(effectiveTwistRad()) / MAX_TWIST_RAD, 0.0f, 1.0f);
        owner.reportPinchSample(phase, activeTargetId, activeModelName, activeMaterial, activeMaterialIndex,
                activeBoneName, twistRatio, squeeze, activeOriginModel, activeRestPos);
        if ("begin".equals(phase)) eventBegun = true;
        if ("end".equals(phase)) eventBegun = false;
        lastReportedSqueeze = squeeze;
        lastReportedTwist = twistRatio;
        var player = Minecraft.getInstance().player;
        lastReportedTick = player == null ? Integer.MIN_VALUE : player.tickCount;
    }

    private void publishPinchUpdateIfNeeded() {
        if (!eventBegun) {
            publishPinchEvent("begin");
            return;
        }
        var player = Minecraft.getInstance().player;
        int tick = player == null ? 0 : player.tickCount;
        float twistRatio = Mth.clamp(Math.abs(effectiveTwistRad()) / MAX_TWIST_RAD, 0.0f, 1.0f);
        boolean changed = Math.abs(squeeze - lastReportedSqueeze) >= 0.04f
                || Math.abs(twistRatio - lastReportedTwist) >= 0.05f;
        if ((changed && tick != lastReportedTick) || tick - lastReportedTick >= 8) {
            publishPinchEvent("update");
        }
    }

    void release() {
        if (!active) return;
        previewSpanMeters = currentSpanMeters();
        commitReleaseHyperemiaMarks();
        TouchMacroManager.finishRecordingIfActive();
        if (eventBegun) publishPinchEvent("end");
        long handle = activeHandle;
        resetActiveState();
        if (handle != 0) {
            NativeFunc.GetInst().EndBodyPinch(handle, true);
        }
    }

    void cancel(boolean smooth) {
        clearHover();
        if (activeTargetId != null && !activeModelName.isEmpty()) {
            SurfaceCanvasClient.setPinchPreview(activeTargetId, activeModelName, null);
        }
        if (eventBegun) publishPinchEvent("end");
        long handle = activeHandle;
        resetActiveState();
        if (handle != 0) {
            NativeFunc.GetInst().EndBodyPinch(handle, smooth);
        }
    }

    private static Point point(Vector3f v) { return new Point(v.x, v.y, v.z); }

    private void resetActiveState() {
        if (nativeStarted) BodyPreviewClient.end();
        active = false;
        pendingClick = false;
        awaitingPermission = false;
        permissionDeadlineMs = 0L;
        nativeStarted = false;
        eventBegun = false;
        pinchReactionPublished = false;
        activeHandle = 0;
        activeTargetId = null;
        activeTargetName = "";
        activeModelName = "";
        activeMaterial = "";
        activeMaterialIndex = -1;
        activeBoneName = "";
        activeBone = -1;
        activeRestPos = null;
        activeOriginModel = null;
        pendingWorldNormal = null;
        pendingModelPos = null;
        anchorCenterLocal = null;
        anchorNormalLocal = null;
        anchorAxisLocal = null;
        squeeze = 0f;
        twistRad = 0f;
        lastReportedSqueeze = -1f;
        lastReportedTwist = -1f;
        lastReportedTick = Integer.MIN_VALUE;
        markEnvelope = 0f;
        peakMark = 0f;
        peakTwistRatio = 0f;
        lastMarkTickMs = -1L;
    }

    void clearHover() {
        hoverGeneration++;
        nextHoverAt = 0;
        hover = null;
    }

    void drawWorldOverlay(Camera camera, Matrix4f view, Map<Long, Matrix4d> worldFromModels) {
        if (active && activeHandle != 0) {
            Matrix4d wfm = worldFromModels.get(activeHandle);
            if (wfm != null && wfm.isFinite()) {
                if (!nativeStarted && !awaitingPermission) {
                    beginNativePinch(wfm);
                }
                int r = (int) Mth.lerp(squeeze, 155, 255);
                int g = (int) Mth.lerp(squeeze, 222, 130);
                int b = (int) Mth.lerp(squeeze, 255, 150);
                var nf = NativeFunc.GetInst();
                if (nativeStarted && nf.GetBodyPinchUniforms(activeHandle, pinchUniforms)) {
                    Vector3d centerW = wfm.transformPosition(new Vector3d(pinchUniforms[0], pinchUniforms[1], pinchUniforms[2]));
                    Vector3d normalW = wfm.transformDirection(new Vector3d(pinchUniforms[4], pinchUniforms[5], pinchUniforms[6])).normalize();
                    Vector3d axisW = wfm.transformDirection(new Vector3d(pinchUniforms[8], pinchUniforms[9], pinchUniforms[10])).normalize();
                    double modelToWorld = wfm.transformDirection(new Vector3d(1.0, 0.0, 0.0)).length();
                    double halfGapW = pinchUniforms[7] * modelToWorld;
                    if (centerW.isFinite() && normalW.isFinite() && axisW.isFinite() && Double.isFinite(halfGapW)) {
                        Vec3 c = new Vec3(centerW.x, centerW.y, centerW.z);
                        Vec3 n = new Vec3(normalW.x, normalW.y, normalW.z);
                        Vec3 u = rotateAroundAxis(new Vec3(axisW.x, axisW.y, axisW.z), n, pinchUniforms[12]);
                        drawPinchRings(camera.getPosition(), view, c, n, u, halfGapW, 0.0085, r, g, b, 220);
                    }
                } else if (anchorCenterLocal != null && anchorNormalLocal != null && anchorAxisLocal != null
                        && nf.GetBoneTransformByIndex(activeHandle, activeBone, boneMatrix)) {
                    // Fallback while squeeze == 0 && twist == 0 (initial press or relaxed drag back to origin).
                    Matrix4f bm = new Matrix4f().set(boneMatrix);
                    Vector3f cm = bm.transformPosition(new Vector3f(anchorCenterLocal));
                    Vector3f nm = bm.transformDirection(new Vector3f(anchorNormalLocal)).normalize();
                    Vector3f am = bm.transformDirection(new Vector3f(anchorAxisLocal)).normalize();
                    Vector3d centerW = wfm.transformPosition(new Vector3d(cm.x, cm.y, cm.z));
                    Vector3d normalW = wfm.transformDirection(new Vector3d(nm.x, nm.y, nm.z)).normalize();
                    Vector3d axisW = wfm.transformDirection(new Vector3d(am.x, am.y, am.z)).normalize();
                    if (centerW.isFinite() && normalW.isFinite() && axisW.isFinite()) {
                        Vec3 n = new Vec3(normalW.x, normalW.y, normalW.z);
                        Vec3 u = rotateAroundAxis(new Vec3(axisW.x, axisW.y, axisW.z), n, effectiveTwistRad());
                        drawPinchRings(camera.getPosition(), view, new Vec3(centerW.x, centerW.y, centerW.z),
                                n, u, activeMaxSpanMeters * 0.5, 0.0085, r, g, b, 220);
                    }
                } else if (pendingModelPos != null && pendingWorldNormal != null) {
                    Vector3d centerW = wfm.transformPosition(new Vector3d(pendingModelPos.x, pendingModelPos.y, pendingModelPos.z));
                    if (centerW.isFinite()) {
                        Vec3 u = fingerAxisWorld(pendingWorldNormal, angleRad);
                        drawPinchRings(camera.getPosition(), view, new Vec3(centerW.x, centerW.y, centerW.z),
                                pendingWorldNormal, u, previewSpanMeters * 0.5, 0.008, 155, 222, 255, 195);
                    }
                }
            }
            return;
        }
        Hover h = hover;
        if (h == null) return;
        Vec3 u = fingerAxisWorld(h.worldNormal(), angleRad);
        drawPinchRings(camera.getPosition(), view, h.worldPos(), h.worldNormal(), u,
                previewSpanMeters * 0.5, 0.008, 155, 222, 255, 195);
    }

    private static Vec3 rotateAroundAxis(Vec3 v, Vec3 axis, double angle) {
        if (Math.abs(angle) < 1e-6) return v;
        double c = Math.cos(angle);
        double s = Math.sin(angle);
        return v.scale(c).add(axis.cross(v).scale(s)).add(axis.scale(axis.dot(v) * (1.0 - c))).normalize();
    }

    void drawHud(GuiGraphics gui, Font font, boolean cursorOnly) {
        if (cursorOnly) return;
        if (active) {
            float currentSpanCm = Math.round(currentSpanMeters() * 1000f) / 10f;
            int deg = Math.round((float) Math.toDegrees(effectiveTwistRad()));
            String twistStr = deg == 0 ? "" : " · " + (deg > 0 ? "+" : "") + deg + "°";
            gui.drawString(font, "Pinch  " + currentSpanCm + " cm" + twistStr, 10, 34, 0xffb3c1);
        } else if (hover != null) {
            int deg = Math.floorMod(Math.round((float) Math.toDegrees(angleRad)), 360);
            gui.drawString(font, "Pinch  " + (Math.round(previewSpanMeters * 1000f) / 10f) + " cm · " + deg + "°",
                    10, 34, 0x9bdeff);
        }
    }

    private static Vec3 fingerAxisWorld(Vec3 normal, float angle) {
        Vec3 ref = Math.abs(normal.y) < 0.9 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
        Vec3 t1 = ref.cross(normal).normalize();
        Vec3 t2 = normal.cross(t1).normalize();
        return t1.scale(Math.cos(angle)).add(t2.scale(Math.sin(angle))).normalize();
    }

    private static void drawPinchRings(Vec3 cameraPos, Matrix4f view, Vec3 center, Vec3 normal, Vec3 axis,
                                       double halfGap, double ringRadius, int r, int g, int b, int a) {
        Vec3 vAxis = normal.cross(axis).normalize();
        // Lift slightly along outward normal to avoid Z-fighting with the character surface.
        Vec3 lifted = center.add(normal.scale(0.003)).subtract(cameraPos);
        Vec3 tipA = lifted.add(axis.scale(halfGap));
        Vec3 tipB = lifted.subtract(axis.scale(halfGap));

        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        var lines = RenderType.debugLineStrip(1.5);
        var pose = new PoseStack();
        pose.mulPoseMatrix(view);

        for (Vec3 tip : new Vec3[]{tipA, tipB}) {
            var vertices = buffers.getBuffer(lines);
            for (int i = 0; i <= 20; i++) {
                double ang = i * (2.0 * Math.PI / 20.0);
                Vec3 p = tip.add(axis.scale(Math.cos(ang) * ringRadius)).add(vAxis.scale(Math.sin(ang) * ringRadius));
                vertices.vertex(pose.last().pose(), (float) p.x, (float) p.y, (float) p.z)
                        .color(r, g, b, a).endVertex();
            }
            buffers.endBatch(lines);
        }

        // Connecting guide line between the two fingertips.
        var connector = buffers.getBuffer(lines);
        connector.vertex(pose.last().pose(), (float) tipA.x, (float) tipA.y, (float) tipA.z)
                .color(r, g, b, a / 2).endVertex();
        connector.vertex(pose.last().pose(), (float) tipB.x, (float) tipB.y, (float) tipB.z)
                .color(r, g, b, a / 2).endVertex();
        buffers.endBatch(lines);
    }
}
