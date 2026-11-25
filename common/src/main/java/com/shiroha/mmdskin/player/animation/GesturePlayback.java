package com.shiroha.mmdskin.player.animation;

import com.shiroha.mmdskin.NativeFunc;
import net.minecraft.util.Mth;
import com.shiroha.mmdskin.model.runtime.ManagedModel;

/** Optional playback settings carried by the existing action relay. */
public record GesturePlayback(String animation, boolean upperBody, boolean loop, int start, int end, int fadeMillis) {
    private static final String PREFIX = "#gesture:";

    public String encode() {
        return PREFIX + (upperBody ? 1 : 0) + ":" + (loop ? 1 : 0) + ":"
                + start + ":" + end + ":" + fadeMillis + ":" + animation;
    }

    public static boolean isEncoded(String id) {
        return id != null && id.startsWith(PREFIX);
    }

    public static GesturePlayback decode(String id) {
        if (!isEncoded(id) || id.length() > 256) return null;
        String[] parts = id.substring(PREFIX.length()).split(":", 6);
        if (parts.length != 6 || parts[5].isBlank() || parts[5].contains("..")
                || parts[5].chars().anyMatch(ch -> Character.isISOControl(ch) || "/\\:*?\"<>|#".indexOf(ch) >= 0)) return null;
        try {
            int start = Integer.parseInt(parts[2]);
            int end = Integer.parseInt(parts[3]);
            int fade = Integer.parseInt(parts[4]);
            if (start < 0 || end < start || end > 1_000_000 || fade < 0 || fade > 2000) return null;
            return new GesturePlayback(parts[5], "1".equals(parts[0]), "1".equals(parts[1]), start, end, fade);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public boolean start(ManagedModel model) { return start(model, 0, 0); }

    public boolean start(ManagedModel model, long externalHandle, float elapsedFrames) {
        var data = model.entityState();
        var instance = model.modelInstance();
        var nativeFunc = NativeFunc.GetInst();
        long handle = externalHandle != 0 ? externalHandle : model.animationLibrary().animation(animation);
        if (handle == 0 || (upperBody && !AnimationStateManager.initializeMasks(model))) return false;
        int maxFrame = Math.round(nativeFunc.GetAnimMaxFrame(handle));
        if (start > maxFrame) return false;
        int last = Math.min(end, maxFrame);
        float span = last - start;
        if (elapsedFrames > 0 && (!loop && elapsedFrames >= span || span <= 0)) return true;
        int layer = upperBody ? 1 : 0;
        if (data.gesture != null) data.gesture.stop(model);
        if (!upperBody) {
            data.invalidateStateLayers();
            for (int i = 1; i < data.stateLayers.length; i++) instance.transitionAnim(0, i, fadeMillis / 1000f);
            instance.setLocomotion(-1, 1);
        } else {
            data.playCustomAnim = false;
            data.stateLayers[0] = null;
            for (int i = 2; i < data.stateLayers.length; i++) {
                instance.transitionAnim(0, i, fadeMillis / 1000f);
                data.stateLayers[i] = null;
                data.queuedSwings[i] = null;
            }
        }
        data.gesture = new GesturePlayback(animation, upperBody, loop && last > start, start, last, fadeMillis);
        data.playCustomAnim = !upperBody;
        instance.setLayerLoop(layer, data.gesture.loop);
        instance.transitionAnim(handle, layer, fadeMillis / 1000f);
        nativeFunc.SeekLayer(instance.modelHandle(), layer, start + (span > 0 ? elapsedFrames % span : 0));
        return true;
    }

    public void stop(ManagedModel model) {
        var data = model.entityState();
        data.gesture = null;
        data.playCustomAnim = false;
        if (upperBody) model.modelInstance().transitionAnim(0, 1, fadeMillis / 1000f);
        data.stateLayers[upperBody ? 1 : 0] = null;
    }

    boolean update(ManagedModel model) {
        int layer = upperBody ? 1 : 0;
        var instance = model.modelInstance();
        var nativeFunc = NativeFunc.GetInst();
        float frame = nativeFunc.GetLayerFrame(instance.modelHandle(), layer);
        if (frame >= start && frame < end && !instance.isLayerAnimationFinished(layer)) return true;
        if (loop && end > start) {
            nativeFunc.SeekLayer(instance.modelHandle(), layer, Mth.clamp(start + Math.max(0, frame - end), start, end - 0.001f));
            return true;
        }
        stop(model);
        return false;
    }
}
