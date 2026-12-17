package com.shiroha.mmdskin.ui.selector;

import com.mojang.blaze3d.platform.InputConstants;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.ui.EditorCameraOrbit;
import java.util.UUID;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.lwjgl.glfw.GLFW;

/**
 * Orbit state belongs to the open editor. Pan and focus are relative to its moving subject.
 * In body interaction mode, defaults to a smooth WASD-driven capsule shell anchored along
 * the subject's live torso bone segment, while keeping full mouse orbit/pan compatibility
 * and smoothly returning to the capsule shell whenever WASD is pressed again.
 */
public final class SkinEditorCamera {
    static final double CAPSULE_S_MIN = -0.35;
    static final double CAPSULE_S_MAX = 1.35;
    private static final double CAP_MAX_ANGLE_RAD = Math.toRadians(78.0);
    private static final double WASD_AZIMUTH_SPEED = 2.05; // rad/s
    private static final double WASD_AXIAL_SPEED = 1.15;   // spine-lengths/s
    private static final double RETURN_RATE = 9.0;
    private static final String[] TOP_BONES = {"頭", "head", "Head", "首", "上半身2"};
    private static final String[] BOTTOM_BONES = {"下半身", "hips", "Hips", "pelvis", "Pelvis", "腰", "センター"};

    private final UUID subjectId;
    private final boolean capsuleEnabled;
    private Entity subject;
    private CameraType previousView;
    private Vec3 offset = Vec3.ZERO;
    private final EditorCameraOrbit orbit = new EditorCameraOrbit();
    private double distance;
    private boolean initialized;

    // Torso-bone capsule track state (used when capsuleEnabled == true).
    private final float[] boneBuf = new float[16];
    private Vec3 capsuleBot;
    private Vec3 capsuleTop;
    private Vec3 refAxisU = new Vec3(1, 0, 0);
    private double capsuleS = 0.62;
    private double capsulePhi = 0.0;
    private double velS = 0.0;
    private double velPhi = 0.0;
    private boolean capsuleDetached = false;
    private double returnBlend = 1.0;
    private Vec3 returnFromPos = Vec3.ZERO;
    private float returnFromYaw = 0f;
    private float returnFromPitch = 0f;
    private Vec3 lastResolvedPos = Vec3.ZERO;
    private float lastResolvedYaw = 0f;
    private float lastResolvedPitch = 0f;
    private long lastStepNs = 0L;

    SkinEditorCamera(UUID subjectId) {
        this(subjectId, false);
    }

    SkinEditorCamera(UUID subjectId, boolean capsuleEnabled) {
        this.subjectId = subjectId;
        this.capsuleEnabled = capsuleEnabled;
    }

    UUID subjectId() { return subjectId; }

    void open(Minecraft mc) {
        if (previousView == null && mc.options.getCameraType().isFirstPerson()) {
            previousView = mc.options.getCameraType();
            mc.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
        }
    }

    void close(Minecraft mc) {
        if (previousView != null) mc.options.setCameraType(previousView);
        previousView = null;
    }

    public static SkinEditorCamera active(net.minecraft.client.Camera camera, float partialTick) {
        var mc = Minecraft.getInstance();
        if (!(mc.screen instanceof ModelGrabView screen) || mc.level == null
                || camera != mc.gameRenderer.getMainCamera()) return null;
        var editor = screen.editorCamera();
        if (editor.subjectId == null) editor.subject = mc.player;
        else if (editor.subject == null || editor.subject.isRemoved() || editor.subject.level() != mc.level) {
            editor.subject = null;
            for (Entity candidate : mc.level.entitiesForRendering()) {
                if (candidate.getUUID().equals(editor.subjectId)) { editor.subject = candidate; break; }
            }
        }
        if (editor.subject == null && screen instanceof BodyInteractionScreen) editor.subject = mc.player;
        if (editor.subject == null) return null;
        if (!editor.initialized) {
            float initYaw = editor.subject.getViewYRot(partialTick) + 180;
            editor.orbit.setAngles(initYaw, 4);
            double fov = Math.toRadians(mc.options.fov().get());
            editor.distance = Mth.clamp(editor.subject.getBbHeight() * 0.65 / Math.tan(fov / 2), 1.0, 12.0);
            editor.initialized = true;
            if (editor.capsuleEnabled) {
                editor.ensureFallbackCapsule(partialTick);
                Vec3 initPos = editor.center(partialTick)
                        .subtract(Vec3.directionFromRotation(editor.orbit.pitch(), editor.orbit.yaw()).scale(editor.distance));
                editor.projectPointOntoCapsule(initPos);
                editor.lastResolvedPos = initPos;
                editor.lastResolvedYaw = editor.orbit.yaw();
                editor.lastResolvedPitch = editor.orbit.pitch();
            }
        }
        if (editor.capsuleEnabled) {
            editor.stepCapsule(mc, partialTick);
        }
        return editor;
    }

    /** Samples live torso bone world positions on the render thread so the capsule follows sitting/lying poses. */
    void updateTorsoCapsuleFromModel(long modelHandle, Matrix4d worldFromModel) {
        if (!capsuleEnabled || modelHandle == 0 || worldFromModel == null || !worldFromModel.isFinite()) return;
        Vec3 top = readBoneWorld(modelHandle, worldFromModel, TOP_BONES);
        Vec3 bot = readBoneWorld(modelHandle, worldFromModel, BOTTOM_BONES);
        if (top == null || bot == null) return;
        Vec3 spine = top.subtract(bot);
        double len = spine.length();
        if (len < 0.15 || !Double.isFinite(len)) return;
        // Extend the capsule bottom slightly below hips toward knees so S glides smoothly down the skirt/legs.
        Vec3 extendedBot = bot.subtract(spine.scale(0.35));
        if (capsuleTop == null || capsuleBot == null) {
            capsuleTop = top;
            capsuleBot = extendedBot;
        } else {
            capsuleTop = capsuleTop.lerp(top, 0.35);
            capsuleBot = capsuleBot.lerp(extendedBot, 0.35);
        }
    }

    private Vec3 readBoneWorld(long handle, Matrix4d worldFromModel, String[] names) {
        var nf = NativeFunc.GetInst();
        for (String name : names) {
            if (nf.GetBoneTransform(handle, name, boneBuf)) {
                var m = new Matrix4f().set(boneBuf);
                Vector3d w = worldFromModel.transformPosition(new Vector3d(m.m30(), m.m31(), m.m32()));
                if (w.isFinite()) return new Vec3(w.x, w.y, w.z);
            }
        }
        return null;
    }

    private void ensureFallbackCapsule(float tick) {
        if (subject == null) return;
        if (capsuleTop != null && capsuleBot != null && capsuleTop.distanceToSqr(capsuleBot) >= 0.04) return;
        Vec3 base = subject.getPosition(tick);
        double h = Math.max(0.6, subject.getBbHeight());
        capsuleBot = base.add(0, h * 0.28, 0);
        capsuleTop = base.add(0, h * 0.88, 0);
    }

    private void stepCapsule(Minecraft mc, float partialTick) {
        long now = System.nanoTime();
        double dt = lastStepNs == 0L ? 0.0 : Mth.clamp((now - lastStepNs) / 1_000_000_000.0, 0.0, 0.08);
        lastStepNs = now;

        ensureFallbackCapsule(partialTick);
        double inputW = 0.0, inputS = 0.0, inputA = 0.0, inputD = 0.0;
        if (mc.isWindowActive() && mc.screen instanceof BodyInteractionScreen) {
            long win = mc.getWindow().getWindow();
            if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_W)) inputW = 1.0;
            if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_S)) inputS = 1.0;
            if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_A)) inputA = 1.0;
            if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_D)) inputD = 1.0;
        }
        double axialInput = inputW - inputS;
        double azimuthInput = inputD - inputA; // D = move right (+phi), A = move left (-phi)
        boolean anyWasd = axialInput != 0.0 || azimuthInput != 0.0;

        if (anyWasd && capsuleDetached) {
            // Re-enter capsule smoothly from the closest shell point to the current mouse-moved camera.
            Vec3 currentFreePos = mousePosition(partialTick);
            returnFromPos = currentFreePos;
            returnFromYaw = orbit.yaw();
            returnFromPitch = orbit.pitch();
            projectPointOntoCapsule(currentFreePos);
            returnBlend = 0.0;
            capsuleDetached = false;
            velS = 0.0;
            velPhi = 0.0;
        }

        if (capsuleDetached) {
            Vec3 p = mousePosition(partialTick);
            lastResolvedPos = p;
            lastResolvedYaw = orbit.yaw();
            lastResolvedPitch = orbit.pitch();
            return;
        }

        if (dt > 0.0) {
            double accelAlpha = 1.0 - Math.exp(-12.0 * dt);
            velS = Mth.lerp(accelAlpha, velS, axialInput * WASD_AXIAL_SPEED);
            velPhi = Mth.lerp(accelAlpha, velPhi, azimuthInput * WASD_AZIMUTH_SPEED);
            capsuleS = Mth.clamp(capsuleS + velS * dt, CAPSULE_S_MIN, CAPSULE_S_MAX);
            capsulePhi = wrapRadians(capsulePhi + velPhi * dt);
            if (returnBlend < 1.0) {
                returnBlend = 1.0 - (1.0 - returnBlend) * Math.exp(-RETURN_RATE * dt);
                if (returnBlend > 0.999) returnBlend = 1.0;
            }
        }

        CapsulePose target = evaluateCapsulePose(capsuleBot, capsuleTop, refAxisU, capsuleS, capsulePhi, distance);
        refAxisU = target.nextRefU();

        if (returnBlend < 1.0) {
            lastResolvedPos = returnFromPos.lerp(target.position(), returnBlend);
            lastResolvedYaw = lerpAngleDegrees(returnFromYaw, target.yaw(), (float) returnBlend);
            lastResolvedPitch = Mth.lerp((float) returnBlend, returnFromPitch, target.pitch());
        } else {
            lastResolvedPos = target.position();
            lastResolvedYaw = target.yaw();
            lastResolvedPitch = target.pitch();
        }
    }

    private void detachToMouse() {
        if (!capsuleEnabled || capsuleDetached) return;
        // Synchronize current capsule pose into the free mouse orbit/offset for zero-jump handoff.
        if (subject != null) {
            CapsulePose current = evaluateCapsulePose(capsuleBot, capsuleTop, refAxisU, capsuleS, capsulePhi, distance);
            Vec3 anchor = returnBlend < 1.0
                    ? lastResolvedPos.add(Vec3.directionFromRotation(lastResolvedPitch, lastResolvedYaw).scale(distance))
                    : current.anchor();
            offset = anchor.subtract(center(Minecraft.getInstance().getFrameTime()));
            orbit.setAngles(lastResolvedYaw, lastResolvedPitch);
        }
        capsuleDetached = true;
        velS = 0.0;
        velPhi = 0.0;
    }

    private void projectPointOntoCapsule(Vec3 point) {
        if (capsuleBot == null || capsuleTop == null) return;
        Vec3 spine = capsuleTop.subtract(capsuleBot);
        double len = spine.length();
        if (len < 1e-4) return;
        Vec3 axis = spine.scale(1.0 / len);
        Vec3 u = orthonormalRefU(axis, refAxisU);
        Vec3 v = axis.cross(u).normalize();
        refAxisU = u;

        Vec3 rel = point.subtract(capsuleBot);
        double t = rel.dot(axis) / len;
        Vec3 closestOnSegment = capsuleBot.add(spine.scale(Mth.clamp(t, 0.0, 1.0)));
        Vec3 toPoint = point.subtract(closestOnSegment);
        double dist = toPoint.length();
        if (dist > 0.12 && Double.isFinite(dist)) {
            distance = Mth.clamp(dist, 0.22, 12.0);
        }

        Vec3 radial = toPoint.subtract(axis.scale(toPoint.dot(axis)));
        if (radial.lengthSqr() > 1e-8) {
            radial = radial.normalize();
            capsulePhi = Math.atan2(radial.dot(v), radial.dot(u));
        }

        if (t >= 0.0 && t <= 1.0) {
            capsuleS = t;
        } else if (t > 1.0) {
            double sinBeta = Mth.clamp(toPoint.dot(axis) / Math.max(dist, 1e-4), 0.0, 1.0);
            double beta = Math.asin(sinBeta);
            capsuleS = Mth.clamp(1.0 + (beta / CAP_MAX_ANGLE_RAD) * (CAPSULE_S_MAX - 1.0), 1.0, CAPSULE_S_MAX);
        } else {
            double sinBeta = Mth.clamp(-toPoint.dot(axis) / Math.max(dist, 1e-4), 0.0, 1.0);
            double beta = Math.asin(sinBeta);
            capsuleS = Mth.clamp(-(beta / CAP_MAX_ANGLE_RAD) * (-CAPSULE_S_MIN), CAPSULE_S_MIN, 0.0);
        }
    }

    record CapsulePose(Vec3 position, Vec3 anchor, float yaw, float pitch, Vec3 nextRefU) {}

    /** Pure geometry evaluator for the torso capsule shell (shared by runtime and unit tests). */
    static CapsulePose evaluateCapsulePose(Vec3 bot, Vec3 top, Vec3 prevRefU, double s, double phi, double radius) {
        Vec3 spine = top.subtract(bot);
        double len = spine.length();
        Vec3 axis = len > 1e-5 ? spine.scale(1.0 / len) : new Vec3(0, 1, 0);
        Vec3 u = orthonormalRefU(axis, prevRefU);
        Vec3 v = axis.cross(u).normalize();
        Vec3 radial = u.scale(Math.cos(phi)).add(v.scale(Math.sin(phi))).normalize();

        double clampedS = Mth.clamp(s, CAPSULE_S_MIN, CAPSULE_S_MAX);
        Vec3 anchor;
        Vec3 outDir;
        if (clampedS >= 0.0 && clampedS <= 1.0) {
            anchor = bot.add(spine.scale(clampedS));
            outDir = radial;
        } else if (clampedS > 1.0) {
            double frac = (clampedS - 1.0) / (CAPSULE_S_MAX - 1.0);
            double beta = frac * CAP_MAX_ANGLE_RAD;
            anchor = top;
            outDir = radial.scale(Math.cos(beta)).add(axis.scale(Math.sin(beta))).normalize();
        } else {
            double frac = (-clampedS) / (-CAPSULE_S_MIN);
            double beta = frac * CAP_MAX_ANGLE_RAD;
            anchor = bot;
            outDir = radial.scale(Math.cos(beta)).subtract(axis.scale(Math.sin(beta))).normalize();
        }

        Vec3 camPos = anchor.add(outDir.scale(radius));
        Vec3 look = anchor.subtract(camPos).normalize();
        float yaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
        float pitch = (float) Mth.clamp(Math.toDegrees(-Math.asin(Mth.clamp(look.y, -1.0, 1.0))), -89.0, 89.0);
        return new CapsulePose(camPos, anchor, yaw, pitch, u);
    }

    private static Vec3 orthonormalRefU(Vec3 axis, Vec3 prevRefU) {
        Vec3 candidate = prevRefU == null ? new Vec3(1, 0, 0) : prevRefU.subtract(axis.scale(prevRefU.dot(axis)));
        if (candidate.lengthSqr() < 1e-4) {
            Vec3 fallback = Math.abs(axis.y) < 0.9 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
            candidate = fallback.cross(axis);
        }
        return candidate.normalize();
    }

    private static double wrapRadians(double a) {
        while (a > Math.PI) a -= Math.PI * 2.0;
        while (a < -Math.PI) a += Math.PI * 2.0;
        return a;
    }

    private static float lerpAngleDegrees(float from, float to, float t) {
        float diff = Mth.wrapDegrees(to - from);
        return from + diff * t;
    }

    private Vec3 center(float tick) {
        return subject.getPosition(tick).add(0, subject.getBbHeight() * 0.53, 0);
    }

    private Vec3 mousePosition(float tick) {
        return center(tick).add(offset).subtract(Vec3.directionFromRotation(orbit.pitch(), orbit.yaw()).scale(distance));
    }

    public Vec3 position(float tick) {
        if (capsuleEnabled && !capsuleDetached) return lastResolvedPos;
        return mousePosition(tick);
    }

    public float yaw() {
        if (capsuleEnabled && !capsuleDetached) return lastResolvedYaw;
        return orbit.yaw();
    }

    public float pitch() {
        if (capsuleEnabled && !capsuleDetached) return lastResolvedPitch;
        return orbit.pitch();
    }

    void orbit(double dx, double dy) {
        detachToMouse();
        orbit.drag(dx, dy);
    }

    void pan(double dx, double dy, int height) {
        detachToMouse();
        var mc = Minecraft.getInstance();
        var camera = mc.gameRenderer.getMainCamera();
        double scale = 2 * distance * Math.tan(Math.toRadians(mc.options.fov().get()) / 2) / Math.max(height, 1);
        offset = offset.add(new Vec3(camera.getLeftVector()).scale(dx * scale))
                .add(new Vec3(camera.getUpVector()).scale(dy * scale));
    }

    void zoom(double wheel) {
        distance = EditorCameraOrbit.zoomDistance(distance, wheel, 0.22, 24.0);
    }

    void focus(Vec3 position) {
        if (position == null || subject == null) return;
        detachToMouse();
        var mc = Minecraft.getInstance();
        distance = Mth.clamp(position.distanceTo(mc.gameRenderer.getMainCamera().getPosition()), 0.22, 24.0);
        offset = position.subtract(center(mc.getFrameTime()));
    }
}
