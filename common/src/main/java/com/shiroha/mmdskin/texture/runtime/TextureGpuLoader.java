package com.shiroha.mmdskin.texture.runtime;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.bridge.runtime.NativeTexturePort;
import com.shiroha.mmdskin.config.ConfigManager;
import org.lwjgl.opengl.EXTTextureFilterAnisotropic;
import org.lwjgl.opengl.EXTTextureCompressionS3TC;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/** 文件职责：封装纹理从 native 解码到 GPU 上传的无状态操作。 */
final class TextureGpuLoader {
    /** Compression only pays for textures at least this large; toon ramps and small masks stay exact. */
    static final int COMPRESS_MIN_EDGE = 512;

    private TextureGpuLoader() {
    }

    static TextureRepository.Texture loadToGpu(String filename, NativeTexturePort port) {
        return loadToGpu(filename, port, false);
    }

    static TextureRepository.Texture loadToGpu(String filename, NativeTexturePort port, boolean compressible) {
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
            int[] dims = {width, height};
            buf = fitToLimit(buf, dims, hasAlpha ? 4 : 3, ConfigManager.getMaxTextureSize());
            int levels = upload(dims[0], dims[1], hasAlpha, buf, compressible);
            configureTexture();
            return buildTexture(texId, dims[0], dims[1], hasAlpha, buf, levels);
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
            // Shrink off the render thread, so uploads stay small.
            int[] dims = {width, height};
            buf = fitToLimit(buf, dims, hasAlpha ? 4 : 3, ConfigManager.getMaxTextureSize());
            return new TextureRepository.PredecodedTexture(buf, dims[0], dims[1], hasAlpha);
        } finally {
            port.deleteTexture(handle);
        }
    }

    static TextureRepository.Texture uploadPredecoded(TextureRepository.PredecodedTexture pre) {
        return uploadPredecoded(pre, false);
    }

    static TextureRepository.Texture uploadPredecoded(TextureRepository.PredecodedTexture pre, boolean compressible) {
        int texId = GL46C.glGenTextures();
        int previous = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
        try {
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, texId);
            int levels = upload(pre.width, pre.height, pre.hasAlpha, pre.pixelData(), compressible);
            configureTexture();
            return buildTexture(texId, pre.width, pre.height, pre.hasAlpha, pre.pixelData(), levels);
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

    /**
     * Halves the image with a 2x2 box filter until its longer edge is within {@code limit} (0 = no limit). Colour is
     * averaged by alpha, so transparent padding does not darken cut-out edges. Frees {@code src} when it shrinks.
     * UVs are normalized, so a smaller texture maps exactly as before.
     */
    static ByteBuffer fitToLimit(ByteBuffer src, int[] dims, int channels, int limit) {
        if (limit <= 0) return src;
        ByteBuffer current = src;
        while (Math.max(dims[0], dims[1]) > limit) {
            ByteBuffer next = halve(current, dims, channels);
            MemoryUtil.memFree(current);
            current = next;
        }
        return current;
    }

    /** One 2x2 box step; odd edges clamp the last row or column. Updates {@code dims}. Does not free {@code src}. */
    static ByteBuffer halve(ByteBuffer src, int[] dims, int channels) {
        int w = dims[0], h = dims[1], nw = Math.max(1, w >> 1), nh = Math.max(1, h >> 1);
        ByteBuffer out = MemoryUtil.memAlloc(nw * nh * channels);
        for (int y = 0; y < nh; y++) {
            int y0 = Math.min(h - 1, y * 2), y1 = Math.min(h - 1, y * 2 + 1);
            for (int x = 0; x < nw; x++) {
                int x0 = Math.min(w - 1, x * 2), x1 = Math.min(w - 1, x * 2 + 1);
                int a = (y0 * w + x0) * channels, b = (y0 * w + x1) * channels;
                int c = (y1 * w + x0) * channels, d = (y1 * w + x1) * channels;
                int o = (y * nw + x) * channels;
                if (channels == 4) {
                    int wa = src.get(a + 3) & 255, wb = src.get(b + 3) & 255, wc = src.get(c + 3) & 255, wd = src.get(d + 3) & 255;
                    int sum = wa + wb + wc + wd;
                    for (int k = 0; k < 3; k++) {
                        int v = sum == 0
                                ? ((src.get(a + k) & 255) + (src.get(b + k) & 255) + (src.get(c + k) & 255) + (src.get(d + k) & 255) + 2) / 4
                                : ((src.get(a + k) & 255) * wa + (src.get(b + k) & 255) * wb
                                    + (src.get(c + k) & 255) * wc + (src.get(d + k) & 255) * wd + sum / 2) / sum;
                        out.put(o + k, (byte) v);
                    }
                    out.put(o + 3, (byte) ((sum + 2) / 4));
                } else {
                    for (int k = 0; k < channels; k++) {
                        int v = ((src.get(a + k) & 255) + (src.get(b + k) & 255) + (src.get(c + k) & 255) + (src.get(d + k) & 255) + 2) / 4;
                        out.put(o + k, (byte) v);
                    }
                }
            }
        }
        dims[0] = nw; dims[1] = nh;
        return out;
    }

    /** Whether a texture of this size is stored compressed under the current config and driver. */
    static boolean compresses(int w, int h, boolean compressible) {
        return compressible && ConfigManager.isTextureCompressionEnabled() && Math.min(w, h) >= COMPRESS_MIN_EDGE
                && GL.getCapabilities().GL_EXT_texture_compression_s3tc;
    }

    /**
     * Uploads level 0. A compressed texture also uploads its whole mip chain from CPU box-downscales, because
     * glGenerateMipmap does not accept compressed formats. Returns the highest uploaded level (0 when uncompressed).
     */
    private static int upload(int w, int h, boolean hasAlpha, ByteBuffer buf, boolean compressible) {
        if (!compresses(w, h, compressible)) {
            uploadPixels(w, h, hasAlpha, buf, 0, 0);
            return 0;
        }
        int internal = hasAlpha ? EXTTextureCompressionS3TC.GL_COMPRESSED_RGBA_S3TC_DXT5_EXT
                : EXTTextureCompressionS3TC.GL_COMPRESSED_RGB_S3TC_DXT1_EXT;
        uploadPixels(w, h, hasAlpha, buf, 0, internal);
        int channels = hasAlpha ? 4 : 3, level = 0;
        int[] dims = {w, h};
        ByteBuffer current = buf;
        try {
            while (dims[0] > 1 || dims[1] > 1) {
                ByteBuffer next = halve(current, dims, channels);
                if (current != buf) MemoryUtil.memFree(current);
                current = next;
                uploadPixels(dims[0], dims[1], hasAlpha, current, ++level, internal);
            }
        } finally {
            if (current != buf) MemoryUtil.memFree(current);
        }
        return level;
    }

    private static void uploadPixels(int w, int h, boolean hasAlpha, ByteBuffer buf, int level, int internalFormat) {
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
            GL46C.glTexImage2D(GL46C.GL_TEXTURE_2D, level, internalFormat == 0 ? format : internalFormat, w, h, 0,
                    format, GL46C.GL_UNSIGNED_BYTE, buf);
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
            // A compressed texture arrived with its mip chain; glGenerateMipmap rejects compressed formats.
            if (texture.mipLevels == 0) GL46C.glGenerateMipmap(target);
            GL46C.glTexParameteri(target, GL46C.GL_TEXTURE_MIN_FILTER, GL46C.GL_LINEAR_MIPMAP_LINEAR);
            if (GL.getCapabilities().GL_EXT_texture_filter_anisotropic || GL.getCapabilities().OpenGL46) {
                float supported = GL46C.glGetFloat(EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT);
                GL46C.glTexParameterf(target, EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT,
                        Math.min(4.0f, supported));
            }
            if (texture.mipLevels == 0) texture.vramSize = mipChainSize(width, height, 4, maxLevel);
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

    private static TextureRepository.Texture buildTexture(int texId, int w, int h, boolean hasAlpha, ByteBuffer pixels, int levels) {
        TextureRepository.Texture t = new TextureRepository.Texture();
        t.tex = texId;
        t.hasAlpha = hasAlpha;
        t.representativeRgb = representativeRgb(pixels, w, h, hasAlpha);
        t.width = w;
        t.height = h;
        t.mipLevels = levels;
        // Drivers store RGB8 padded to four bytes. Compressed sizes come from the driver.
        t.vramSize = levels > 0 ? compressedSize(levels) : (long) w * h * 4;
        return t;
    }

    private static long compressedSize(int levels) {
        long total = 0;
        for (int level = 0; level <= levels; level++)
            total += GL46C.glGetTexLevelParameteri(GL46C.GL_TEXTURE_2D, level, GL46C.GL_TEXTURE_COMPRESSED_IMAGE_SIZE);
        return total;
    }
}
