package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.surface.Decal;
import java.nio.ByteBuffer;
import java.util.ArrayList;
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

/** 0.9.54: decals through the rest-space grid (no count limit), surface frames, textured strips and relief. */
class SurfaceDecalGridShaderTest {
    private static final int SIZE = 128, DATA_UNIT = 5, STRIP_UNIT = 6;
    private static long window;
    private static boolean glfwReady;
    // uSide 0: the quad lies in the rest xy plane; 1: in the yz plane at x = 0 (skin facing +x).
    private static final String VERTEX = """
            #version 330 core
            layout(location=0) in vec2 position;
            uniform int uSide;
            out vec3 rest;
            out vec3 view;
            out vec2 uv;
            void main() {
                gl_Position = vec4(position, 0.0, 1.0);
                rest = uSide == 1 ? vec3(0.0, position.y * 2.0, -position.x * 2.0) : vec3(position * 2.0, 0.0);
                view = vec3(position * 2.0, -3.0);
                uv = position * 0.5 + 0.5;
            }
            """;
    private static final String FRAGMENT = """
            #version 330 core
            in vec3 rest;
            in vec3 view;
            in vec2 uv;
            uniform int uShowNormal;
            out vec4 color;
            /* MMD_SURFACE_NOISE */
            /* MMD_SURFACE_CANVAS */
            void main() {
                vec3 c = mmdSurfaceCanvasColor(vec3(1.0), uv, rest, 0);
                vec3 offset = mmdDecalNormalOffset(vec3(0.0, 0.0, 1.0), view, rest);
                color = uShowNormal == 1 ? vec4(clamp(abs(offset) * 4.0, 0.0, 1.0), 1.0) : vec4(c, 1.0);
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
        window = glfwCreateWindow(SIZE, SIZE, "Surface decal grid test", 0, 0);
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

    private static int program() {
        int program = ShaderCompiler.compileRenderProgram(VERTEX, SurfaceShaderSource.expand(FRAGMENT), "decal grid test");
        assertNotEquals(0, program);
        return program;
    }

    private static int emptyCanvas() {
        int texture = glGenTextures();
        glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_RGBA8, 8, 8, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, BufferUtils.createByteBuffer(256));
        return texture;
    }

    /** A 64x64 texture: green, with a dark horizontal line across its middle row band (v 0.45-0.55). */
    private static int stripTexture() {
        ByteBuffer data = BufferUtils.createByteBuffer(64 * 64 * 4);
        for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++) {
            boolean line = y >= 29 && y <= 34;
            data.put((byte) (line ? 20 : 40)).put((byte) (line ? 40 : 220)).put((byte) (line ? 20 : 60)).put((byte) 255);
        }
        data.flip();
        int texture = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, texture);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 64, 64, 0, GL_RGBA, GL_UNSIGNED_BYTE, data);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glGenerateMipmap(GL_TEXTURE_2D);
        return texture;
    }

    private static int[] draw(int program, List<Decal> decals, boolean grid, int side, boolean showNormal, int strip) {
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);
        glUseProgram(program);
        int canvas = emptyCanvas();
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D_ARRAY, canvas);
        glUniform1i(glGetUniformLocation(program, "mmdSurfaceCanvas"), 0);
        glUniform1i(glGetUniformLocation(program, "mmdSurfaceCanvasFlags"), 4);
        glUniform1i(glGetUniformLocation(program, "uSide"), side);
        glUniform1i(glGetUniformLocation(program, "uShowNormal"), showNormal ? 1 : 0);
        var uniforms = new SurfaceCanvasUniforms(program);
        if (grid) uniforms.setUnits(DATA_UNIT, STRIP_UNIT);
        uniforms.upload(SurfaceCanvasClient.DecalSet.of(decals), "test", name -> strip == 0 ? null : new SurfaceDecalGrid.StripTexture(strip, 64, 64));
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
        return out;
    }

    /** Pixel at quad coordinate (a, b) in -2..2 (rest x, y on the front quad; -z, y on the side quad). */
    private static int[] at(int[] image, double a, double b) {
        int px = (int) Math.min(SIZE - 1, Math.round((a / 2 + 1) * SIZE / 2 - .5));
        int py = (int) Math.min(SIZE - 1, Math.round((b / 2 + 1) * SIZE / 2 - .5));
        int i = (py * SIZE + px) * 3;
        return new int[]{image[i], image[i + 1], image[i + 2]};
    }

    private static boolean white(int[] p) { return p[0] == 255 && p[1] == 255 && p[2] == 255; }

    @Test
    void everyOneOfHundredsOfDecalsDraws() {
        int program = program();
        try {
            var decals = new ArrayList<Decal>();
            for (int i = 0; i < 196; i++) decals.add(Decal.mark("m", 4, -1.75 + (i % 14) * .27, -1.75 + (i / 14) * .27, 0, .1, .1, .1, 0x8a1020, 1, 0, 7));
            int[] image = draw(program, decals, true, 0, false, 0);
            for (var d : decals) {
                int[] core = at(image, d.x(), d.y());
                assertTrue(core[0] < 150 && core[1] < 60, "decal at " + d.x() + "," + d.y() + ": " + java.util.Arrays.toString(core));
            }
            assertTrue(white(at(image, -1.75 + .135, -1.75 + .135)), "between them the skin is untouched");
            // The uniform fallback draws only the newest 24.
            int[] fallback = draw(program, decals, false, 0, false, 0);
            assertTrue(white(at(fallback, decals.get(0).x(), decals.get(0).y())), "the oldest is not in the fallback");
            int[] last = at(fallback, decals.get(195).x(), decals.get(195).y());
            assertTrue(last[0] < 150 && last[1] < 60, "the newest is");
        } finally {
            glDeleteProgram(program);
        }
    }

    @Test
    void aNormalFrameKeepsTheShapeOnSkinFacingSideways() {
        int program = program();
        try {
            // A bruise long along the horizontal tangent (rx 1) and thin across (ry, rz 0.3), on skin facing +x.
            var framed = new Decal("m", 2, 0, 0, 0, 1, .3, .3, 0x553366, 1, 0, 5, new float[]{1, 0, 0}, null, null, 0, null, null, 0);
            var plain = Decal.mark("m", 2, 0, 0, 0, 1, .3, .3, 0x553366, 1, 0, 5);
            // On the side quad, quad a = -z: the horizontal tangent of +x skin is -z, so 0.6 along a is inside.
            int[] withFrame = draw(program, List.of(framed), true, 1, false, 0);
            int[] withoutFrame = draw(program, List.of(plain), true, 1, false, 0);
            assertFalse(white(at(withFrame, .6, 0)), "framed: the long axis runs along the side skin");
            assertTrue(white(at(withoutFrame, .6, 0)), "without a normal: rz 0.3 squeezes it along z");
            assertTrue(white(at(withFrame, 0, .6)), "and stays thin vertically");
        } finally {
            glDeleteProgram(program);
        }
    }

    private static Decal band(boolean textured, double relief) {
        float[] points = {-1.6f, 0, 0, 0, .2f, 0, 1.6f, 0, 0};
        float[] normals = {0, 0, 1, 0, 0, 1, 0, 0, 1};
        return new Decal("m", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0xffffff, 1, 0, 1, null, points, normals, .4,
                textured ? "test:strip" : null, textured ? new float[]{0, 0, 1, 1} : null, relief);
    }

    @Test
    void stripsFollowTheirLineSampleTheTextureAndOnlyDrawOnTheGridPath() {
        int program = program(), texture = stripTexture();
        try {
            int[] image = draw(program, List.of(band(true, 0)), true, 0, false, texture);
            int[] edge = at(image, -1.2, .05 + .3), middle = at(image, -1.2, .05), away = at(image, -1.2, 1.2);
            assertTrue(edge[1] > 180 && edge[0] < 80, "the band shows the texture's green: " + java.util.Arrays.toString(edge));
            assertTrue(middle[1] < 90, "its middle row is the dark line: " + java.util.Arrays.toString(middle));
            assertTrue(white(away), "off the band the skin is untouched");
            assertFalse(white(at(image, 0, .2)), "the band bends through the middle point");
            assertFalse(white(at(image, 1.85, 0)), "with a round end around the last point");
            assertTrue(white(at(image, 1.95, .35)), "and no further");
            // Untextured: the strip's own tint (white on white here, so use a tint).
            var tinted = new Decal("m", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0x3050c0, 1, 0, 1, null,
                    band(false, 0).points(), band(false, 0).pointNormals(), .4, null, null, 0);
            int[] plain = at(draw(program, List.of(tinted), true, 0, false, 0), -1.2, .05);
            assertTrue(plain[2] > 150 && plain[0] < 90, java.util.Arrays.toString(plain));
            assertTrue(white(at(draw(program, List.of(tinted), false, 0, false, 0), -1.2, .05)), "no strips on the uniform fallback");
        } finally {
            glDeleteTextures(texture);
            glDeleteProgram(program);
        }
    }

    @Test
    void besideABendTheBandKeepsItsMiddleOnItsLine() {
        int program = program(), texture = stripTexture();
        try {
            // A right-angle bend at the origin: along +x, then up +y. Outside the corner (x > 0, y < 0) both segments
            // end at the joint; the band's middle (the texture's dark line) must not run on past it along +x.
            var bend = new Decal("m", Decal.STRIP, 0, 0, 0, 1, 1, 1, 0xffffff, 1, 0, 1, null,
                    new float[]{-1.6f, 0, 0, 0, 0, 0, 0, 1.6f, 0}, new float[]{0, 0, 1, 0, 0, 1, 0, 0, 1}, .4,
                    "test:strip", new float[]{0, 0, 1, 1}, 0);
            int[] image = draw(program, List.of(bend), true, 0, false, texture);
            int[] past = at(image, .3, -.02), middle = at(image, -.8, 0), rim = at(image, .2, -.2);
            assertTrue(middle[1] < 90, "on the line the middle row is the dark line: " + java.util.Arrays.toString(middle));
            assertTrue(past[1] > 180, "0.3 past the joint is 0.75 across the band, not its middle: " + java.util.Arrays.toString(past));
            assertTrue(rim[1] > 180 && !white(rim), "the round outer corner is band: " + java.util.Arrays.toString(rim));
        } finally {
            glDeleteTextures(texture);
            glDeleteProgram(program);
        }
    }

    @Test
    void reliefTiltsTheNormalOnlyWhereTheBandIs() {
        int program = program(), texture = stripTexture();
        try {
            int[] flat = draw(program, List.of(band(true, 0)), true, 0, true, texture);
            int[] raised = draw(program, List.of(band(true, 2)), true, 0, true, texture);
            int tilted = 0;
            for (int i = 0; i < raised.length; i++) assertEquals(0, flat[i], "no relief, no tilt");
            for (double y = -.3; y <= .4; y += .05) { int[] p = at(raised, -1.2, y); if (p[0] + p[1] > 8) tilted++; }
            assertTrue(tilted >= 3, "the raised band tilts the normal across it: " + tilted);
            assertArrayEquals(new int[]{0, 0, 0}, at(raised, -1.2, 1.2), "off the band the normal stays");
        } finally {
            glDeleteTextures(texture);
            glDeleteProgram(program);
        }
    }
}
