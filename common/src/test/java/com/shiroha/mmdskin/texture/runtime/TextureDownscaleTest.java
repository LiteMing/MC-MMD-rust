package com.shiroha.mmdskin.texture.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.nio.ByteBuffer;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

class TextureDownscaleTest {
    private static ByteBuffer rgba(int w, int h, int r, int g, int b, int a) {
        ByteBuffer buf = MemoryUtil.memAlloc(w * h * 4);
        for (int i = 0; i < w * h; i++) buf.put((byte) r).put((byte) g).put((byte) b).put((byte) a);
        return buf.flip();
    }

    @Test void a3072TextureFitsWithinTheLimitKeepingItsAspect() {
        int[] dims = {3072, 1536};
        ByteBuffer out = TextureGpuLoader.fitToLimit(rgba(3072, 1536, 10, 20, 30, 255), dims, 4, 2048);
        try {
            assertEquals(1536, dims[0]);
            assertEquals(768, dims[1]);
            assertEquals(1536 * 768 * 4, out.capacity());
            assertEquals(20, out.get(1) & 255);
        } finally { MemoryUtil.memFree(out); }
    }

    @Test void withinTheLimitOrUnlimitedTheBufferIsUntouched() {
        ByteBuffer src = rgba(2048, 2048, 0, 0, 0, 255);
        try {
            int[] dims = {2048, 2048};
            assertSame(src, TextureGpuLoader.fitToLimit(src, dims, 4, 2048));
            assertSame(src, TextureGpuLoader.fitToLimit(src, dims, 4, 0));
            assertEquals(2048, dims[0]);
        } finally { MemoryUtil.memFree(src); }
    }

    /** Transparent padding must not darken the colour of an opaque neighbour (cut-out hair, lace). */
    @Test void colourIsAlphaWeighted() {
        ByteBuffer src = MemoryUtil.memAlloc(2 * 2 * 4);
        src.put(new byte[]{(byte) 200, (byte) 100, 50, (byte) 255, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}).flip();
        int[] dims = {2, 2};
        ByteBuffer out = TextureGpuLoader.halve(src, dims, 4);
        try {
            assertEquals(1, dims[0]);
            assertEquals(200, out.get(0) & 255);
            assertEquals(100, out.get(1) & 255);
            assertEquals(64, out.get(3) & 255);
        } finally { MemoryUtil.memFree(src); MemoryUtil.memFree(out); }
    }

    @Test void oddEdgesAndRgbHalve() {
        ByteBuffer src = MemoryUtil.memAlloc(3 * 1 * 3);
        src.put(new byte[]{10, 10, 10, 30, 30, 30, 90, 90, 90}).flip();
        int[] dims = {3, 1};
        ByteBuffer out = TextureGpuLoader.halve(src, dims, 3);
        try {
            assertEquals(1, dims[0]);
            assertEquals(1, dims[1]);
            assertEquals(20, out.get(0) & 255);
        } finally { MemoryUtil.memFree(src); MemoryUtil.memFree(out); }
    }
}
