package com.shiroha.mmdskin.render.shader;

import java.util.UUID;
import org.lwjgl.opengl.GL33C;

/** Raw GL 3.3 sampler binding for the shared surface canvas. */
public final class SurfaceCanvasBindings {
    public static final int TOON_TEXTURE_UNIT = 11;
    private SurfaceCanvasBindings() {}

    public static void bind(UUID entity, String model, int samplerLocation, int flagsLocation) {
        bind(entity, model, "*", TOON_TEXTURE_UNIT, samplerLocation, flagsLocation);
    }

    public static void bind(UUID entity, String model, int unit, int samplerLocation, int flagsLocation) {
        bind(entity, model, "*", unit, samplerLocation, flagsLocation);
    }

    public static void bind(UUID entity, String model, String materialName, int samplerLocation, int flagsLocation) {
        bind(entity, model, materialName, TOON_TEXTURE_UNIT, samplerLocation, flagsLocation);
    }

    public static void bind(UUID entity, String model, String materialName, int unit, int samplerLocation, int flagsLocation) {
        bind(entity, model, materialName, unit, samplerLocation, flagsLocation, null);
    }

    public static void bind(UUID entity, String model, String materialName, int samplerLocation, int flagsLocation,
                            SurfaceCanvasUniforms decals) {
        bind(entity, model, materialName, TOON_TEXTURE_UNIT, samplerLocation, flagsLocation, decals);
    }

    /** Binds the material's canvas and, when the program declares them, uploads its wound and bandage decals. */
    public static void bind(UUID entity, String model, String materialName, int unit, int samplerLocation, int flagsLocation,
                            SurfaceCanvasUniforms decals) {
        int active = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        SurfaceCanvasClient.bind(entity, model, materialName, unit);
        if (GL33C.glGetInteger(GL33C.GL_CURRENT_PROGRAM) != 0) {
            if (samplerLocation >= 0) GL33C.glUniform1i(samplerLocation, unit);
            int flags = SurfaceCanvasClient.shaderFlags(entity, model, materialName);
            // Channel looks and decals are per-program uniforms; a caller without an instance uses a cached one.
            if (decals == null && flags != 0) decals = SurfaceCanvasUniforms.current();
            if (decals != null) decals.ensureLooks();
            // A program bound without its decal uniforms would draw the previous material's decals: skip them.
            if (decals == null || !decals.present()) flags &= ~4;
            if (flagsLocation >= 0) GL33C.glUniform1i(flagsLocation, flags);
            if (decals != null) decals.upload((flags & 4) != 0 ? SurfaceCanvasClient.decals(entity, model, materialName) : null,
                    entity + "\u0000" + model + "\u0000" + materialName);
        }
        GL33C.glActiveTexture(active);
    }

    /** Restores the canvas unit and every unit the decal grid bound for this draw. */
    public static void restore() { SurfaceCanvasClient.restoreBinding(TOON_TEXTURE_UNIT); SurfaceDecalGrid.restore(); }
    public static void restore(int unit) { SurfaceCanvasClient.restoreBinding(unit); SurfaceDecalGrid.restore(); }
}
