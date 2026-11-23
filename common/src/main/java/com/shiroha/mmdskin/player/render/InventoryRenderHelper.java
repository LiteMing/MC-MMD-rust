package com.shiroha.mmdskin.player.render;

/** Render-thread scope for the vanilla GUI entity draw. */
public final class InventoryRenderHelper {
    private static int previewDepth;

    private InventoryRenderHelper() {}

    public static boolean isRenderingPreview() {
        return previewDepth != 0;
    }

    public static void renderPreview(Runnable render) {
        previewDepth++;
        try {
            render.run();
        } finally {
            previewDepth--;
        }
    }
}
