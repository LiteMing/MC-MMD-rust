package com.shiroha.mmdskin.render.shader;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import org.apache.logging.log4j.LogManager;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;

import static org.lwjgl.opengl.GL33C.*;

/** Rasterizes the surface and its outline against the same multisampled depth buffer. */
public final class ToonMultisampleTarget {
    private static final ToonMultisampleTarget INSTANCE = new ToonMultisampleTarget();
    private static final int COPY_MASK = GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT;

    private int sourceColor;
    private int sourceDepth;
    private int width;
    private int height;
    private int framebuffer;
    private int colorBuffer;
    private int depthBuffer;
    private int previousReadFramebuffer;
    private boolean previousMultisample;
    private int left;
    private int bottom;
    private int right;
    private int top;
    private final Matrix4f modelView = new Matrix4f();
    private final Matrix4f projection = new Matrix4f();
    private final Vector3f minView = new Vector3f();
    private final Vector3f maxView = new Vector3f();
    private final Vector4f clip = new Vector4f();

    private ToonMultisampleTarget() {}

    public static boolean begin(RenderTarget source, boolean outlines, BaseModelInstance model,
                                int gpuBones, int gpuMorphs, ModelMaterial[] materials,
                                FloatBuffer modelView, FloatBuffer projection) {
        if (!ConfigManager.isToonModelAntialiasingEnabled()) {
            if (INSTANCE.framebuffer != 0) {
                INSTANCE.release();
                INSTANCE.sourceColor = 0;
            }
            return false;
        }
        if (!source.useDepth || source.frameBufferId <= 0
                || glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) != source.frameBufferId
                || glGetInteger(GL_DRAW_BUFFER0) != GL_COLOR_ATTACHMENT0
                || glGetInteger(GL_DRAW_BUFFER1) != GL_NONE) {
            return false;
        }
        float padding = outlines ? ToonRenderHelper.outlineBoundsPadding(materials) : 0f;
        if (!Float.isFinite(padding) || padding < 0f) return false;
        float[] bounds = model.renderBounds(gpuBones, gpuMorphs);
        if (bounds == null || !INSTANCE.projectRegion(bounds, padding, modelView, projection, source.width, source.height)) {
            return false;
        }
        return INSTANCE.begin(source.frameBufferId, source.getColorTextureId(), source.getDepthTextureId(),
                source.width, source.height);
    }

    private boolean projectRegion(float[] bounds, float padding, FloatBuffer view, FloatBuffer proj,
                                  int targetWidth, int targetHeight) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var viewport = stack.mallocInt(4);
            glGetIntegerv(GL_VIEWPORT, viewport);
            return projectRegion(bounds, padding, view, proj, targetWidth, targetHeight,
                    viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
        }
    }

    private boolean projectRegion(float[] bounds, float padding, FloatBuffer view, FloatBuffer proj,
                                  int targetWidth, int targetHeight, int x, int y, int w, int h) {
        modelView.set(0, view).transformAab(bounds[0], bounds[1], bounds[2], bounds[3], bounds[4], bounds[5], minView, maxView);
        minView.sub(padding, padding, padding);
        maxView.add(padding, padding, padding);
        projection.set(0, proj);

        float minX = 1f, minY = 1f, maxX = -1f, maxY = -1f;
        boolean crossesEyePlane = false;
        int frontCorners = 0;
        for (int corner = 0; corner < 8; corner++) {
            clip.set((corner & 1) == 0 ? minView.x : maxView.x,
                    (corner & 2) == 0 ? minView.y : maxView.y,
                    (corner & 4) == 0 ? minView.z : maxView.z, 1f).mul(projection);
            if (!clip.isFinite()) return false;
            if (clip.w <= 0.00001f) {
                crossesEyePlane = true;
                continue;
            }
            frontCorners++;
            float px = clip.x / clip.w;
            float py = clip.y / clip.w;
            minX = Math.min(minX, px);
            minY = Math.min(minY, py);
            maxX = Math.max(maxX, px);
            maxY = Math.max(maxY, py);
        }
        if (frontCorners == 0) return false;
        if (crossesEyePlane) {
            // The projection is unbounded at w=0. Restrict the resolve to the viewport.
            minX = minY = -1;
            maxX = maxY = 1;
        }
        // Include a two-pixel guard for rasterizer subpixel precision and MSAA sample positions.
        left = Math.max(Math.max(0, x), (int) Math.floor(x + (minX * 0.5f + 0.5f) * w - 2f));
        bottom = Math.max(Math.max(0, y), (int) Math.floor(y + (minY * 0.5f + 0.5f) * h - 2f));
        right = Math.min(Math.min(targetWidth, x + w), (int) Math.ceil(x + (maxX * 0.5f + 0.5f) * w + 2f));
        top = Math.min(Math.min(targetHeight, y + h), (int) Math.ceil(y + (maxY * 0.5f + 0.5f) * h + 2f));
        return left < right && bottom < top;
    }

    private boolean begin(int source, int color, int depth, int newWidth, int newHeight) {
        previousReadFramebuffer = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        if (sourceColor != color || sourceDepth != depth || width != newWidth || height != newHeight) {
            rebuild(source, color, depth, newWidth, newHeight);
        }
        if (framebuffer == 0) return false;

        glBindFramebuffer(GL_READ_FRAMEBUFFER, source);
        if (glGetInteger(GL_READ_BUFFER) != GL_COLOR_ATTACHMENT0) {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, previousReadFramebuffer);
            return false;
        }
        previousMultisample = glIsEnabled(GL_MULTISAMPLE);
        if (!previousMultisample) glEnable(GL_MULTISAMPLE);
        copy(source, framebuffer);
        return true;
    }

    public static void end(RenderTarget source, boolean resolve) {
        INSTANCE.end(source.frameBufferId, resolve);
    }

    private void end(int source, boolean resolve) {
        try {
            if (resolve) copy(framebuffer, source);
        } finally {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, previousReadFramebuffer);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, source);
            if (!previousMultisample) glDisable(GL_MULTISAMPLE);
        }
    }

    private void rebuild(int source, int color, int depth, int newWidth, int newHeight) {
        release();
        sourceColor = color;
        sourceDepth = depth;
        width = newWidth;
        height = newHeight;

        // Match the main target exactly. Depth blits require identical depth formats.
        int depthFormat = depthFormat();
        int samples = Math.min(4, glGetInteger(GL_MAX_SAMPLES));
        if (samples < 2 || glGetInteger(GL_SAMPLE_BUFFERS) != 0 || depthFormat == 0
                || attachmentProperty(GL_STENCIL_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL_NONE
                || !hasRgba8Color()) {
            return;
        }

        int previousRenderbuffer = glGetInteger(GL_RENDERBUFFER_BINDING);
        try {
            framebuffer = glGenFramebuffers();
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
            colorBuffer = createBuffer(samples, GL_RGBA8, GL_COLOR_ATTACHMENT0);
            depthBuffer = createBuffer(samples, depthFormat, GL_DEPTH_ATTACHMENT);
            if (glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                LogManager.getLogger().warn("MMDskin could not create the multisampled Toon framebuffer");
                release();
            } else {
                LogManager.getLogger().info("Created {}x multisampled Toon target at {}x{}", samples, width, height);
            }
        } finally {
            glBindRenderbuffer(GL_RENDERBUFFER, previousRenderbuffer);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, source);
        }
    }

    private int createBuffer(int samples, int format, int attachment) {
        int buffer = glGenRenderbuffers();
        glBindRenderbuffer(GL_RENDERBUFFER, buffer);
        glRenderbufferStorageMultisample(GL_RENDERBUFFER, samples, format, width, height);
        glFramebufferRenderbuffer(GL_DRAW_FRAMEBUFFER, attachment, GL_RENDERBUFFER, buffer);
        return buffer;
    }

    private static int depthFormat() {
        if (attachmentProperty(GL_DEPTH_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) == GL_NONE) return 0;
        int type = attachmentProperty(GL_DEPTH_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_COMPONENT_TYPE);
        int depth = attachmentProperty(GL_DEPTH_ATTACHMENT, GL_FRAMEBUFFER_ATTACHMENT_DEPTH_SIZE);
        return switch (depth) {
            case 16 -> GL_DEPTH_COMPONENT16;
            case 24 -> GL_DEPTH_COMPONENT24;
            case 32 -> type == GL_FLOAT ? GL_DEPTH_COMPONENT32F : GL_DEPTH_COMPONENT32;
            default -> 0;
        };
    }

    private static boolean hasRgba8Color() {
        return attachmentProperty(GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL_NONE
                && attachmentProperty(GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_COMPONENT_TYPE)
                    == GL_UNSIGNED_NORMALIZED
                && attachmentProperty(GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_COLOR_ENCODING) == GL_LINEAR
                && attachmentProperty(GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_RED_SIZE) == 8
                && attachmentProperty(GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_GREEN_SIZE) == 8
                && attachmentProperty(GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_BLUE_SIZE) == 8
                && attachmentProperty(GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_ALPHA_SIZE) == 8;
    }

    private static int attachmentProperty(int attachment, int property) {
        return glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, attachment, property);
    }

    private void copy(int from, int to) {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, from);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, to);
        glBlitFramebuffer(left, bottom, right, top, left, bottom, right, top, COPY_MASK, GL_NEAREST);
    }

    private void release() {
        glDeleteFramebuffers(framebuffer);
        glDeleteRenderbuffers(colorBuffer);
        glDeleteRenderbuffers(depthBuffer);
        framebuffer = colorBuffer = depthBuffer = 0;
    }
}
