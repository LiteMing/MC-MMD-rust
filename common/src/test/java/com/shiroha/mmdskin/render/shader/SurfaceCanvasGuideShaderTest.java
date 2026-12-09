package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCutoutGuideApi;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;
import static org.mockito.Mockito.when;

/** Shift-held cleaning guide: the mending overlay outlines canvas marks still on the model. */
class SurfaceCanvasGuideShaderTest {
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
        window = glfwCreateWindow(SIZE, SIZE, "Surface canvas guide test", 0, 0);
        assumeTrue(window != 0, "An OpenGL 3.3 context is required");
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        glViewport(0, 0, SIZE, SIZE);
    }

    @AfterEach
    void release() {
        SurfaceCutoutGuideOverlay.release();
        SurfaceCanvasClient.clear();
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
    void outlinesOnlyTheRequestedCanvasChannelsWhereMarksRemain() {
        UUID id = UUID.randomUUID();
        Entity entity = SurfaceCutoutGuideApiTest.entity(true);
        when(entity.getUUID()).thenReturn(id);
        CompoundTag snapshot = new CompoundTag();
        ListTag strokes = new ListTag();
        CompoundTag paint = new CompoundTag();
        paint.putString("m", "skin");
        paint.putInt("c", 16);
        strokes.add(paint);
        snapshot.put("strokes", strokes);
        SurfaceCanvasClient.receiveFullSync(id, "model", snapshot);
        int texture = SurfaceCanvasClient.texture(id, "model", "skin");
        // Paint on the left half of the material (u < 0.5) on both side layers.
        var texels = BufferUtils.createByteBuffer(512 * 512 * 4);
        for (int y = 0; y < 512; y++) for (int x = 0; x < 512; x++) {
            byte a = (byte) (x < 256 ? 255 : 0);
            texels.put(a).put((byte) 0).put((byte) 0).put(a);
        }
        texels.flip();
        glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
        for (int layer = 2; layer <= 3; layer++)
            glTexSubImage3D(GL_TEXTURE_2D_ARRAY, 0, 0, 0, layer, 512, 512, 1, GL_RGBA, GL_UNSIGNED_BYTE, texels);
        glBindTexture(GL_TEXTURE_2D_ARRAY, 0);
        glDepthFunc(GL_LESS);

        try (var mesh = new Mesh()) {
            assertTrue(SurfaceCutoutGuideApi.setCanvasGuide(entity, "model", 1 | 2));
            mesh.capture(entity);
            composite();
            assertBlue(16, 32, 0); // Dirt and blood requested; the paint is not outlined.

            assertTrue(SurfaceCutoutGuideApi.setCanvasGuide(entity, "model", 16));
            mesh.capture(entity);
            composite();
            assertBlue(16, 32, 36); // Fill over the painted half.
            assertBlue(4, 32, 235); // Edge at the quad border.
            assertBlue(48, 32, 0); // The clean half stays clear.
            assertBlue(31, 32, 235); // Edge where the paint ends.

            assertTrue(SurfaceCutoutGuideApi.setCanvasGuide(entity, "model", 0));
            mesh.capture(entity);
            composite();
            assertBlue(16, 32, 0);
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

    /** One quad covering x -0.9..0.9 with u running 0..1 across it. */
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
            try (var stack = MemoryStack.stackPush()) {
                var matrix = new Matrix4f().get(stack.mallocFloat(16));
                SurfaceCutoutGuideOverlay.capture(entity, "model", vertices, () -> vertices, uvs, elements, Integer.BYTES,
                        GL_UNSIGNED_INT, materials, meshes, 1, (material, alpha) -> alpha, matrix, matrix);
            }
            assertEquals(0, glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING));
            assertEquals(GL_NO_ERROR, glGetError());
        }

        @Override
        public void close() {
            glDeleteBuffers(vertices);
            glDeleteBuffers(uvs);
            glDeleteBuffers(elements);
        }
    }
}
