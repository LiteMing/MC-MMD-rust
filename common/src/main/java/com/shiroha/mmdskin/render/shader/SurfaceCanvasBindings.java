package com.shiroha.mmdskin.render.shader;

import java.util.UUID;
import org.lwjgl.opengl.GL33C;

/** Raw GL 3.3 sampler binding for the shared six-layer surface canvas. */
public final class SurfaceCanvasBindings {
    public static final int TOON_TEXTURE_UNIT = 11;
    private SurfaceCanvasBindings() {}

    public static void bind(UUID entity, String model, int samplerLocation, int flagsLocation) {
        bind(entity, model, TOON_TEXTURE_UNIT, samplerLocation, flagsLocation);
    }

    public static void bind(UUID entity, String model, int unit, int samplerLocation, int flagsLocation) {
        int active = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        SurfaceCanvasClient.bind(entity, model, unit);
        GL33C.glUniform1i(samplerLocation, unit);
        GL33C.glUniform1i(flagsLocation, SurfaceCanvasClient.flags(entity, model));
        GL33C.glActiveTexture(active);
    }

    public static void restore() { SurfaceCanvasClient.restoreBinding(TOON_TEXTURE_UNIT); }
    public static void restore(int unit) { SurfaceCanvasClient.restoreBinding(unit); }
}
