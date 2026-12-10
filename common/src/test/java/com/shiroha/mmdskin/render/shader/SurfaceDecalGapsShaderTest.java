package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceDecalGaps;
import com.shiroha.mmdskin.surface.Decal;
import java.util.List;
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

/** 0.9.59: the CPU strip coverage the gap fills are built on draws exactly where the shader draws. */
class SurfaceDecalGapsShaderTest {
    private static final int SIZE = 128;
    /** Rest units per pixel: the quad spans 4. */
    private static final float PIXEL = 4f / SIZE;
    private static long window;
    private static boolean glfwReady;
    private static final String VERTEX = """
            #version 330 core
            layout(location=0) in vec2 position;
            out vec3 rest;
            out vec2 uv;
            void main() {
                gl_Position = vec4(position, 0.0, 1.0);
                rest = vec3(position * 2.0, 0.0);
                uv = position * 0.5 + 0.5;
            }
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
        window = glfwCreateWindow(SIZE, SIZE, "Surface decal gaps test", 0, 0);
        assumeTrue(window != 0, "An OpenGL 3.3 context is required");
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        glViewport(0, 0, SIZE, SIZE);
    }

    @AfterAll
    static void destroyContext() {
        SurfaceDecalGrid.clear();
        if (window != 0) {
            GL.setCapabilities(null);
            glfwDestroyWindow(window);
        }
        if (glfwReady) glfwTerminate();
    }

    private static int[] draw(List<Decal> decals) {
        int program = ShaderCompiler.compileRenderProgram(VERTEX, SurfaceShaderSource.expand(FRAGMENT), "decal gaps test");
        assertNotEquals(0, program);
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);
        glUseProgram(program);
        int canvas = glGenTextures();
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D_ARRAY, canvas);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_RGBA8, 8, 8, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, BufferUtils.createByteBuffer(256));
        glUniform1i(glGetUniformLocation(program, "mmdSurfaceCanvas"), 0);
        glUniform1i(glGetUniformLocation(program, "mmdSurfaceCanvasFlags"), 4);
        var uniforms = new SurfaceCanvasUniforms(program);
        uniforms.setUnits(5, 6);
        uniforms.upload(SurfaceCanvasClient.DecalSet.of(decals), "gaps test", name -> null);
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
        SurfaceDecalGrid.restore();
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
        glDeleteTextures(canvas);
        glDeleteProgram(program);
        return out;
    }

    private static Decal strip(float[] points, float[] normals, double halfWidth, double fillGaps) {
        return new Decal("m", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0x3050c0, 1, 0, 1, null, points, normals, halfWidth, null, null, 0, fillGaps);
    }

    @Test
    void theCpuCoverageMatchesTheShaderPixelForPixel() {
        // Bends, points lifted off the plane within the slab, and tilted normals.
        var decals = List.of(
                strip(new float[]{-1.7f, -1.2f, 0, -.6f, -1.1f, .08f, .2f, -.4f, 0, 1.5f, -.6f, .1f},
                        new float[]{0, 0, 1, 0, .2f, 1, .3f, 0, 1, 0, 0, 1}, .3, .1),
                strip(new float[]{-1.5f, 1.4f, 0, 0, .6f, 0, 1.6f, 1.5f, 0}, new float[]{0, 0, 1, 0, 0, 1, 0, 0, 1}, .2, Decal.GAP_FILL));
        int[] image = draw(decals);
        int checked = 0, wrong = 0;
        var misses = new StringBuilder();
        for (int py = 0; py < SIZE; py++) for (int px = 0; px < SIZE; px++) {
            float x = ((px + .5f) / SIZE * 2 - 1) * 2, y = ((py + .5f) / SIZE * 2 - 1) * 2;
            // The shader softens the rim over a pixel's footprint (restPerPixel / half width, at least 0.04).
            float across = Float.MAX_VALUE;
            boolean inside = false;
            for (Decal d : decals) {
                float a = SurfaceDecalGaps.across(d, x, y, 0), soft = Math.max(PIXEL * 1.4143f / (float) d.halfWidth(), .04f);
                across = Math.min(across, a);
                inside |= a < 1 - soft - .02f;
            }
            int i = (py * SIZE + px) * 3;
            boolean white = image[i] == 255 && image[i + 1] == 255 && image[i + 2] == 255;
            boolean tinted = image[i + 2] > 150 && image[i] < 120;
            if (inside) { checked++; if (!tinted) { wrong++; if (misses.length() < 900) misses.append(x).append(',').append(y).append('=').append(image[i]).append('/').append(image[i+1]).append('/').append(image[i+2]).append('@').append(across).append(' '); } }
            else if (across > 1.03f) { checked++; if (!white) { wrong++; if (misses.length() < 900) misses.append(x).append(',').append(y).append('=').append(image[i]).append('/').append(image[i+1]).append('/').append(image[i+2]).append('@').append(across).append(' '); } }
        }
        assertTrue(checked > SIZE * SIZE * .85, "nearly every pixel is clear-cut: " + checked);
        assertEquals(0, wrong, "pixels where CPU and shader disagree: " + misses);
    }
}
