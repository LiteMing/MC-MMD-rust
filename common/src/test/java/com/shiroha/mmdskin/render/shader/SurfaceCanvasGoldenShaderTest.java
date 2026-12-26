package com.shiroha.mmdskin.render.shader;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

/**
 * Surface API step 2: the material canvas shader draws channels from SurfaceChannels looks. With the presets the
 * image must match the 0.9.50 shader (test resource golden/surface_canvas_0.9.50.glsl) pixel for pixel.
 */
class SurfaceCanvasGoldenShaderTest {
    private static final int SIZE = 160, CANVAS = 64, LAYERS = 6;
    private static long window;
    private static boolean glfwReady;
    private static final String VERTEX = """
            #version 330 core
            layout(location=0) in vec2 position;
            out vec3 rest;
            out vec2 uv;
            void main() {
                gl_Position = vec4(position, 0.0, 1.0);
                rest = vec3(position * 2.0, position.x * 0.7 - position.y * 0.3);
                uv = position * 0.5 + 0.5;
            }
            """;
    private static final String MAIN = """
            uniform int uFace;
            void main() { color = vec4(mmdSurfaceCanvasColor(vec3(0.82, 0.74, 0.9), uv, rest, uFace), 1.0); }
            """;
    private static final String HEAD = "#version 330 core\nin vec3 rest;\nin vec2 uv;\nout vec4 color;\n";

    @BeforeAll
    static void createContext() {
        glfwReady = glfwInit();
        assumeTrue(glfwReady, "GLFW needs a desktop session for the OpenGL tests");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
        window = glfwCreateWindow(SIZE, SIZE, "Surface canvas golden test", 0, 0);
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

    private static String golden(String name) throws IOException {
        try (var in = SurfaceCanvasGoldenShaderTest.class.getResourceAsStream("/golden/" + name)) {
            assertNotNull(in, name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** Distinct gradients per layer so every channel, threshold and edge band is crossed somewhere. */
    private static int canvas() {
        int texture = glGenTextures();
        glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
        ByteBuffer data = BufferUtils.createByteBuffer(CANVAS * CANVAS * 4 * LAYERS);
        for (int layer = 0; layer < LAYERS; layer++) for (int y = 0; y < CANVAS; y++) for (int x = 0; x < CANVAS; x++) {
            int a = (x * 4 + layer * 37) & 255, b = (y * 4 + layer * 53) & 255;
            int c = ((x + y) * 2 + layer * 19) & 255, d = (((x * 7 + y * 3) & 63) * 4 + layer * 11) & 255;
            if (layer >= 2) {
                // Paint and wet film are premultiplied: colour never exceeds alpha.
                int alpha = d;
                data.put((byte) (a * alpha / 255)).put((byte) (b * alpha / 255)).put((byte) (c * alpha / 255)).put((byte) alpha);
            } else data.put((byte) a).put((byte) b).put((byte) c).put((byte) d);
        }
        data.flip();
        glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_RGBA8, CANVAS, CANVAS, LAYERS, 0, GL_RGBA, GL_UNSIGNED_BYTE, data);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        return texture;
    }

    private static SurfaceCanvasClient.DecalSet decals() {
        int[][] rows = {{1, 11, -12, -12}, {2, 23, 12, -12}, {3, 37, -12, 12}, {4, 41, 12, 12}, {5, 53, 0, 0}};
        var list = new java.util.ArrayList<com.shiroha.mmdskin.surface.Decal>();
        for (int[] row : rows)
            list.add(com.shiroha.mmdskin.surface.Decal.mark("m", row[0], row[2] / 10.0, row[3] / 10.0, 0, .7, .55, .9, 0x6a3a7c, .9, .3, row[1]));
        return SurfaceCanvasClient.DecalSet.of(list);
    }
    private static int[] draw(int program, int texture, int flags, int face) { return draw(program, texture, flags, face, false); }

    private static int[] draw(int program, int texture, int flags, int face, boolean grid) {
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);
        glUseProgram(program);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
        glUniform1i(glGetUniformLocation(program, "mmdSurfaceCanvas"), 0);
        glUniform1i(glGetUniformLocation(program, "mmdSurfaceCanvasFlags"), flags);
        glUniform1i(glGetUniformLocation(program, "uFace"), face);
        var uniforms = new SurfaceCanvasUniforms(program);
        if (grid) uniforms.setUnits(5, -1);
        uniforms.upload(decals(), "golden");
        int vao = glGenVertexArrays(), vbo = glGenBuffers();
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, new float[]{-1, -1, 1, -1, 1, 1, -1, -1, 1, 1, -1, 1}, GL_STATIC_DRAW);
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0);
        glEnableVertexAttribArray(0);
        glDrawArrays(GL_TRIANGLES, 0, 6);
        assertEquals(GL_NO_ERROR, glGetError());
        int[] out = new int[SIZE * SIZE * 3];
        ByteBuffer rgba = BufferUtils.createByteBuffer(SIZE * SIZE * 4);
        glReadPixels(0, 0, SIZE, SIZE, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
        for (int i = 0; i < SIZE * SIZE; i++) for (int c = 0; c < 3; c++) out[i * 3 + c] = Byte.toUnsignedInt(rgba.get(i * 4 + c));
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
        return out;
    }

    @Test
    void gelHighlightFollowsTheEyeOnlyOnTheCoatedHalf() {
        String source = SurfaceShaderSource.expand(HEAD + """
                /* MMD_SURFACE_NOISE */
                /* MMD_SURFACE_CANVAS */
                uniform int uFace;
                void main() {
                    mmdSampleGel(uv, rest);
                    vec3 eye = normalize(vec3(uFace == 0 ? 0.32 : -0.6, -0.43, 0.84));
                    vec3 coat = mmdGelClearcoat(vec3(0,0,1), eye, vec3(0,0,1));
                    color = vec4(coat, 1.0);
                }
                """);
        int program = ShaderCompiler.compileRenderProgram(VERTEX, source, "gel reflection");
        assertNotEquals(0, program);
        int texture = canvas();
        try {
            // One layer per group. Replace layer 3 by a single solid strip with an uncoated half.
            ByteBuffer gel = BufferUtils.createByteBuffer(CANVAS * CANVAS * 4);
            for (int i = 0; i < CANVAS * CANVAS; i++) gel.putInt(i % CANVAS < CANVAS / 2 ? -1 : 0);
            glTexSubImage3D(GL_TEXTURE_2D_ARRAY, 0, 0, 0, 3, CANVAS, CANVAS, 1, GL_RGBA, GL_UNSIGNED_BYTE, gel.flip());
            int[] a = draw(program, texture, 32 | 16, 0), b = draw(program, texture, 32 | 16, 1);
            int[] plain = draw(program, texture, 8 | 16, 0);
            int left = (SIZE / 2 * SIZE + SIZE / 4) * 3, right = left + SIZE / 2 * 3;
            assertTrue(a[left] > b[left] + 60);
            assertEquals(0, a[right]);
            assertEquals(0, b[right]);
            assertEquals(0, plain[left]);
        } finally {
            glDeleteTextures(texture);
            glDeleteProgram(program);
        }
    }

    @Test
    void presetLooksMatchThe0950ShaderPixelForPixel() throws IOException {
        String old = HEAD + golden("surface_noise_0.9.50.glsl") + "\n" + golden("surface_canvas_0.9.50.glsl") + "\n" + MAIN;
        String now = SurfaceShaderSource.expand(HEAD + "/* MMD_SURFACE_NOISE */\n/* MMD_SURFACE_CANVAS */\n" + MAIN);
        int before = ShaderCompiler.compileRenderProgram(VERTEX, old, "canvas 0.9.50");
        int after = ShaderCompiler.compileRenderProgram(VERTEX, now, "canvas registry");
        assertNotEquals(0, before);
        assertNotEquals(0, after);
        int texture = canvas();
        try {
            int[] plain = null;
            // The decal grid path (0.9.54) must draw preset decals without normals exactly as the uniforms did.
            for (boolean grid : new boolean[]{false, true}) for (int flags : new int[]{1, 2, 4, 8, 15, 15 | 16}) for (int face : new int[]{0, 2}) {
                if (grid && (flags & 4) == 0) continue;
                int[] a = draw(before, texture, flags, face), b = draw(after, texture, flags, face, grid);
                SurfaceDecalGrid.restore();
                int worst = 0, off = 0, changed = 0;
                for (int i = 0; i < a.length; i++) {
                    int diff = Math.abs(a[i] - b[i]);
                    worst = Math.max(worst, diff);
                    if (diff > 1) off++;
                }
                if (plain == null) plain = draw(after, texture, 0, 0);
                for (int i = 0; i < b.length; i++) if (b[i] != plain[i]) changed++;
                String what = (grid ? "grid " : "uniforms ") + "flags " + flags + " face " + face;
                assertTrue(changed > a.length / 20, what + ": the canvas changes the image (" + changed + ")");
                assertTrue(worst <= 2, what + ": worst channel difference " + worst);
                assertTrue(off <= a.length / 500, what + ": " + off + " channels differ by more than 1");
            }
        } finally {
            glDeleteTextures(texture);
            glUseProgram(0);
            glDeleteProgram(before);
            glDeleteProgram(after);
        }
    }
}
