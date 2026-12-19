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
    void unrelatedMaterialsCannotEvictARevisionOrInheritItsCutouts() {
        SurfaceCutoutGrid.clear();
        int program = ShaderCompiler.compileRenderProgram(VERTEX, SurfaceShaderSource.expand(FRAGMENT), "grid reuse");
        assertNotEquals(0, program);
        int original = glGetInteger(GL_ACTIVE_TEXTURE);
        int sentinel = glGenTextures();
        try {
            glUseProgram(program);
            var uniforms = new SurfaceCutoutUniforms(program, 12, 13);
            int enabled = glGetUniformLocation(program, "mmdCutoutGridOn");
            int count = glGetUniformLocation(program, "mmdCutoutCount");
            var first = holes(3);
            glActiveTexture(GL_TEXTURE12);
            glBindTexture(GL_TEXTURE_2D, sentinel);
            int texture = 0;
            for (int pass = 0; pass < 3; pass++) {
                uniforms.select(first, "m");
                glActiveTexture(GL_TEXTURE4);
                uniforms.bind("cloth");
                assertEquals(GL_TEXTURE4, glGetInteger(GL_ACTIVE_TEXTURE));
                assertTrue(uniforms.boundGrid());
                glActiveTexture(GL_TEXTURE12);
                int current = glGetInteger(GL_TEXTURE_BINDING_2D);
                if (pass == 0) texture = current;
                assertEquals(texture, current);
                assertNotEquals(sentinel, texture);
                for (int i = 0; i < 80; i++) uniforms.bind("unrelated" + i);
                assertFalse(uniforms.boundGrid());
                assertEquals(0, glGetUniformi(program, enabled));
                assertEquals(0, glGetUniformi(program, count));
                assertEquals(1, SurfaceCutoutGrid.cached());
                uniforms.clear();
                assertEquals(sentinel, glGetInteger(GL_TEXTURE_BINDING_2D));
            }
            uniforms.select(first, "another");
            uniforms.bind("cloth");
            assertFalse(uniforms.boundGrid());
            uniforms.clear();
            uniforms.select(List.copyOf(first), "m");
            uniforms.bind("cloth");
            assertEquals(2, SurfaceCutoutGrid.cached(), "an equal but distinct list is a new revision");
            assertTrue(SurfaceCutoutGrid.cachedBytes() > 0);
            uniforms.clear();
            SurfaceCutoutGrid.clear();
            assertFalse(glIsTexture(texture));
            assertEquals(0, SurfaceCutoutGrid.cachedBytes());
            assertEquals(GL_NO_ERROR, glGetError());
        } finally {
            glActiveTexture(original);
            glDeleteTextures(sentinel);
            glUseProgram(0);
            glDeleteProgram(program);
        }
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

    /**
     * 0.9.57: a cell crowded by six deeper holes still cuts with its seventh, read from the second texel row.
     * With four slots that hole was dropped and its cloth drawn although the CPU checks had it cut.
     */
    @Test
    void aCrowdedCellCutsWithItsFifthToEighthSlot() {
        SurfaceCutoutGrid.clear();
        int program = ShaderCompiler.compileRenderProgram(VERTEX, SurfaceShaderSource.expand(FRAGMENT), "crowded cell test");
        assertNotEquals(0, program);
        try {
            var grid = new SurfaceCutoutUniforms(program, SurfaceCutoutUniforms.GRID_UNIT, SurfaceCutoutUniforms.TABLE_UNIT);
            // Pixel 80 has its center at rest 2.0625.
            float at = 2.0625f;
            var patches = SurfaceCutoutGridTest.crowdedCell(at, at);
            assertEquals(6, SurfaceCutoutGridTest.slotOf(SurfaceCutoutGrid.build(patches), at, at, 6));
            render(program, grid, patches);
            redraw(program, grid, patches);
            assertEquals(0, pixel(at, at), "the seventh hole of the cell cuts");
            assertEquals(0, pixel(at + .125f, at), "and around it");
            assertEquals(255, pixel(at + .5f, at), "cloth beyond it stays");
            grid.clear();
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

    private static final String EMBER = """
            #version 330 core
            #define MMD_CUTOUT_GRID
            in vec3 rest;
            out vec4 color;
            /* MMD_SURFACE_NOISE */
            /* MMD_SURFACE_CUTOUT */
            void main() {
                vec3 albedo = vec3(1.0);
                if (mmdSurfaceCutout(rest, albedo)) discard;
                color = vec4(mmdErosionEmission, 1.0);
            }
            """;

    /** 0.9.52: an animated patch grows in the shader from the clock and its edge glows only while hot. */
    @Test
    void animatedPatchesGrowAndGlowFromTheClockWithoutANewPatchList() {
        SurfaceCutoutGrid.clear();
        double[] now = {1000};
        com.shiroha.mmdskin.api.SurfaceCutoutApi.setClock(() -> now[0]);
        int cut = ShaderCompiler.compileRenderProgram(VERTEX, SurfaceShaderSource.expand(FRAGMENT), "grow test");
        int glow = ShaderCompiler.compileRenderProgram(VERTEX, SurfaceShaderSource.expand(EMBER), "ember test");
        assertNotEquals(0, cut);
        assertNotEquals(0, glow);
        try {
            var grid = new SurfaceCutoutUniforms(cut, SurfaceCutoutUniforms.GRID_UNIT, SurfaceCutoutUniforms.TABLE_UNIT);
            var embers = new SurfaceCutoutUniforms(glow, SurfaceCutoutUniforms.GRID_UNIT, SurfaceCutoutUniforms.TABLE_UNIT);
            var still = new Patch("m", "f", java.util.Set.of("cloth"), 0, 0, 0, 3, 3, 3, .5f, 0, .3f, 0x221100, 9);
            var fire = still.animatedForTest(new com.shiroha.mmdskin.api.SurfaceCutoutApi.Animation(1000, 20, .2f, 10,
                    0xef2e10, 0xffeb86, 1));
            var list = List.of(fire);
            // Hole radius at e = 0.5 is 3 * sqrt(.5) = 2.12 at full size, 0.42 at the start scale 0.2.
            render(cut, grid, list);
            assertEquals(0, pixel(0, 0), "the center is open from the start");
            redraw(cut, grid, list);
            assertEquals(255, pixel(1.4f, 0), "at the start the hole is still small");
            now[0] = 1030;
            redraw(cut, grid, list);
            assertEquals(0, pixel(1.4f, 0), "the same patch list has grown to full size");
            assertEquals(255, pixel(3.5f, 0), "and no further");
            // Ember: hot while growing, cold after cooling.
            now[0] = 1010;
            int hot = maxRed(glow, embers, list);
            now[0] = 1045;
            int cold = maxRed(glow, embers, list);
            assertTrue(hot > 60, "the growing edge glows (" + hot + ")");
            assertEquals(0, cold, "a cooled edge emits nothing");
            assertEquals(0, maxRed(glow, embers, List.of(still)), "a still patch never glows");
            assertEquals(GL_NO_ERROR, glGetError());
        } finally {
            com.shiroha.mmdskin.api.SurfaceCutoutApi.setClock(null);
            glUseProgram(0);
            glDeleteProgram(cut);
            glDeleteProgram(glow);
        }
    }

    private static void redraw(int program, SurfaceCutoutUniforms cutouts, List<Patch> patches) {
        glUseProgram(program);
        cutouts.select(patches, "m");
        cutouts.bind("cloth");
        int vao = glGenVertexArrays(), vbo = glGenBuffers();
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, new float[]{-1, -1, 1, -1, 1, 1, -1, -1, 1, 1, -1, 1}, GL_STATIC_DRAW);
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0);
        glEnableVertexAttribArray(0);
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);
        glDrawArrays(GL_TRIANGLES, 0, 6);
        glDeleteBuffers(vbo);
        glDeleteVertexArrays(vao);
    }

    private static int maxRed(int program, SurfaceCutoutUniforms cutouts, List<Patch> patches) {
        redraw(program, cutouts, patches);
        var rgba = org.lwjgl.BufferUtils.createByteBuffer(SIZE * SIZE * 4);
        glReadPixels(0, 0, SIZE, SIZE, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
        int best = 0;
        for (int i = 0; i < SIZE * SIZE; i++) best = Math.max(best, Byte.toUnsignedInt(rgba.get(i * 4)));
        cutouts.clear();
        return best;
    }
}
