package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper.AlphaResolver;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.ui.selector.BodyInteractionScreen;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/** Collects the centers of rendered meshes for the requesting screen. */
public final class MorphCenterOverlay {
    public record Marker(long model, int morph, int x, int y, float depth) {}

    private static Screen owner;
    private static long requestedModel;
    private static final List<Marker> markers = new ArrayList<>();

    private MorphCenterOverlay() {}

    public static List<Marker> nextFrame(Screen screen, boolean enabled, long model) {
        List<Marker> rendered = enabled && screen == owner && model == requestedModel ? List.copyOf(markers) : List.of();
        markers.clear();
        owner = enabled ? screen : null;
        requestedModel = model;
        return rendered;
    }

    public static void cancel(Screen screen) {
        if (owner == screen) {
            owner = null;
            markers.clear();
        }
    }

    public static void capture(long model, RenderScene scene, boolean pmx, ByteBuffer meshes, int meshCount,
                               AlphaResolver alpha, FloatBuffer view, FloatBuffer projection) {
        if (!pmx || owner == null || owner != Minecraft.getInstance().screen
                || requestedModel != 0 && requestedModel != model || scene == null || !scene.isWorldScene() || scene.isFirstPerson()
                || IrisCompat.isRenderingShadows()) return;
        if (owner instanceof BodyInteractionScreen body && !body.canShowMorphCenters(model)) return;
        float[] rows = NativeFunc.GetInst().GetPosedMorphCenters(model);
        if (rows == null || rows.length == 0) return;
        var clip = new Matrix4f().set(0, projection).mul(new Matrix4f().set(0, view));
        var point = new Vector4f();
        for (int i = 0; i + 4 < rows.length; i += 5) {
            int mesh = (int) rows[i + 1];
            if (mesh < 0 || mesh >= meshCount) continue;
            int base = mesh * 20;
            if (meshes.get(base + 16) == 0 || alpha.resolve(meshes.getInt(base), meshes.getFloat(base + 12)) < 0.02f)
                continue;
            clip.transform(point.set(rows[i + 2], rows[i + 3], rows[i + 4], 1));
            Marker marker = project(model, (int) rows[i], point, owner.width, owner.height);
            if (marker != null) markers.add(marker);
        }
    }

    static Marker project(long model, int morph, Vector4f clip, int width, int height) {
        float w = clip.w;
        if (!clip.isFinite() || w <= 1e-6f || Math.abs(clip.x) >= w || Math.abs(clip.y) >= w || Math.abs(clip.z) > w)
            return null;
        int x = (int) ((1 + clip.x / w) * width / 2);
        int y = (int) ((1 - clip.y / w) * height / 2);
        return new Marker(model, morph, x, y, clip.z / w);
    }
}
