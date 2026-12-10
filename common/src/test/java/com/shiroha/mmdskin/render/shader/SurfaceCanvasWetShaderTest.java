package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.material.SubMeshSpan;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

class SurfaceCanvasWetShaderTest {
    @Test void wetStampFadesWithoutTouchingThePigmentLayer() {
        assumeTrue(glfwInit());
        long window = 0;
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            window = glfwCreateWindow(32, 32, "Surface canvas", 0, 0);
            assumeTrue(window != 0);
            glfwMakeContextCurrent(window);
            GL.createCapabilities();

            int vao = glGenVertexArrays();
            glBindVertexArray(vao);
            int rest = glGenBuffers(), uv = glGenBuffers(), indices = glGenBuffers(), texture = glGenTextures();
            glBindBuffer(GL_ARRAY_BUFFER, rest);
            glBufferData(GL_ARRAY_BUFFER, new float[]{.5f, 0, 0, .5f, 1, 0, .5f, 0, 1}, GL_STATIC_DRAW);
            glBindBuffer(GL_ARRAY_BUFFER, uv);
            glBufferData(GL_ARRAY_BUFFER, new float[]{.1f, .1f, .9f, .1f, .1f, .9f}, GL_STATIC_DRAW);
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices);
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, new int[]{0, 1, 2}, GL_STATIC_DRAW);
            glBindTexture(GL_TEXTURE_2D_ARRAY, texture);
            glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_RGBA8, 512, 512, 6, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
            SurfaceCanvasStamper.clearLayers(texture, 0, 6);

            ModelMaterial material = new ModelMaterial();
            material.name = "coat";
            CompoundTag stroke = new CompoundTag();
            stroke.putInt("c", 16);
            stroke.putInt("b", 5);
            stroke.putDouble("ax", .5);
            stroke.putDouble("bx", .5);
            stroke.putDouble("ay", .25);
            stroke.putDouble("by", .25);
            stroke.putDouble("az", .25);
            stroke.putDouble("bz", .25);
            stroke.putDouble("r", .36);
            stroke.putDouble("s", .08);
            stroke.putInt("rgb", 0xed691a);
            var spans = List.of(new SubMeshSpan(0, 0, 3));
            var materials = new ModelMaterial[]{material};
            SurfaceCanvasStamper.stamp(texture, "coat", materials, spans, rest, uv, indices, GL_UNSIGNED_INT, 4, stroke, false);
            stroke.putInt("op", 5);
            stroke.putDouble("s", .56);
            SurfaceCanvasStamper.stamp(texture, "coat", materials, spans, rest, uv, indices, GL_UNSIGNED_INT, 4, stroke, false);
            int pigment = alpha(texture, 3);
            // Unregistered canvases keep the split layout: wet film group 2, side 1 (rest x > 0) is layer 5.
            int wet = alpha(texture, 5);
            assertTrue(pigment > 0);
            assertTrue(wet > pigment);
            SurfaceCanvasStamper.decayWet(texture, .5f);
            assertEquals(pigment, alpha(texture, 3));
            assertEquals(wet / 2f, alpha(texture, 5), 1);
            assertEquals(GL_NO_ERROR, glGetError());
        } finally {
            if (window != 0) {
                SurfaceCanvasStamper.dispose();
                GL.setCapabilities(null);
                glfwDestroyWindow(window);
            }
            glfwTerminate();
        }
    }

    private static int alpha(int texture, int layer) {
        int fbo = glGenFramebuffers();
        glBindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
        glFramebufferTextureLayer(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, texture, 0, layer);
        try (var memory = MemoryStack.stackPush()) {
            var rgba = memory.malloc(4);
            glReadPixels(153, 153, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            return Byte.toUnsignedInt(rgba.get(3));
        } finally {
            glDeleteFramebuffers(fbo);
        }
    }
}
