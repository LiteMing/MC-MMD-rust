package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import com.shiroha.mmdskin.api.SurfaceCutoutGuideApi;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

class SurfaceCutoutGuideShaderTest {
    private static final int SIZE = 64;
    private static long window;
    private static boolean glfwReady;

    @BeforeAll
    static void createContext() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        glfwReady = glfwInit();
        assumeTrue(glfwReady, "GLFW needs a desktop session for the OpenGL tests");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
        window = glfwCreateWindow(SIZE, SIZE, "Surface cutout guide test", 0, 0);
        assumeTrue(window != 0, "An OpenGL 3.3 context is required");
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        glViewport(0, 0, SIZE, SIZE);
        System.out.println("Guide shader verification on OpenGL " + glGetString(GL_VERSION) + ", " + glGetString(GL_RENDERER));
    }

    @AfterEach
    void releaseGuide() {
        SurfaceCutoutGuideOverlay.release();
    }

    @AfterAll
    static void destroyContext() {
        if (window != 0) {
            GL.setCapabilities(null);
            glfwDestroyWindow(window);
        }
        if (glfwReady) glfwTerminate();
    }

    @Test
    void compilesAndLinksTheGuideAndSharedToonPrograms() {
        for (String shader : new String[]{"surface_cutout_guide", "surface_cutout_guide_composite", "toon_main_body", "toon_outline_body"}) {
            String fragment = SurfaceShaderSource.load(shader + ".frag.glsl");
            assertFalse(fragment.contains("/* MMD_"), shader);
            int program = ShaderCompiler.compileRenderProgram(SurfaceShaderSource.load(shader + ".vert.glsl"), fragment, shader);
            assertNotEquals(0, program, shader);
            try {
                if (shader.equals("surface_cutout_guide_composite")) {
                    assertTrue(glGetUniformLocation(program, "guideIds") >= 0);
                    assertTrue(glGetUniformLocation(program, "radii") >= 0);
                } else {
                    assertTrue(glGetUniformLocation(program, "mmdCutoutCount") >= 0);
                    assertTrue(glGetUniformLocation(program, "mmdCutoutCenter[23]") >= 0);
                    assertTrue(glGetUniformLocation(program, "mmdCutoutShape[23]") >= 0);
                    assertTrue(glGetUniformLocation(program, "mmdCutoutEdge[23]") >= 0);
                }
                if (shader.equals("surface_cutout_guide")) assertTrue(glGetUniformLocation(program, "patchGroups[23]") >= 0);
            } finally {
                glDeleteProgram(program);
            }
        }
    }

    @Test
    void capturesOnlyRequestedHolesWithSelfOcclusionInBothDepthDirections() {
        Entity entity = SurfaceCutoutGuideApiTest.entity(true);
        assertTrue(SurfaceCutoutApi.put(entity, "model", "other", "sleeve", -0.6f, 0, 0,
                0.15f, 0.2f, 1, 1, 0, 0, 0, 0));
        assertTrue(SurfaceCutoutApi.put(entity, "model", "tear", "sleeve", 0, 0, 0,
                0.4f, 0.4f, 1, 1, 0, 0, 0, 0));
        assertTrue(SurfaceCutoutGuideApi.setGuide(entity, "model", new String[]{"tear"}, null, "tear", null));
        for (boolean reverse : new boolean[]{false, true}) {
            float behind = reverse ? -0.5f : 0.5f;
            glDepthFunc(reverse ? GL_GREATER : GL_LESS);
            try (var mesh = new Mesh()) {
                mesh.quad("sleeve", -0.9f, -0.9f, 0.9f, 0.9f, 0, 1);
                mesh.quad("skin", -0.9f, -0.9f, 0.9f, 0.9f, behind, 1);
                mesh.quad("arm", 0.05f, -0.5f, 0.8f, 0.5f, -behind, 1);
                mesh.capture(entity);
                assertEquals(reverse ? GL_GREATER : GL_LESS, glGetInteger(GL_DEPTH_FUNC));
                composite();
                assertBlue(25, 32, 60); // Active fill over skin inside the tear.
                assertBlue(20, 32, 255); // Active edge.
                assertBlue(39, 32, 0); // The nearer arm occludes the tear.
                assertBlue(12, 32, 0); // The unrequested patch stays clear.
                assertBlue(30, 48, 0); // Exterior of the tear stays clear.
            }
        }
    }

    @Test
    void capturesHiddenAndWornMaterialsAndInvalidatesOnDrawClearAndFrameChange() {
        Entity entity = SurfaceCutoutGuideApiTest.entity(true);
        String[] materials = {"hidden", "worn"};
        assertTrue(SurfaceCutoutGuideApi.setGuide(entity, "model", null, materials, null, new String[]{"worn"}));
        glDepthFunc(GL_LESS);
        try (var mesh = new Mesh()) {
            mesh.quad("hidden", -0.9f, -0.8f, -0.1f, 0.8f, 0, 0);
            mesh.quad("worn", 0.1f, -0.8f, 0.9f, 0.8f, 0, 1);
            mesh.quad("skin", -0.9f, -0.9f, 0.9f, 0.9f, 0.5f, 1);
            mesh.capture(entity);
            composite();
            assertBlue(15, 32, 36);
            assertBlue(4, 32, 235);
            assertBlue(48, 32, 61);
            assertBlue(36, 32, 255);
            assertBlue(32, 32, 0);
            composite();
            assertBlue(15, 32, 0);

            mesh.capture(entity);
            SurfaceCutoutGuideOverlay.beginFrame();
            composite();
            assertBlue(48, 32, 0);

            mesh.capture(entity);
            SurfaceCutoutGuideApi.clear();
            assertTrue(SurfaceCutoutGuideApi.setGuide(entity, "model", null, materials, null, new String[]{"worn"}));
            composite();
            assertBlue(48, 32, 0);
        }
    }

    private static void composite() {
        glClearColor(0, 0, 0, 0);
        glClear(GL_COLOR_BUFFER_BIT);
        SurfaceCutoutGuideOverlay.drawOverlay(SIZE);
        assertEquals(GL_NO_ERROR, glGetError());
    }

    private static void assertBlue(int x, int y, int expected) {
        try (var stack = MemoryStack.stackPush()) {
            var rgba = stack.malloc(4);
            glReadPixels(x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            assertEquals(expected, Byte.toUnsignedInt(rgba.get(2)), 2, "Blue at (" + x + ", " + y + ")");
        }
    }

    private static final class Mesh implements AutoCloseable {
        private final int vertices = glGenBuffers(), elements = glGenBuffers();
        private final ModelMaterial[] materials = new ModelMaterial[3];
        private final ByteBuffer meshes = ByteBuffer.allocate(3 * 20).order(ByteOrder.nativeOrder());
        private final float[] positions = new float[3 * 4 * 3];
        private final int[] indices = new int[3 * 6];
        private int count;

        void quad(String name, float x0, float y0, float x1, float y1, float z, float opacity) {
            materials[count] = new ModelMaterial();
            materials[count].name = name;
            int vertex = count * 4, index = count * 6;
            System.arraycopy(new float[]{x0, y0, z, x1, y0, z, x1, y1, z, x0, y1, z}, 0, positions, vertex * 3, 12);
            System.arraycopy(new int[]{vertex, vertex + 1, vertex + 2, vertex, vertex + 2, vertex + 3}, 0, indices, index, 6);
            meshes.putInt(count).putInt(index).putInt(6).putFloat(opacity).put((byte) 1).put((byte) 0).putShort((short) 0);
            count++;
        }

        void capture(Entity entity) {
            glBindBuffer(GL_ARRAY_BUFFER, vertices);
            glBufferData(GL_ARRAY_BUFFER, positions, GL_STATIC_DRAW);
            glBindBuffer(GL_ARRAY_BUFFER, elements);
            glBufferData(GL_ARRAY_BUFFER, indices, GL_STATIC_DRAW);
            glBindBuffer(GL_ARRAY_BUFFER, 0);
            try (var stack = MemoryStack.stackPush()) {
                var matrix = new Matrix4f().get(stack.mallocFloat(16));
                SurfaceCutoutGuideOverlay.capture(entity, "model", vertices, () -> vertices, 0, elements, Integer.BYTES,
                        GL_UNSIGNED_INT, materials, meshes, count, (material, alpha) -> alpha, matrix, matrix);
            }
            assertEquals(0, glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING));
            assertEquals(0, glGetInteger(GL_VERTEX_ARRAY_BINDING));
            assertEquals(GL_NO_ERROR, glGetError());
        }

        @Override
        public void close() {
            glDeleteBuffers(vertices);
            glDeleteBuffers(elements);
        }
    }
}
