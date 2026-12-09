package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceErosionApi;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import static org.lwjgl.opengl.GL33C.*;

/** Upload each model field once. Rendering mutates only per-material uniforms. */
public final class SurfaceErosionUniforms {
    static final int TEXTURE_UNIT = 15;
    private static final Map<SurfaceErosionApi.Field, Integer> TEXTURES = new IdentityHashMap<>();

    private final int program, enabled, sampler, grid, size, progress, active, phase, edge, dark, low, high;
    private int unit = -1, lastEnabled, savedTexture, savedSampler, boundTexture;
    private boolean saved;
    private SurfaceErosionApi.View lastView;

    SurfaceErosionUniforms(int program) {
        this.program = program;
        enabled = location("Enabled");
        sampler = location("Field");
        grid = location("Grid");
        size = location("Size");
        progress = location("Progress");
        active = location("Active");
        phase = location("Phase");
        edge = location("Edge");
        dark = location("Dark");
        low = location("Low");
        high = location("High");
    }

    private int location(String name) { return glGetUniformLocation(program, "mmdErosion" + name); }

    int samplerLocation() { return sampler; }

    void setUnit(int requested) {
        if (sampler < 0 || requested < 0) return;
        int previous = glGetInteger(GL_CURRENT_PROGRAM);
        if (previous != program) glUseProgram(program);
        glUniform1i(sampler, requested);
        if (previous != program) glUseProgram(previous);
        unit = requested;
    }

    void bind(Entity entity, String model, String material) {
        if (enabled < 0) return;
        var view = unit < 0 || entity == null ? null : SurfaceErosionApi.forDraw(entity, model, material);
        enable(view != null ? 1 : 0);
        if (view == null || lastView == view) return;
        lastView = view;
        var field = view.field();
        int previous = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0 + unit);
        if (!saved) {
            savedTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
            savedSampler = glGetInteger(GL_SAMPLER_BINDING);
            glBindSampler(unit, 0);
            saved = true;
        }
        int texture = TEXTURES.computeIfAbsent(field, SurfaceErosionUniforms::upload);
        if (texture != boundTexture) {
            glBindTexture(GL_TEXTURE_2D, texture);
            boundTexture = texture;
        }
        glActiveTexture(previous);
        var client = Minecraft.getInstance();
        double tick = entity.level().getGameTime() + client.getFrameTime();
        float elapsed = (float) Math.max(0, Math.min(120, tick - view.start()));
        glUniform4f(grid, field.x(), field.y(), field.z(), 1f / field.step());
        glUniform3i(size, field.width(), field.height(), field.depth());
        glUniform4f(progress, at(view,0,elapsed), at(view,1,elapsed), at(view,2,elapsed), at(view,3,elapsed));
        glUniform1i(active, view.active());
        glUniform1f(phase, (float)(tick % 720) / 20f);
        var style = view.edge();
        glUniform4f(edge, style.fringe(), style.width(), style.flow(), style.glow());
        rgb(dark, style.dark());
        rgb(low, style.low());
        rgb(high, style.high());
    }

    private static float at(SurfaceErosionApi.View view, int index, float elapsed) {
        return Math.min(1, view.progress()[index] + view.rates()[index] * elapsed);
    }

    private static int upload(SurfaceErosionApi.Field field) {
        int name = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, name);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        var data = org.lwjgl.system.MemoryUtil.memAlloc(field.arrival().length);
        try {
            data.put(field.arrival()).flip();
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, field.width(), field.height() * field.depth(),
                    0, GL_RGBA, GL_UNSIGNED_BYTE, data);
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(data);
        }
        return name;
    }

    private static void rgb(int location, int value) {
        glUniform3f(location, (value >> 16 & 255) / 255f, (value >> 8 & 255) / 255f, (value & 255) / 255f);
    }

    private void enable(int value) {
        if (lastEnabled == value || enabled < 0) return;
        glUniform1i(enabled, value);
        lastEnabled = value;
    }

    void end() {
        enable(0);
        lastView = null;
        if (!saved) return;
        int previous = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0 + unit);
        glBindTexture(GL_TEXTURE_2D, savedTexture);
        glBindSampler(unit, savedSampler);
        glActiveTexture(previous);
        saved = false;
        boundTexture = 0;
    }

    public static void clearTextures() {
        for (int texture : TEXTURES.values()) glDeleteTextures(texture);
        TEXTURES.clear();
    }
}
