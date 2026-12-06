package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.ui.EditorCameraOrbit;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.CameraType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/** Orbit state belongs to the open editor. Pan and focus are relative to its moving subject. */
public final class SkinEditorCamera {
    private final UUID subjectId;
    private Entity subject;
    private CameraType previousView;
    private Vec3 offset = Vec3.ZERO;
    private final EditorCameraOrbit orbit = new EditorCameraOrbit();
    private double distance;
    private boolean initialized;

    SkinEditorCamera(UUID subjectId) { this.subjectId = subjectId; }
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
            editor.orbit.setAngles(editor.subject.getViewYRot(partialTick) + 180, 4);
            double fov = Math.toRadians(mc.options.fov().get());
            editor.distance = Mth.clamp(editor.subject.getBbHeight() * 0.65 / Math.tan(fov / 2), 1.0, 12.0);
            editor.initialized = true;
        }
        return editor;
    }

    private Vec3 center(float tick) {
        return subject.getPosition(tick).add(0, subject.getBbHeight() * 0.53, 0);
    }

    public Vec3 position(float tick) {
        return center(tick).add(offset).subtract(Vec3.directionFromRotation(pitch(), yaw()).scale(distance));
    }

    public float yaw() { return orbit.yaw(); }
    public float pitch() { return orbit.pitch(); }

    void orbit(double dx, double dy) {
        orbit.drag(dx, dy);
    }

    void pan(double dx, double dy, int height) {
        var mc = Minecraft.getInstance();
        var camera = mc.gameRenderer.getMainCamera();
        double scale = 2 * distance * Math.tan(Math.toRadians(mc.options.fov().get()) / 2) / Math.max(height, 1);
        offset = offset.add(new Vec3(camera.getLeftVector()).scale(dx * scale))
                .add(new Vec3(camera.getUpVector()).scale(dy * scale));
    }

    void zoom(double wheel) {
        distance = EditorCameraOrbit.zoomDistance(distance, wheel, 0.12, 24.0);
    }

    void focus(Vec3 position) {
        if (position == null || subject == null) return;
        var mc = Minecraft.getInstance();
        distance = Mth.clamp(position.distanceTo(mc.gameRenderer.getMainCamera().getPosition()), 0.12, 24.0);
        offset = position.subtract(center(mc.getFrameTime()));
    }
}
