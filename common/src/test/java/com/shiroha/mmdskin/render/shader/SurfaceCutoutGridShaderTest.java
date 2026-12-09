package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCutoutApi.Patch;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

/** The grid path discards the same pixels as the uniform loop and has no 24-patch limit. */
class SurfaceCutoutGridShaderTest {
    private static final int SIZE = 128;
    private static long window;
    private static boolean glfwReady;
    private static final String VERTEX = """
            #version 330 core
            layout(location=0) in vec2 position;
            out vec3 rest;
            void main() { gl_Position = vec4(position, 0.0, 1.0); rest = vec3(position * 8.0, 0.0); }
            """;
    private static final String FRAGMENT = """
            #version 330 core
            #define MMD_CUTOUT_GRID
            in vec3 rest;
            out vec4 color;
            /* MMD_SURFACE_NOISE */
            /* MMD_SURFACE_CUTOUT */
            void main() {
                vec3 albedo = vec3(1.0);
                if (mmdSurfaceCutout(rest, albedo)) discard;
                color = vec4(albedo, 1.0);
            }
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
        window = glfwCreateWindow(SIZE, SIZE, "Surface cutout grid test", 0, 0);
        assumeTrue(window != 0, "An OpenGL 3.3 context is required");
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        glViewport(0, 0, SIZE, SIZE);
    }

    @AfterAll
    static void destroyContext() {
        SurfaceCutoutGrid.clear();
        if (window != 0) {
            GL.setCapabilities(null);
            glfwDestroyWindow(window);
        }
        if (glfwReady) glfwTerminate();
    }

    private static List<Patch> holes(int count) {
        var patches = new ArrayList<Patch>();
        int side = count <= 36 ? 6 : 20;
        float step = 14f / (side - 1), r = count <= 36 ? .6f : .22f;
        for (int i = 0; i < count; i++) {
            float x = -7 + (i % side) * step, y = -7 + (i / side) * step;
            patches.add(new Patch("m", "h" + i, java.util.Set.of("cloth"), x, y, 0, r, r, r, .5f, i % 2 == 0 ? .3f : 0,
                    .15f, 0xff0000, i * 7919));
        }
        return patches;
    }

    private static int pixel(float restX, float restY) {
        int px = Math.round((restX / 8f + 1) * SIZE / 2 - .5f), py = Math.round((restY / 8f + 1) * SIZE / 2 - .5f);
        try (var stack = MemoryStack.stackPush()) {
            var rgba = stack.malloc(4);
            glReadPixels(px, py, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            return Byte.toUnsignedInt(rgba.get(1));
        }
    }

    private static byte[] render(int program, SurfaceCutoutUniforms cutouts, List<Patch> patches) {
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);
        glUseProgram(program);
        cutouts.select(patches, "m");
        cutouts.bind("cloth");
        int vao = glGenVertexArrays(), vbo = glGenBuffers();
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, new float[]{-1, -1, 1, -1, 1, 1, -1, -1, 1, 1, -1, 1}, GL_STATIC_DRAW);
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0);
        glEnableVertexAttribArray(0);
        glDrawArrays(GL_TRIANGLES, 0, 6);
        assertEquals(GL_NO_ERROR, glGetError());
        var out = new byte[SIZE * SIZE];
        try (var stack = MemoryStack.stackPush()) {
            var rgba = stack.malloc(SIZE * SIZE * 4);
            glReadPixels(0, 0, SIZE, SIZE, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            for (int i = 0; i < out.length; i++) out[i] = rgba.get(i * 4 + 1);
        }
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
        cutouts.clear();
        return out;
    }

    @Test
    void gridMatchesTheUniformLoopAndDrawsPastTwentyFourHoles() {
        SurfaceCutoutGrid.clear();
        int program = ShaderCompiler.compileRenderProgram(VERTEX, SurfaceShaderSource.expand(FRAGMENT), "cutout grid test");
        assertNotEquals(0, program);
        try {
            var grid = new SurfaceCutoutUniforms(program, SurfaceCutoutUniforms.GRID_UNIT, SurfaceCutoutUniforms.TABLE_UNIT);
            var legacy = new SurfaceCutoutUniforms(program);
            assertTrue(grid.usesGrid());
            assertFalse(legacy.usesGrid());
            var first = holes(24);
            byte[] viaGrid = render(program, grid, first), viaLoop = render(program, legacy, first);
            int differ = 0;
            for (int i = 0; i < viaGrid.length; i++) if (Math.abs(viaGrid[i] - viaLoop[i]) > 2) differ++;
            assertEquals(0, differ, "grid and uniform loop disagree on " + differ + " pixels");

            var all = holes(300);
            render(program, grid, all);
            glUseProgram(program);
            grid.select(all, "m");
            grid.bind("cloth");
            int vao = glGenVertexArrays(), vbo = glGenBuffers();
            glBindVertexArray(vao);
            glBindBuffer(GL_ARRAY_BUFFER, vbo);
            glBufferData(GL_ARRAY_BUFFER, new float[]{-1, -1, 1, -1, 1, 1, -1, -1, 1, 1, -1, 1}, GL_STATIC_DRAW);
            glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0);
            glEnableVertexAttribArray(0);
            glClear(GL_COLOR_BUFFER_BIT);
            glDrawArrays(GL_TRIANGLES, 0, 6);
            for (var p : all) assertEquals(0, pixel(p.x(), p.y()), "hole " + p.key() + " is drawn");
            assertEquals(255, pixel(-7 + 14f / 19 / 2, -7 + 14f / 19 / 2), "cloth between holes stays");
            glDeleteBuffers(vbo);
            glDeleteVertexArrays(vao);
            assertEquals(GL_NO_ERROR, glGetError());
        } finally {
            glUseProgram(0);
            glDeleteProgram(program);
        }
    }

    /** A thin-shell hole made 0.6 in front of this layer (the far wall of a sleeve) must not cut it. */
    @Test
    void thinShellHolesCutOnlyTheirOwnLayerOnBothPaths() {
        SurfaceCutoutGrid.clear();
        int program = ShaderCompiler.compileRenderProgram(VERTEX, SurfaceShaderSource.expand(FRAGMENT), "thin shell test");
        assertNotEquals(0, program);
        try {
            var grid = new SurfaceCutoutUniforms(program, SurfaceCutoutUniforms.GRID_UNIT, SurfaceCutoutUniforms.TABLE_UNIT);
            var legacy = new SurfaceCutoutUniforms(program);
            var set = java.util.Set.of("cloth");
            for (var cutouts : List.of(grid, legacy)) {
                SurfaceCutoutGrid.clear();
                var whole = new Patch("m", "a", set, 0, 0, .6f, 1.5f, 1.5f, 1.5f, .5f, 0, 0, 0, 1);
                var farWall = new Patch("m", "b", set, 0, 0, .6f, 1.5f, 1.5f, 1.5f, .5f, 0, 0, 0, 1, 0, 0, 1, .3f);
                var sameLayer = new Patch("m", "c", set, 0, 0, .1f, 1.5f, 1.5f, 1.5f, .5f, 0, 0, 0, 1, 0, 0, 1, .3f);
                render(program, cutouts, List.of(whole));
                assertEquals(0, pixel(0, 0), "an ellipsoid without a plane cuts every layer it reaches");
                SurfaceCutoutGrid.clear();
                render(program, cutouts, List.of(farWall));
                assertEquals(255, pixel(0, 0), "a hole in another layer leaves this one whole");
                SurfaceCutoutGrid.clear();
                render(program, cutouts, List.of(sameLayer));
                assertEquals(0, pixel(0, 0), "a hole in this layer cuts it");
            }
            assertEquals(GL_NO_ERROR, glGetError());
        } finally {
            glUseProgram(0);
            glDeleteProgram(program);
        }
    }
}
