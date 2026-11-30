package com.shiroha.mmdskin.render.shader;

import com.mojang.blaze3d.pipeline.RenderTarget;

import static org.lwjgl.opengl.GL33C.*;

/** Collects visible glowing fragments in the regular depth-tested draw, then spreads their color. */
public final class ToonGlowBloom {
    private static int mask, resolved, resolveFbo, program, vao;
    private static int width, height, samples, source;
    private static boolean shaderFailed;
    private static final int[] OUTPUTS = {GL_COLOR_ATTACHMENT0, GL_NONE, GL_NONE, GL_COLOR_ATTACHMENT1};
    private static final float[] BLACK = {0, 0, 0, 0};
    private static final String VERTEX = """
            #version 330 core
            out vec2 uv;
            void main() {
                uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
            }
            """;
    private static final String FRAGMENT = """
            #version 330 core
            in vec2 uv;
            uniform sampler2D GlowMask;
            out vec4 color;
            vec3 blur(float lod) {
                vec2 radius = exp2(lod) / vec2(textureSize(GlowMask, 0));
                vec3 sum = vec3(0.0);
                for (int y = -1; y <= 1; ++y)
                    for (int x = -1; x <= 1; ++x) {
                        float weight = float((2 - abs(x)) * (2 - abs(y))) / 16.0;
                        sum += weight * textureLod(GlowMask, uv + vec2(x, y) * radius, lod).rgb;
                    }
                return sum;
            }
            void main() {
                float lod = clamp(log2(float(textureSize(GlowMask, 0).y) / 100.0), 1.0, 5.0);
                float inside = textureLod(GlowMask, uv, 0.0).a;
                color = vec4((0.60 * blur(lod) + 0.48 * blur(lod + 1.45)) * (1.0 - 0.97 * inside), 0.0);
            }
            """;

    private ToonGlowBloom() {}

    public static boolean begin(RenderTarget main, boolean msaa) {
        source = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        if (source == 0 || (!msaa && source != main.frameBufferId) || shaderFailed
                || glGetInteger(GL_DRAW_BUFFER0) != GL_COLOR_ATTACHMENT0
                || glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT1,
                    GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL_NONE) return false;
        int drawBuffers = glGetInteger(GL_MAX_DRAW_BUFFERS);
        for (int i = 1; i < drawBuffers; i++) {
            if (glGetInteger(GL_DRAW_BUFFER0 + i) != GL_NONE) return false;
        }
        if (program == 0) {
            program = ShaderCompiler.compileRenderProgram(VERTEX, FRAGMENT, "Toon glow bloom");
            shaderFailed = program == 0;
            if (shaderFailed) return false;
            vao = glGenVertexArrays();
        }
        int count = glGetInteger(GL_SAMPLES);
        if (main.width != width || main.height != height || samples != count || mask == 0) {
            if (!resize(main.width, main.height, count)) return false;
        }
        glFramebufferRenderbuffer(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT1, GL_RENDERBUFFER, mask);
        if (glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
            glFramebufferRenderbuffer(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT1, GL_RENDERBUFFER, 0);
            return false;
        }
        glDrawBuffers(OUTPUTS);
        boolean scissor = glIsEnabled(GL_SCISSOR_TEST);
        if (scissor) glDisable(GL_SCISSOR_TEST);
        glClearBufferfv(GL_COLOR, 3, BLACK);
        if (scissor) glEnable(GL_SCISSOR_TEST);
        return true;
    }

    private static boolean resize(int w, int h, int count) {
        int previousTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
        int previousBuffer = glGetInteger(GL_RENDERBUFFER_BINDING);
        if (mask == 0) {
            mask = glGenRenderbuffers();
            resolved = glGenTextures();
            resolveFbo = glGenFramebuffers();
        }
        try {
            glBindRenderbuffer(GL_RENDERBUFFER, mask);
            glRenderbufferStorageMultisample(GL_RENDERBUFFER, count, GL_RGBA8, w, h);
            glBindTexture(GL_TEXTURE_2D, resolved);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL,
                    Math.min(8, 31 - Integer.numberOfLeadingZeros(Math.max(w, h))));
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, resolveFbo);
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, resolved, 0);
            if (glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) return false;
            width = w;
            height = h;
            samples = count;
            return true;
        } finally {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, source);
            glBindRenderbuffer(GL_RENDERBUFFER, previousBuffer);
            glBindTexture(GL_TEXTURE_2D, previousTexture);
        }
    }

    public static void finishMask(boolean drawn) {
        int read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, source);
        int oldReadBuffer = glGetInteger(GL_READ_BUFFER);
        try {
            if (drawn) {
                glReadBuffer(GL_COLOR_ATTACHMENT1);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, resolveFbo);
                glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL_COLOR_BUFFER_BIT, GL_NEAREST);
            }
        } finally {
            glReadBuffer(oldReadBuffer);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, read);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, source);
            glDrawBuffer(GL_COLOR_ATTACHMENT0);
            glFramebufferRenderbuffer(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT1, GL_RENDERBUFFER, 0);
        }
    }

    public static void composite() {
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE0);
        int texture = glGetInteger(GL_TEXTURE_BINDING_2D), sampler = glGetInteger(GL_SAMPLER_BINDING);
        int previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING), previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
        boolean depth = glIsEnabled(GL_DEPTH_TEST), cull = glIsEnabled(GL_CULL_FACE), blend = glIsEnabled(GL_BLEND);
        int srcRgb = glGetInteger(GL_BLEND_SRC_RGB), dstRgb = glGetInteger(GL_BLEND_DST_RGB);
        int srcA = glGetInteger(GL_BLEND_SRC_ALPHA), dstA = glGetInteger(GL_BLEND_DST_ALPHA);
        int rgbEq = glGetInteger(GL_BLEND_EQUATION_RGB), alphaEq = glGetInteger(GL_BLEND_EQUATION_ALPHA);
        try {
            glBindTexture(GL_TEXTURE_2D, resolved);
            glBindSampler(0, 0);
            glGenerateMipmap(GL_TEXTURE_2D);
            glUseProgram(program);
            glBindVertexArray(vao);
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_CULL_FACE);
            glEnable(GL_BLEND);
            glBlendEquation(GL_FUNC_ADD);
            glBlendFuncSeparate(GL_ONE, GL_ONE, GL_ZERO, GL_ONE);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        } finally {
            glBlendFuncSeparate(srcRgb, dstRgb, srcA, dstA);
            glBlendEquationSeparate(rgbEq, alphaEq);
            if (!blend) glDisable(GL_BLEND);
            if (cull) glEnable(GL_CULL_FACE);
            if (depth) glEnable(GL_DEPTH_TEST);
            glBindVertexArray(previousVao);
            glUseProgram(previousProgram);
            glBindSampler(0, sampler);
            glBindTexture(GL_TEXTURE_2D, texture);
            glActiveTexture(active);
        }
    }

    public static void clear() {
        glDeleteTextures(resolved);
        glDeleteRenderbuffers(mask);
        glDeleteFramebuffers(resolveFbo);
        glDeleteVertexArrays(vao);
        if (program != 0) glDeleteProgram(program);
        resolved = mask = resolveFbo = vao = program = 0;
        shaderFailed = false;
    }
}
