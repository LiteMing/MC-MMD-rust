package com.shiroha.mmdskin.compat.iris;

import com.shiroha.mmdskin.render.shader.ShaderCompiler;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

/** A shader pack's entity shadow program receives the grid cutout, and its samplers never default to a mixed type. */
class IrisShadowCutoutPatchTest {
    private static long window;
    private static boolean glfwReady;
    private static final String JSON = "{\"vertex\": \"shadow_entities_cutout\", \"fragment\": \"shadow_entities_cutout\"}";
    private static final String VERTEX = """
            #version 330 core
            in vec3 iris_Position;
            void main() { gl_Position = vec4(iris_Position, 1.0); }
            """;
    private static final String FRAGMENT = """
            #version 330 core
            uniform sampler2D gtexture;
            uniform sampler2DShadow shadowtex0;
            in vec2 texcoord;
            out vec4 color;
            void main() { color = texture(gtexture, texcoord) * texture(shadowtex0, vec3(texcoord, 0.5)); }
            """;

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
        window = glfwCreateWindow(16, 16, "Iris shadow cutout patch test", 0, 0);
        assumeTrue(window != 0, "An OpenGL 3.3 context is required");
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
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
    void shadowProgramGetsTheGridAndLinks() {
        var sources = IrisEntityShaderPatch.patch(JSON, VERTEX, FRAGMENT);
        assertNotNull(sources);
        assertTrue(sources.fragment().contains("#define MMD_CUTOUT_GRID"));
        assertTrue(sources.fragment().contains("mmdCutoutGridOn != 0"));
        int program = ShaderCompiler.compileRenderProgram(sources.vertex(), sources.fragment(), "patched shadow");
        assertNotEquals(0, program);
        try {
            int grid = glGetUniformLocation(program, "mmdCutoutGrid");
            int table = glGetUniformLocation(program, "mmdCutoutTable");
            assertTrue(grid >= 0 && table >= 0);
            // Both grid samplers are sampler2D like the pack's own default-unit samplers.
            assertEquals(0, glGetUniformi(program, grid));
            assertTrue(glGetAttribLocation(program, "mmdShadowReference") >= 0);
        } finally {
            glDeleteProgram(program);
        }
    }
}
