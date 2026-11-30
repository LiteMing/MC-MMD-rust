package com.shiroha.mmdskin.render.shader;

import com.mojang.blaze3d.platform.NativeImage;
import com.shiroha.mmdskin.util.AssetsUtil;
import java.io.IOException;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;

/** Linear, periodic image data shared by the rain material evaluation. */
final class RainAtlas implements AutoCloseable {
    private static final int SIZE = 512;
    private final int trails;
    private final int normals;

    private RainAtlas(int trails, int normals) {
        this.trails = trails;
        this.normals = normals;
    }

    static RainAtlas load() throws IOException {
        int trails = upload("textures/rain_trails.png");
        try {
            return new RainAtlas(trails, upload("textures/rain_normal.png"));
        } catch (IOException | RuntimeException | Error failure) {
            GL46C.glDeleteTextures(trails);
            throw failure;
        }
    }

    private static int upload(String path) throws IOException {
        try (var stream = AssetsUtil.getAssetsAsStream(path)) {
            if (stream == null) throw new IOException("Missing " + path);
            try (var image = NativeImage.read(NativeImage.Format.RGBA, stream)) {
                if (image.getWidth() != SIZE || image.getHeight() != SIZE) {
                    throw new IOException("Invalid rain atlas dimensions for " + path);
                }
                var bytes = MemoryUtil.memAlloc(SIZE * SIZE * 4);
                try {
                    for (int y = 0; y < SIZE; y++) {
                        for (int x = 0; x < SIZE; x++) {
                            int rgba = image.getPixelRGBA(x, y);
                            bytes.put((byte) rgba).put((byte) (rgba >>> 8))
                                    .put((byte) (rgba >>> 16)).put((byte) (rgba >>> 24));
                        }
                    }
                    bytes.flip();
                    return uploadPixels(bytes);
                } finally {
                    MemoryUtil.memFree(bytes);
                }
            }
        }
    }

    private static int uploadPixels(java.nio.ByteBuffer bytes) throws IOException {
        int target = GL46C.GL_TEXTURE_2D;
        int previousTexture = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
        int previousBuffer = GL46C.glGetInteger(GL46C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int alignment = GL46C.glGetInteger(GL46C.GL_UNPACK_ALIGNMENT);
        int rowLength = GL46C.glGetInteger(GL46C.GL_UNPACK_ROW_LENGTH);
        int rows = GL46C.glGetInteger(GL46C.GL_UNPACK_SKIP_ROWS);
        int pixels = GL46C.glGetInteger(GL46C.GL_UNPACK_SKIP_PIXELS);
        int texture = GL46C.glGenTextures();
        if (texture == 0) throw new IOException("Could not allocate a rain atlas texture");
        boolean uploaded = false;
        try {
            GL46C.glBindTexture(target, texture);
            GL46C.glBindBuffer(GL46C.GL_PIXEL_UNPACK_BUFFER, 0);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_ALIGNMENT, 4);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_ROW_LENGTH, 0);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_SKIP_ROWS, 0);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_SKIP_PIXELS, 0);
            GL46C.glTexImage2D(target, 0, GL46C.GL_RGBA8, SIZE, SIZE, 0, GL46C.GL_RGBA, GL46C.GL_UNSIGNED_BYTE, bytes);
            GL46C.glTexParameteri(target, GL46C.GL_TEXTURE_WRAP_S, GL46C.GL_REPEAT);
            GL46C.glTexParameteri(target, GL46C.GL_TEXTURE_WRAP_T, GL46C.GL_REPEAT);
            GL46C.glTexParameteri(target, GL46C.GL_TEXTURE_MIN_FILTER, GL46C.GL_LINEAR_MIPMAP_LINEAR);
            GL46C.glTexParameteri(target, GL46C.GL_TEXTURE_MAG_FILTER, GL46C.GL_LINEAR);
            GL46C.glGenerateMipmap(target);
            if (GL46C.glGetTexLevelParameteri(target, 1, GL46C.GL_TEXTURE_WIDTH) != SIZE / 2) {
                throw new IOException("Could not upload rain atlas mipmaps");
            }
            uploaded = true;
            return texture;
        } finally {
            GL46C.glPixelStorei(GL46C.GL_UNPACK_ALIGNMENT, alignment);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_ROW_LENGTH, rowLength);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_SKIP_ROWS, rows);
            GL46C.glPixelStorei(GL46C.GL_UNPACK_SKIP_PIXELS, pixels);
            GL46C.glBindBuffer(GL46C.GL_PIXEL_UNPACK_BUFFER, previousBuffer);
            GL46C.glBindTexture(target, previousTexture);
            if (!uploaded) GL46C.glDeleteTextures(texture);
        }
    }

    void bind() {
        bind(5, 6);
    }

    void bind(int trailUnit, int normalUnit) {
        // The draw scope restores the raw bindings after sampling.
        GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + trailUnit);
        GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, trails);
        GL46C.glBindSampler(trailUnit, 0);
        GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + normalUnit);
        GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, normals);
        GL46C.glBindSampler(normalUnit, 0);
    }

    @Override
    public void close() {
        GL46C.glDeleteTextures(trails);
        GL46C.glDeleteTextures(normals);
    }
}
