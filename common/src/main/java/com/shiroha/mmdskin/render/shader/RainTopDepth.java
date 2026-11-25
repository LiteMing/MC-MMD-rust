package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.render.material.SubMeshDrawHelper;
import com.shiroha.mmdskin.util.AssetsUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.opengl.GL43C.*;
import static org.lwjgl.opengl.GL45C.GL_CLIP_DEPTH_MODE;
import static org.lwjgl.opengl.GL45C.GL_CLIP_ORIGIN;
import static org.lwjgl.opengl.GL45C.GL_LOWER_LEFT;
import static org.lwjgl.opengl.GL45C.GL_NEGATIVE_ONE_TO_ONE;
import static org.lwjgl.opengl.GL45C.glClipControl;

/** One render-thread depth target reused immediately before each model's rain dispatch. */
final class RainTopDepth {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final int SIZE = 256;
    private static final Matrix4f PROJECTION = new Matrix4f();
    private static final Vector3f ACROSS = new Vector3f();
    private static final Vector3f ALONG = new Vector3f();
    private static final Vector3f CENTER = new Vector3f();
    private static int program;
    private static int framebuffer;
    private static int depthTexture;
    private static int vao;
    private static int projectionUniform;
    private static int opacityUniform;
    private static int texturedUniform;
    private static boolean unavailable;
    private static float surfaceBias;
    private static float depthBias;
    private static float normalProbeDistance;

    private RainTopDepth() {}

    static boolean draw(Vector3f up, int positions, SurfaceRain.OccluderMesh mesh) {
        if (unavailable || positions == 0 || mesh.indices() == 0 || mesh.submeshes() == null
                || mesh.submeshCount() == 0 || !fit(up, mesh.bounds().get())) return false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int drawFramebuffer = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            int readFramebuffer = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
            var viewport = stack.mallocInt(4);
            glGetIntegerv(GL_VIEWPORT, viewport);
            int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
            int previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
            boolean depthTest = glIsEnabled(GL_DEPTH_TEST);
            boolean depthWrite = glGetBoolean(GL_DEPTH_WRITEMASK);
            int depthFunction = glGetInteger(GL_DEPTH_FUNC);
            var depthRange = stack.mallocDouble(2);
            glGetDoublei_v(GL_DEPTH_RANGE, 0, depthRange);
            boolean cull = glIsEnabled(GL_CULL_FACE);
            boolean scissor = glIsEnabledi(GL_SCISSOR_TEST, 0);
            boolean polygonOffset = glIsEnabled(GL_POLYGON_OFFSET_FILL);
            var colorMask = stack.malloc(4);
            glGetBooleani_v(GL_COLOR_WRITEMASK, 0, colorMask);
            var caps = GL.getCapabilities();
            boolean clipControl = caps.OpenGL45 || caps.GL_ARB_clip_control;
            int clipOrigin = clipControl ? glGetInteger(GL_CLIP_ORIGIN) : GL_LOWER_LEFT;
            int clipDepth = clipControl ? glGetInteger(GL_CLIP_DEPTH_MODE) : GL_NEGATIVE_ONE_TO_ONE;
            boolean changeClip = clipOrigin != GL_LOWER_LEFT || clipDepth != GL_NEGATIVE_ONE_TO_ONE;
            int activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
            glActiveTexture(GL_TEXTURE0);
            int previousTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
            int previousSampler = glGetInteger(GL_SAMPLER_BINDING);
            try {
                if (!ensureTarget()) return false;
                glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
                glViewport(0, 0, SIZE, SIZE);
                glDisablei(GL_SCISSOR_TEST, 0);
                glDisable(GL_CULL_FACE);
                glDisable(GL_POLYGON_OFFSET_FILL);
                if (changeClip) glClipControl(GL_LOWER_LEFT, GL_NEGATIVE_ONE_TO_ONE);
                glEnable(GL_DEPTH_TEST);
                glDepthRangeIndexed(0, 0, 1);
                glDepthFunc(GL_LESS);
                glDepthMask(true);
                glColorMaski(0, false, false, false, false);
                glClearBufferfv(GL_DEPTH, 0, stack.floats(1));

                glUseProgram(program);
                glUniformMatrix4fv(projectionUniform, false, PROJECTION.get(stack.mallocFloat(16)));
                glBindSampler(0, 0);
                glBindVertexArray(vao);
                glBindVertexBuffer(0, positions, 0, 3 * Float.BYTES);
                glBindVertexBuffer(1, mesh.uv(), 0, 2 * Float.BYTES);
                if (mesh.uv() != 0) glEnableVertexAttribArray(1);
                else glDisableVertexAttribArray(1);
                glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, mesh.indices());
                try {
                    SubMeshDrawHelper.drawRainOccluders(mesh.submeshes(), mesh.submeshCount(), mesh.indexBytes(),
                            mesh.indexType(), id -> mesh.uv() != 0 && mesh.materials()[id].hasAlpha
                                    ? mesh.materials()[id].tex : 0, mesh.alpha(), opacityUniform, texturedUniform);
                } finally {
                    // The shared VAO must not keep retired model buffers alive.
                    glBindVertexBuffer(0, 0, 0, 0);
                    glBindVertexBuffer(1, 0, 0, 0);
                    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
                }
                return true;
            } finally {
                glBindTexture(GL_TEXTURE_2D, previousTexture);
                glBindSampler(0, previousSampler);
                glActiveTexture(activeTexture);
                glBindVertexArray(previousVao);
                glUseProgram(previousProgram);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFramebuffer);
                glBindFramebuffer(GL_READ_FRAMEBUFFER, readFramebuffer);
                glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
                glColorMaski(0, colorMask.get(0) != 0, colorMask.get(1) != 0,
                        colorMask.get(2) != 0, colorMask.get(3) != 0);
                glDepthRangeIndexed(0, depthRange.get(0), depthRange.get(1));
                glDepthFunc(depthFunction);
                glDepthMask(depthWrite);
                if (!depthTest) glDisable(GL_DEPTH_TEST);
                if (cull) glEnable(GL_CULL_FACE);
                if (polygonOffset) glEnable(GL_POLYGON_OFFSET_FILL);
                if (scissor) glEnablei(GL_SCISSOR_TEST, 0);
                if (changeClip) glClipControl(clipOrigin, clipDepth);
            }
        }
    }

    private static boolean fit(Vector3f up, float[] bounds) {
        if (bounds == null || !up.isFinite() || up.lengthSquared() < 0.99f) return false;
        for (float bound : bounds) if (!Float.isFinite(bound)) return false;

        ACROSS.set(Math.abs(up.y) < 0.95f ? 0 : 1, Math.abs(up.y) < 0.95f ? 1 : 0, 0)
                .cross(up).normalize();
        ALONG.set(up).cross(ACROSS);
        float cx = (bounds[0] + bounds[3]) * 0.5f;
        float cy = (bounds[1] + bounds[4]) * 0.5f;
        float cz = (bounds[2] + bounds[5]) * 0.5f;
        CENTER.set(cx, cy, cz);
        float hx = (bounds[3] - bounds[0]) * 0.5f;
        float hy = (bounds[4] - bounds[1]) * 0.5f;
        float hz = (bounds[5] - bounds[2]) * 0.5f;
        if (hx < 0 || hy < 0 || hz < 0) return false;
        float width = paddedExtent(ACROSS, hx, hy, hz);
        float height = paddedExtent(ALONG, hx, hy, hz);
        float depth = paddedExtent(up, hx, hy, hz);

        // The highest point along Up has the smallest OpenGL depth.
        PROJECTION.set(
                ACROSS.x / width, ALONG.x / height, -up.x / depth, 0,
                ACROSS.y / width, ALONG.y / height, -up.y / depth, 0,
                ACROSS.z / width, ALONG.z / height, -up.z / depth, 0,
                -ACROSS.dot(cx, cy, cz) / width, -ALONG.dot(cx, cy, cz) / height,
                up.dot(cx, cy, cz) / depth, 1);
        surfaceBias = Math.max(0.002f, 0.35f * Math.min(width, height) * 2 / SIZE);
        depthBias = Math.max(0.00002f, surfaceBias * 0.25f / depth);
        normalProbeDistance = Math.max(0.025f, 0.04f * depth * 2.0f);
        return true;
    }

    private static float paddedExtent(Vector3f axis, float hx, float hy, float hz) {
        // Project the AABB half extents onto each axis of the rain view.
        return Math.max(0.05f, 1.05f * (Math.abs(axis.x) * hx + Math.abs(axis.y) * hy + Math.abs(axis.z) * hz));
    }

    static int texture() {
        return depthTexture;
    }

    static void uploadProjection(int matrixUniform, int biasUniform,
                                 int centerUniform, int normalProbeUniform) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            glUniformMatrix4fv(matrixUniform, false, PROJECTION.get(stack.mallocFloat(16)));
        }
        glUniform2f(biasUniform, surfaceBias, depthBias);
        glUniform3f(centerUniform, CENTER.x, CENTER.y, CENTER.z);
        glUniform1f(normalProbeUniform, normalProbeDistance);
    }

    private static boolean ensureTarget() {
        if (program != 0) return true;
        program = ShaderCompiler.compileRenderProgram(AssetsUtil.getAssetsAsString("shader/rain_top_depth.vert.glsl"),
                AssetsUtil.getAssetsAsString("shader/rain_top_depth.frag.glsl"), "Surface rain top depth");
        if (program == 0) {
            unavailable = true;
            return false;
        }
        projectionUniform = glGetUniformLocation(program, "TopProjView");
        opacityUniform = glGetUniformLocation(program, "Opacity");
        texturedUniform = glGetUniformLocation(program, "HasAlphaTexture");

        depthTexture = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, depthTexture);
        glTexStorage2D(GL_TEXTURE_2D, 1, GL_DEPTH_COMPONENT24, SIZE, SIZE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        framebuffer = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, depthTexture, 0);
        glDrawBuffer(GL_NONE);
        glReadBuffer(GL_NONE);
        int status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
        if (status != GL_FRAMEBUFFER_COMPLETE) {
            LOGGER.warn("Surface rain top depth framebuffer is incomplete ({})", status);
            clear();
            unavailable = true;
            return false;
        }
        vao = glGenVertexArrays();
        glBindVertexArray(vao);
        glVertexAttribFormat(0, 3, GL_FLOAT, false, 0);
        glVertexAttribFormat(1, 2, GL_FLOAT, false, 0);
        glVertexAttribBinding(0, 0);
        glVertexAttribBinding(1, 1);
        glEnableVertexAttribArray(0);
        return true;
    }

    static void clear() {
        if (vao != 0) glDeleteVertexArrays(vao);
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
        if (depthTexture != 0) glDeleteTextures(depthTexture);
        if (program != 0) glDeleteProgram(program);
        vao = framebuffer = depthTexture = program = 0;
        unavailable = false;
    }
}
