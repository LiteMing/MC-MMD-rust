package com.shiroha.mmdskin.texture.runtime;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.bridge.runtime.NativeTexturePort;
import org.lwjgl.opengl.EXTTextureFilterAnisotropic;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/** 文件职责：封装纹理从 native 解码到 GPU 上传的无状态操作。 */
final class TextureGpuLoader {

    private TextureGpuLoader() {
    }

    static TextureRepository.Texture loadToGpu(String filename, NativeTexturePort port) {
        long handle = port.loadTexture(filename);
        if (handle == 0) return null;

        int width = port.textureWidth(handle);
        int height = port.textureHeight(handle);
        long dataAddr = port.textureData(handle);
        boolean hasAlpha = port.textureHasAlpha(handle);
        int size = width * height * (hasAlpha ? 4 : 3);

        ByteBuffer buf = MemoryUtil.memAlloc(size);
        int texId = GL46C.glGenTextures();
        int previous = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
        try {
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, texId);
            port.copyTextureData(buf, dataAddr, size);
            buf.rewind();
            uploadPixels(width, height, hasAlpha, buf);
            configureTexture();
            return buildTexture(texId, width, height, hasAlpha, buf);
        } catch (RuntimeException | Error e) {
            deleteGlTexture(texId);
            throw e;
        } finally {
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, previous);
            MemoryUtil.memFree(buf);
            port.deleteTexture(handle);
        }
    }

    static TextureRepository.PredecodedTexture decode(String filename, NativeTexturePort port) {
        long handle = port.loadTexture(filename);
        if (handle == 0) return null;
        try {
            int width = port.textureWidth(handle);
            int height = port.textureHeight(handle);
            long dataAddr = port.textureData(handle);
            boolean hasAlpha = port.textureHasAlpha(handle);
            int size = width * height * (hasAlpha ? 4 : 3);
            ByteBuffer buf = MemoryUtil.memAlloc(size);
            port.copyTextureData(buf, dataAddr, size);
            buf.rewind();
            return new TextureRepository.PredecodedTexture(buf, width, height, hasAlpha);
        } finally {
            port.deleteTexture(handle);
        }
    }

    static TextureRepository.Texture uploadPredecoded(TextureRepository.PredecodedTexture pre) {
        int texId = GL46C.glGenTextures();
        int previous = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
        try {
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, texId);
            uploadPixels(pre.width, pre.height, pre.hasAlpha, pre.pixelData());
            configureTexture();
            return buildTexture(texId, pre.width, pre.height, pre.hasAlpha, pre.pixelData());
        } catch (RuntimeException | Error e) {
            deleteGlTexture(texId);
            throw e;
        } finally {
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, previous);
            pre.release();
        }
    }

    static void deleteGlTexture(TextureRepository.Texture tex) {
        if (tex != null) {
            deleteGlTexture(tex.tex);
            tex.tex = 0;
        }
    }

    static void deleteGlTexture(int texId) {
        if (texId <= 0) return;
        if (RenderSystem.isOnRenderThreadOrInit()) {
            GlStateManager._deleteTexture(texId);
        } else {
            RenderSystem.recordRenderCall(() -> GlStateManager._deleteTexture(texId));
        }
    }

    private static void uploadPixels(int w, int h, boolean hasAlpha, ByteBuffer buf) {
        int previous = GL46C.glGetInteger(GL46C.GL_UNPACK_ALIGNMENT);
        int rowLength = GL46C.glGetInteger(GL46C.GL_UNPACK_ROW_LENGTH);
        int skipRows = GL46C.glGetInteger(GL46C.GL_UNPACK_SKIP_ROWS);
        int skipPixels = GL46C.glGetInteger(GL46C.GL_UNPACK_SKIP_PIXELS);
        int unpackBuffer = GL46C.glGetInteger(GL46C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int format = hasAlpha ? GL46C.GL_RGBA : GL46C.GL_RGB;
        try {
            GL46C.glPixelStorei(GL46C.GL_UNPACK_ALIGNMENT, hasAlpha ? 4 : 1);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_ROW_LENGTH, 0);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_SKIP_ROWS, 0);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_SKIP_PIXELS, 0);
            if (unpackBuffer != 0) GL46C.glBindBuffer(GL46C.GL_PIXEL_UNPACK_BUFFER, 0);
            GL46C.glTexImage2D(GL46C.GL_TEXTURE_2D, 0, format, w, h, 0, format, GL46C.GL_UNSIGNED_BYTE, buf);
        } finally {
            if (unpackBuffer != 0) GL46C.glBindBuffer(GL46C.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_SKIP_PIXELS, skipPixels);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_SKIP_ROWS, skipRows);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_ROW_LENGTH, rowLength);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_ALIGNMENT, previous);
        }
    }

    private static void configureTexture() {
        GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MAX_LEVEL, 0);
        GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MIN_FILTER, GL46C.GL_LINEAR);
        GL46C.glTexParameteri(GL46C.GL_TEXTURE_2D, GL46C.GL_TEXTURE_MAG_FILTER, GL46C.GL_LINEAR);
    }

    static void enableDiffuseFiltering(TextureRepository.Texture texture) {
        int width = texture.width;
        int height = texture.height;
        if (Math.max(width, height) <= 1) return;

        int target = GL46C.GL_TEXTURE_2D;
        int previous = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
        try {
            GL46C.glBindTexture(target, texture.tex);
            int maxLevel = 31 - Integer.numberOfLeadingZeros(Math.max(width, height));
            GL46C.glTexParameteri(target, GL46C.GL_TEXTURE_MAX_LEVEL, maxLevel);
            GL46C.glGenerateMipmap(target);
            GL46C.glTexParameteri(target, GL46C.GL_TEXTURE_MIN_FILTER, GL46C.GL_LINEAR_MIPMAP_LINEAR);
            if (GL.getCapabilities().GL_EXT_texture_filter_anisotropic || GL.getCapabilities().OpenGL46) {
                float supported = GL46C.glGetFloat(EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT);
                GL46C.glTexParameterf(target, EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT,
                        Math.min(4.0f, supported));
            }
            texture.vramSize = mipChainSize(width, height, texture.hasAlpha ? 4 : 3, maxLevel);
        } finally {
            GL46C.glBindTexture(target, previous);
        }
    }

    static long mipChainSize(int width, int height, int channels, int maxLevel) {
        long texels = 0;
        for (int level = 0; level <= maxLevel; level++) {
            texels += (long) Math.max(1, width >> level) * Math.max(1, height >> level);
        }
        return texels * channels;
    }

    // Sample the already decoded pixels once. Transparent atlas padding carries no color weight.
    static int representativeRgb(ByteBuffer pixels, int width, int height, boolean alpha) {
        int cols = Math.min(width, 12), rows = Math.min(height, 12);
        int r = 0, g = 0, b = 0, weight = 0;
        for (int row = 0; row < rows; row++) {
            int y = (2 * row + 1) * height / (2 * rows);
            for (int col = 0; col < cols; col++) {
                int x = (2 * col + 1) * width / (2 * cols);
                int i = (y * width + x) * (alpha ? 4 : 3);
                int a = alpha ? pixels.get(i + 3) & 255 : 255;
                r += a * (pixels.get(i) & 255);
                g += a * (pixels.get(i + 1) & 255);
                b += a * (pixels.get(i + 2) & 255);
                weight += a;
            }
        }
        return weight == 0 ? 0xFFFFFF : (r / weight << 16) | (g / weight << 8) | (b / weight);
    }

    private static TextureRepository.Texture buildTexture(int texId, int w, int h, boolean hasAlpha, ByteBuffer pixels) {
        TextureRepository.Texture t = new TextureRepository.Texture();
        t.tex = texId;
        t.hasAlpha = hasAlpha;
        t.representativeRgb = representativeRgb(pixels, w, h, hasAlpha);
        t.width = w;
        t.height = h;
        t.vramSize = (long) w * h * (hasAlpha ? 4 : 3);
        return t;
    }
}
