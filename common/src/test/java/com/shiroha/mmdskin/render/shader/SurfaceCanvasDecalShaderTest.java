package com.shiroha.mmdskin.render.shader;

import java.nio.ByteBuffer;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

/** 0.9.50: decals drawn per fragment from uniforms, and the single (non-mirrored) canvas layout. */
class SurfaceCanvasDecalShaderTest {
    private static final int SIZE = 64;
    private static long window;
    private static boolean glfwReady;
    private static final String VERTEX = """
            #version 330 core
            layout(location=0) in vec2 position;
            out vec3 rest;
            out vec2 uv;
            void main() { gl_Position = vec4(position, 0.0, 1.0); rest = vec3(position * 2.0, 0.0); uv = position * 0.5 + 0.5; }
            """;
    private static final String FRAGMENT = """
            #version 330 core
            in vec3 rest;
            in vec2 uv;
            out vec4 color;
            /* MMD_SURFACE_NOISE */
            /* MMD_SURFACE_CANVAS */
            void main() { color = vec4(mmdSurfaceCanvasColor(vec3(1.0), uv, rest, 0), 1.0); }
            """;

    @BeforeAll
    static void createContext() {
        glfwReady = glfwInit();
        assumeTrue(glfwReady, "GLFW needs a desktop session for the OpenGL tests");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
        window = glfwCreateWindow(SIZE, SIZE, "Surface decal test", 0, 0);
        assumeTrue(window != 0, "An OpenGL 3.3 context is required");
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        glViewport(0, 0, SIZE, SIZE);
    }

    @AfterAll
    static void destroyContext() {
        if (window != 0) {
            GL.setCapabilities(null);
            glfwDestroyWindow(window);
        }
        if (glfwReady) glfwTerminate();
    }

    private static SurfaceCanvasClient.Decals decal(int style, int seed, double x, double radius, int rgb) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("style", style); tag.putInt("seed", seed); tag.putInt("rgb", rgb);
        tag.putDouble("x", x); tag.putDouble("y", 0); tag.putDouble("z", 0);
        tag.putDouble("rx", radius); tag.putDouble("ry", radius); tag.putDouble("rz", radius);
        tag.putDouble("jagged", 0); tag.putDouble("opacity", 1);
        float[] c = new float[4], s = new float[4], k = new float[4];
        SurfaceCanvasClient.packDecal(tag, c, s, k, 0);
        return new SurfaceCanvasClient.Decals(1, c, s, k);
    }

    private static int[] draw(int program, int flags, SurfaceCanvasClient.Decals decals, int texture) {
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);
        glUseProgram(program);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
        glUniform1i(glGetUniformLocation(program, "mmdSurfaceCanvas"), 0);
        glUniform1i(glGetUniformLocation(program, "mmdSurfaceCanvasFlags"), flags);
        new SurfaceCanvasUniforms(program).upload(decals);
        int vao = glGenVertexArrays(), vbo = glGenBuffers();
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, new float[]{-1, -1, 1, -1, 1, 1, -1, -1, 1, 1, -1, 1}, GL_STATIC_DRAW);
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0);
        glEnableVertexAttribArray(0);
        glDrawArrays(GL_TRIANGLES, 0, 6);
        assertEquals(GL_NO_ERROR, glGetError());
        int[] out = new int[SIZE * SIZE * 3];
        try (var stack = MemoryStack.stackPush()) {
            var rgba = stack.malloc(SIZE * SIZE * 4);
            glReadPixels(0, 0, SIZE, SIZE, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            for (int i = 0; i < SIZE * SIZE; i++) for (int c = 0; c < 3; c++) out[i * 3 + c] = Byte.toUnsignedInt(rgba.get(i * 4 + c));
        }
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
        return out;
    }

    /** Pixel at rest (x, y) on the quad that spans rest -2..2. */
    private static int[] at(int[] image, float x, float y) {
        int px = Math.min(SIZE - 1, Math.round((x / 2f + 1) * SIZE / 2 - .5f));
        int py = Math.min(SIZE - 1, Math.round((y / 2f + 1) * SIZE / 2 - .5f));
        int i = (py * SIZE + px) * 3;
        return new int[]{image[i], image[i + 1], image[i + 2]};
    }

    private static int emptyCanvas(int layers) {
        int texture = glGenTextures();
        glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_RGBA8, 8, 8, layers, 0, GL_RGBA, GL_UNSIGNED_BYTE, BufferUtils.createByteBuffer(8 * 8 * 4 * layers));
        return texture;
    }

    @Test
    void decalsDrawFromUniformsInRestSpaceWithoutCanvasLayers() {
        int program = ShaderCompiler.compileRenderProgram(VERTEX, SurfaceShaderSource.expand(FRAGMENT), "decal test");
        assertNotEquals(0, program);
        int texture = emptyCanvas(1);
        try {
            // A puncture at rest x = 0.6: dark red core there, untouched cloth far away and on the mirrored side.
            int[] image = draw(program, 4, decal(4, 7, .6, .5, 0x8a1020), texture);
            int[] core = at(image, .6f, 0), far = at(image, -1.5f, 1.5f), mirror = at(image, -.6f, 0);
            assertTrue(core[0] < 110 && core[1] < 30, "puncture core is dark red: " + java.util.Arrays.toString(core));
            assertArrayEquals(new int[]{255, 255, 255}, far);
            assertArrayEquals(new int[]{255, 255, 255}, mirror, "a rest-space decal never shows on the mirrored half");
            // Bandage: off-white pad.
            int[] bandage = at(draw(program, 4, decal(5, 3, 0, .8, 0xffffff), texture), 0, 0);
            assertTrue(bandage[0] > 215 && bandage[1] > 200 && bandage[2] > 180 && bandage[0] < 255, java.util.Arrays.toString(bandage));
            // Without the decal flag, or with no decals, nothing draws.
            assertArrayEquals(new int[]{255, 255, 255}, at(draw(program, 0, decal(4, 7, .6, .5, 0), texture), .6f, 0));
            assertArrayEquals(new int[]{255, 255, 255}, at(draw(program, 4, SurfaceCanvasClient.Decals.EMPTY, texture), .6f, 0));
        } finally {
            glDeleteTextures(texture);
            glUseProgram(0);
            glDeleteProgram(program);
        }
    }

    @Test
    void singleLayoutReadsOneLayerPerGroupAndSplitReadsTheBodyHalf() {
        int program = ShaderCompiler.compileRenderProgram(VERTEX, SurfaceShaderSource.expand(FRAGMENT), "layout test");
        assertNotEquals(0, program);
        int texture = emptyCanvas(6);
        try {
            // Opaque green paint in layer 1 only: the paint group in the single layout, the right half of the
            // mask group in the split layout.
            ByteBuffer green = BufferUtils.createByteBuffer(8 * 8 * 4);
            for (int i = 0; i < 64; i++) green.put((byte) 0).put((byte) 255).put((byte) 0).put((byte) 255);
            green.flip();
            glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
            glTexSubImage3D(GL_TEXTURE_2D_ARRAY, 0, 0, 0, 1, 8, 8, 1, GL_RGBA, GL_UNSIGNED_BYTE, green);
            int[] single = at(draw(program, 2 | 16, SurfaceCanvasClient.Decals.EMPTY, texture), 1, 0);
            assertTrue(single[1] > 200 && single[0] < 40, "single layout: paint is layer 1 " + java.util.Arrays.toString(single));
            int[] split = at(draw(program, 2, SurfaceCanvasClient.Decals.EMPTY, texture), 1, 0);
            assertArrayEquals(new int[]{255, 255, 255}, split, "split layout: right-half paint is layer 3, still empty");
        } finally {
            glDeleteTextures(texture);
            glUseProgram(0);
            glDeleteProgram(program);
        }
    }
}
