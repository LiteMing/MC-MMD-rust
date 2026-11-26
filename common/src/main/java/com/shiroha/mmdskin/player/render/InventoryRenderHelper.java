package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.bridge.runtime.NativeAnimationBridgeHolder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.ModelConfigData.HandMount;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.model.runtime.ModelSubjectKind;
import org.joml.Matrix4f;

/** Render-thread scope for the vanilla GUI entity draw. */
public final class InventoryRenderHelper {
    private static int previewDepth;
    private static String previewAction;
    private static float frameFraction;
    private static float lastFrame;
    private static HandMountPreview handMountPreview;

    private record HandMountPreview(String model, boolean left, HandMount mount) {}

    private InventoryRenderHelper() {}

    public static boolean isRenderingPreview() {
        return previewDepth != 0;
    }

    public static Matrix4f modelView(Matrix4f pose) {
        return isRenderingPreview() ? new Matrix4f(RenderSystem.getModelViewMatrix()).mul(pose) : pose;
    }

    public static float renderAction(String action, float fraction, Runnable render) {
        previewAction = action;
        frameFraction = fraction;
        lastFrame = 0;
        try {
            render.run();
            return lastFrame;
        } finally {
            previewAction = null;
        }
    }

    static boolean applyAction(ManagedModel model) {
        if (previewAction == null) return false;
        long handle = model.animationLibrary().animation(previewAction);
        if (handle == 0) return false;
        var instance = model.modelInstance();
        var animationBridge = NativeAnimationBridgeHolder.get();
        lastFrame = animationBridge.getAnimationMaxFrame(handle);
        if (!previewAction.equals(model.entityState().layerAnimationKeys[0])) {
            instance.changeAnim(handle, 0);
            instance.setLayerLoop(0, false);
            NativeFunc.GetInst().SetLayerSpeed(instance.modelHandle(), 0, 0.0f);
            model.entityState().layerAnimationKeys[0] = previewAction;
        }
        animationBridge.seekLayer(instance.modelHandle(), 0, lastFrame * frameFraction);
        return true;
    }

    static ModelRequestKey requestKey(String playerKey, String model) {
        String preview = previewAction == null ? "inventory/" : "action-preview/";
        return new ModelRequestKey(ModelSubjectKind.OTHER, preview + playerKey, model);
    }

    public static void renderPreview(Runnable render) {
        previewDepth++;
        try {
            render.run();
        } finally {
            previewDepth--;
        }
    }

    static HandMount resolveHandMount(String model, boolean left, HandMount saved) {
        var preview = handMountPreview;
        return isRenderingPreview() && preview != null && preview.left() == left && preview.model().equals(model)
                ? preview.mount() : saved;
    }

    public static void renderHandMount(String model, boolean left, HandMount mount, Runnable render) {
        var previous = handMountPreview;
        handMountPreview = new HandMountPreview(model, left, mount);
        try {
            render.run();
        } finally {
            handMountPreview = previous;
        }
    }
}
