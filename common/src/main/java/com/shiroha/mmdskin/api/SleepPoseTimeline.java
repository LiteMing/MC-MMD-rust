package com.shiroha.mmdskin.api;

/** Frame windows for the bundled sleep.vmd. The stable segments retain the original breathing keys. */
public final class SleepPoseTimeline {
    private static final int LOOP_FRAMES = 1960;
    private static final int[] TURN_STARTS = {360, 710, 1100, 1570};
    private static final int TURN_FRAMES = 30;
    private static final int RETURN_FRAMES = 8;

    private SleepPoseTimeline() {}

    public static float frame(long start, long now, float partialTick) {
        return loopingFrame(start, now, partialTick, LOOP_FRAMES);
    }

    public static float loopingFrame(long start, long now, float partialTick, float duration) {
        return duration > 0 ? (float) (Math.max(0, now - start + (double) partialTick) * 1.5 % duration) : 0;
    }

    public static boolean turning(float frame) {
        for (int start : TURN_STARTS) {
            if (frame >= start && frame < start + TURN_FRAMES) return true;
        }
        return false;
    }

    public static float armWeight(float frame) {
        for (int start : TURN_STARTS) {
            if (frame >= start - RETURN_FRAMES && frame < start + TURN_FRAMES) {
                float progress = Math.max(0, (start - frame) / RETURN_FRAMES);
                return progress * progress * (3 - 2 * progress);
            }
        }
        return 1;
    }
}
