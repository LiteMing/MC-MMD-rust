package com.shiroha.mmdskin.render.shader;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

class ToonSamplerShaderTest {
    @Test
    void canvasAndMaterialSamplersAreInitializedOnTheirOwnProgram() {
        assumeTrue(glfwInit());
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        long window = glfwCreateWindow(32, 32, "Toon sampler validation", 0, 0);
        try {
            assumeTrue(window != 0);
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            ToonShaderCpu shader = new ToonShaderCpu();
            assertTrue(shader.init());
            assertEquals(0, glGetInteger(GL_CURRENT_PROGRAM));
            assertEquals(GL_NO_ERROR, glGetError());
            int program = shader.mainProgram;
            glUseProgram(program);
            int canvas = glGetUniformLocation(program, "mmdSurfaceCanvas");
            assertTrue(canvas >= 0);
            assertEquals(SurfaceCanvasBindings.TOON_TEXTURE_UNIT, glGetUniformi(program, canvas));
            assertEquals(7, glGetUniformi(program, glGetUniformLocation(program, "mmdNormalMap")));
            prepareTriangle(program);
            // The driver can accept conflicting sampler types until both targets have storage.
            glActiveTexture(GL_TEXTURE0 + glGetUniformi(program, canvas));
            glBindTexture(GL_TEXTURE_2D_ARRAY, glGenTextures());
            glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, GL_RGBA8, 1, 1, 6, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
            glBindTexture(GL_TEXTURE_2D, glGenTextures());
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
            glActiveTexture(GL_TEXTURE0);
            assertEquals(255, drawAlpha());
            glValidateProgram(program);
            assertEquals(GL_TRUE, glGetProgrami(program, GL_VALIDATE_STATUS), glGetProgramInfoLog(program));

            assertEquals(GL_NO_ERROR, glGetError());
            glUseProgram(0);
            shader.cleanup();
        } finally {
            if (window != 0) {
                GL.setCapabilities(null);
                glfwDestroyWindow(window);
            }
            glfwTerminate();
        }
    }

    private static void prepareTriangle(int program) {
        glBindVertexArray(glGenVertexArrays());
        glBindBuffer(GL_ARRAY_BUFFER, glGenBuffers());
        glBufferData(GL_ARRAY_BUFFER, new float[]{-1,-1,-.5f, 3,-1,-.5f, -1,3,-.5f}, GL_STATIC_DRAW);
        glEnableVertexAttribArray(0);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 0, 0L);
        glVertexAttrib3f(1, 0, 0, 1);
        float[] identity = {1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1};
        glUniformMatrix4fv(glGetUniformLocation(program, "ProjMat"), false, identity);
        glUniformMatrix4fv(glGetUniformLocation(program, "ModelViewMat"), false, identity);
        glUniform3f(glGetUniformLocation(program, "LightDir"), 0, 0, 1);
        glUniform3f(glGetUniformLocation(program, "CameraFadeParams"), 0, 0, 1);
        glUniform1f(glGetUniformLocation(program, "MaterialAlpha"), 1);
        glViewport(0, 0, 32, 32);
    }

    private static int drawAlpha() {
        glClearColor(0, 0, 0, 0);
        glClear(GL_COLOR_BUFFER_BIT);
        glDrawArrays(GL_TRIANGLES, 0, 3);
        var pixel = org.lwjgl.BufferUtils.createByteBuffer(4);
        glReadPixels(16, 16, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
        return Byte.toUnsignedInt(pixel.get(3));
    }
}
