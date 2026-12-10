package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCutoutGuideApi;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.surface.Decal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.ListTag;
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
import static org.mockito.Mockito.when;

/** Decal guide: the mending overlay outlines selected decals where the colour pass draws them. */
class SurfaceCutoutGuideDecalShaderTest {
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
        window = glfwCreateWindow(SIZE, SIZE, "Surface decal guide test", 0, 0);
        assumeTrue(window != 0, "An OpenGL 3.3 context is required");
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        glViewport(0, 0, SIZE, SIZE);
    }

    @AfterEach
    void release() {
        SurfaceCutoutGuideOverlay.release();
        SurfaceCanvasClient.clear();
        SurfaceDecalGrid.clear();
    }

    @AfterAll
    static void destroyContext() {
        if (window != 0) {
            GL.setCapabilities(null);
            glfwDestroyWindow(window);
        }
        if (glfwReady) glfwTerminate();
    }

    private static Decal puncture(double x, int seed, float[] normal) {
        return new Decal("skin", 4, x, 0, 0, .3, .3, .3, 0x9e1824, 1, 0, seed, normal, null, null, 0, null, null, 0);
    }

    private static boolean decalGuide(Entity entity, int styles, int[] seeds, int[] active) {
        return SurfaceCutoutGuideApi.setSurfaceGuide(entity, "model", null, null, 0, styles, seeds, null, null, active);
    }

    @Test
    void outlinesOnlyTheSelectedDecalsByTheirDrawnCoverage() {
        UUID id = UUID.randomUUID();
        Entity entity = SurfaceCutoutGuideApiTest.entity(true);
        when(entity.getUUID()).thenReturn(id);
        ListTag decals = new ListTag();
        decals.add(puncture(-.45, 13, null).toTag());
        decals.add(puncture(.45, 26, new float[]{0, 0, 1}).toTag());
        // A band along y = 0.6 whose seed is the first puncture's: only its style tells them apart.
        decals.add(new Decal("skin", Decal.STRIP, 0, 0, 0, 0, 0, 0, 0xffffff, 1, 0, 13, null,
                new float[]{-.8f, .6f, 0, .8f, .6f, 0}, new float[]{0, 0, 1, 0, 0, 1}, .1, null, null, 0).toTag());
        SurfaceCanvasClient.receiveSetDecals(id, "model", decals);
        glDepthFunc(GL_LESS);
        int punctures = 1 << 4, strips = 1 << Decal.STRIP;

        try (var mesh = new Mesh()) {
            assertTrue(decalGuide(entity, punctures, new int[]{13}, null));
            mesh.capture(entity);
            composite();
            // A puncture is drawn (alpha >= 0.05) out to 0.866 of its radius: 0.26 rest units, 8.3 px around x = 17.6.
            assertBlue(17, 32, 36); // Fill over the selected puncture's core.
            assertBlue(13, 32, 36); // Fill over its rim.
            assertBlue(10, 32, 235); // Edge where the drawn rim ends.
            assertBlue(6, 32, 0); // Outside what is drawn.
            assertBlue(46, 32, 0); // The other puncture is not selected.
            assertBlue(32, 51, 0); // Nor is the band that shares the seed.

            assertTrue(decalGuide(entity, punctures, null, new int[]{26}));
            mesh.capture(entity);
            composite();
            assertBlue(17, 32, 36); // Every puncture without a seed list.
            assertBlue(46, 32, 61); // Active fill on the one with a surface frame.
            assertBlue(32, 51, 0);

            assertTrue(decalGuide(entity, strips, new int[]{13}, null));
            mesh.capture(entity);
            composite();
            assertBlue(32, 51, 36); // The band, by its own coverage.
            assertBlue(32, 58, 0); // Beyond its half width (0.1 rest units, 3.2 px).
            assertBlue(17, 32, 0);

            // One selection of several kinds: the decal on top of a guided material keeps its own outline.
            assertTrue(SurfaceCutoutGuideApi.setSurfaceGuide(entity, "model", null, new String[]{"skin"}, 0,
                    punctures, new int[]{13}, null, null, new int[]{13}));
            mesh.capture(entity);
            composite();
            assertBlue(17, 32, 61); // Active decal fill.
            assertBlue(10, 32, 255); // Its edge against the material's own fill.
            assertBlue(46, 32, 36); // The material fill elsewhere.

            assertTrue(decalGuide(entity, punctures, new int[0], null));
            mesh.capture(entity);
            composite();
            assertBlue(17, 32, 0);
            assertNull(SurfaceCutoutGuideOverlay.selectionFor(entity, "model"));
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
            assertEquals(expected, Byte.toUnsignedInt(rgba.get(2)), 3, "Blue at (" + x + ", " + y + ")");
        }
    }

    /** One quad covering x, y -0.9..0.9 whose rest positions are its positions. */
    private static final class Mesh implements AutoCloseable {
        private final int vertices = glGenBuffers(), uvs = glGenBuffers(), elements = glGenBuffers();
        private final ModelMaterial[] materials = {new ModelMaterial()};
        private final ByteBuffer meshes = ByteBuffer.allocate(20).order(ByteOrder.nativeOrder());

        Mesh() {
            materials[0].name = "skin";
            meshes.putInt(0).putInt(0).putInt(6).putFloat(1).put((byte) 1).put((byte) 0).putShort((short) 0);
            glBindBuffer(GL_ARRAY_BUFFER, vertices);
            glBufferData(GL_ARRAY_BUFFER, new float[]{-.9f, -.9f, 0, .9f, -.9f, 0, .9f, .9f, 0, -.9f, .9f, 0}, GL_STATIC_DRAW);
            glBindBuffer(GL_ARRAY_BUFFER, uvs);
            glBufferData(GL_ARRAY_BUFFER, new float[]{0, 0, 1, 0, 1, 1, 0, 1}, GL_STATIC_DRAW);
            glBindBuffer(GL_ARRAY_BUFFER, elements);
            glBufferData(GL_ARRAY_BUFFER, new int[]{0, 1, 2, 0, 2, 3}, GL_STATIC_DRAW);
            glBindBuffer(GL_ARRAY_BUFFER, 0);
        }

        void capture(Entity entity) {
            glActiveTexture(GL_TEXTURE0 + SurfaceCutoutGuideOverlay.DECAL_DATA_UNIT);
            glBindTexture(GL_TEXTURE_2D, 0);
            glActiveTexture(GL_TEXTURE0);
            try (var stack = MemoryStack.stackPush()) {
                var matrix = new Matrix4f().get(stack.mallocFloat(16));
                SurfaceCutoutGuideOverlay.capture(entity, "model", vertices, () -> vertices, uvs, elements, Integer.BYTES,
                        GL_UNSIGNED_INT, materials, meshes, 1, (material, alpha) -> alpha, matrix, matrix);
            }
            assertEquals(0, glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING));
            assertEquals(GL_NO_ERROR, glGetError());
            // The guide puts back what its decal units held.
            glActiveTexture(GL_TEXTURE0 + SurfaceCutoutGuideOverlay.DECAL_DATA_UNIT);
            assertEquals(0, glGetInteger(GL_TEXTURE_BINDING_2D));
            glActiveTexture(GL_TEXTURE0);
        }

        @Override
        public void close() {
            glDeleteBuffers(vertices);
            glDeleteBuffers(uvs);
            glDeleteBuffers(elements);
        }
    }
}
