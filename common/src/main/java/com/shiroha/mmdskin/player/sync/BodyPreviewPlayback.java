package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.api.BodyPreview.Frame;
import com.shiroha.mmdskin.api.BodyPreview.Grab;
import com.shiroha.mmdskin.api.BodyPreview.Pinch;
import com.shiroha.mmdskin.api.BodyPreview.Stroke;
import com.shiroha.mmdskin.api.BodyPreview.Weight;
import com.shiroha.mmdskin.ui.selector.TouchMacroManager;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** Owns only the native effect started for this particular remote gesture. */
final class BodyPreviewPlayback {
    private long handle;
    private Frame running;
    private String boneName;
    private int bone;
    private int slot;

    static Frame interpolate(Frame from, Frame to, float progress) {
        if (progress >= 1 || from.equals(to)) return to;
        float t = Math.max(0, progress);
        if (from instanceof Weight a && to instanceof Weight b) return new Weight(lerp(a.value(), b.value(), t));
        if (from instanceof Grab a && to instanceof Grab b) {
            return new Grab(b.bone(), lerp(a.delta(), b.delta(), t), b.hit(), b.local(), lerp(a.radius(), b.radius(), t));
        }
        if (from instanceof Pinch a && to instanceof Pinch b) {
            return new Pinch(b.bone(), b.center(), b.normal(), b.axis(), b.minSpan(), lerp(a.span(), b.span(), t),
                    lerp(a.squeeze(), b.squeeze(), t), lerp(a.twist(), b.twist(), t));
        }
        if (from instanceof Stroke a && to instanceof Stroke b && a.bone().equals(b.bone())) {
            return new Stroke(b.bone(), lerp(a.local(), b.local(), t), lerp(a.origin(), b.origin(), t),
                    b.direction(), lerp(a.radius(), b.radius(), t));
        }
        return to;
    }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    private static Point lerp(Point a, Point b, float t) {
        return new Point(lerp(a.x(), b.x(), t), lerp(a.y(), b.y(), t), lerp(a.z(), b.z(), t));
    }

    void apply(long model, Frame frame) {
        if (handle != model) {
            release();
            handle = model;
        }
        var api = NativeFunc.GetInst();
        if (frame instanceof Grab grab) {
            if (!resolve(grab.bone())) return;
            if (slot == 0) slot = TouchMacroManager.allocateGrabSlot();
            var d = grab.delta();
            var hit = grab.hit();
            var local = grab.local();
            api.SetBodyInteractionGrab(model, slot, bone, d.x(), d.y(), d.z(), hit.x(), hit.y(), hit.z(),
                    local.x(), local.y(), local.z(), grab.radius());
        } else if (frame instanceof Stroke stroke) {
            if (!resolve(stroke.bone())) {
                if (running != null) release();
                return;
            }
            var c = stroke.local();
            var o = stroke.origin();
            var d = stroke.direction();
            api.SetModelTouch(model, bone, new float[]{c.x(), c.y(), c.z()},
                    new float[]{o.x(), o.y(), o.z(), d.x(), d.y(), d.z()}, stroke.radius());
        } else if (frame instanceof Pinch pinch) {
            if (running == null && !beginPinch(api, pinch)) return;
            api.UpdateBodyPinch(model, pinch.squeeze(), pinch.twist(), pinch.span());
        }
        running = frame;
    }

    private boolean resolve(String name) {
        if (!name.equals(boneName)) {
            boneName = name;
            bone = TouchMacroManager.findBone(handle, name);
        }
        return bone >= 0;
    }

    private boolean beginPinch(NativeFunc api, Pinch pinch) {
        float[] values = new float[16];
        if (!resolve(pinch.bone()) || !api.GetBoneTransformByIndex(handle, bone, values)) return false;
        var pose = new Matrix4f().set(values);
        var center = pose.transformPosition(vector(pinch.center()));
        var normal = pose.transformDirection(vector(pinch.normal())).normalize();
        var axis = pose.transformDirection(vector(pinch.axis())).normalize();
        if (!center.isFinite() || !normal.isFinite() || !axis.isFinite()) return false;
        api.BeginBodyPinch(handle, bone, center.x, center.y, center.z, normal.x, normal.y, normal.z,
                axis.x, axis.y, axis.z, pinch.span(), pinch.minSpan());
        return true;
    }

    private static Vector3f vector(Point p) { return new Vector3f(p.x(), p.y(), p.z()); }

    void detach(long model) { if (handle == model) release(); }

    void release() {
        if (running instanceof Grab) NativeFunc.GetInst().ClearBodyInteractionGrab(handle, slot, true);
        if (running instanceof Pinch) NativeFunc.GetInst().EndBodyPinch(handle, true);
        if (running instanceof Stroke) NativeFunc.GetInst().SetModelTouch(handle, -1, new float[3], new float[6], 0);
        running = null;
        handle = 0;
        boneName = null;
    }
}
