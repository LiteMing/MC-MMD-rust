package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.render.shader.SurfaceShaderSource;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SurfaceCutoutShaderTest {
    @Test void toonAndIrisExpandCanvasIncludeWithoutLegacyOverlayUniforms() {
        for (String resource : new String[]{"toon_main_body.frag.glsl", "iris_entity_material.glsl"}) {
            String source = SurfaceShaderSource.load(resource);
            assertTrue(source.contains("uniform sampler2DArray mmdSurfaceCanvas"), resource);
            assertTrue(source.contains("vec3 mmdSurfaceCanvasColor("), resource);
            assertFalse(source.contains("MMD_SURFACE_CANVAS"), resource);
            assertFalse(source.contains("mmdPatchCount"), resource);
            assertFalse(source.contains("mmdSurfaceNormal"), resource);
        }
    }

    @Test void stampShaderStagesUseCore330() throws Exception {
        String geometry = read("surface_canvas_stamp.geom.glsl");
        String fragment = read("surface_canvas_stamp.frag.glsl");
        assertTrue(geometry.contains("emitTriangle(vec2(-1.0, 0.0)"));
        assertTrue(geometry.contains("emitTriangle(vec2(0.0, -1.0)"));
        assertFalse(geometry.contains("gl_Layer"));
        assertFalse(geometry.contains("uniform int uLayer"));
        assertTrue(geometry.contains("uGutterPass"));
        assertTrue(geometry.contains("1.5 / 512.0"));
        String canvas = SurfaceShaderSource.load("surface_canvas.glsl");
        assertTrue(canvas.contains("mmdSmoothCanvasUv"));
        assertTrue(canvas.contains("fwidth("));
        assertFalse(fragment.contains("uniform float uGutterPass"));
        assertFalse(fragment.contains("if (uGutterPass"));
        assertTrue(fragment.contains("/* MMD_SURFACE_NOISE */"));
        assertTrue(fragment.contains("vec3 delta = (canvasRest - strokeA) / radii"));
        assertTrue(fragment.contains("uniform vec3 uDecalRadii"));
        assertTrue(fragment.contains("uniform float uDecalJagged"));
        assertTrue(fragment.contains("canvasRest.x > 0.08"));
        assertTrue(fragment.contains("canvasRest.x < -0.08"));
        assertTrue(SurfaceShaderSource.load("surface_canvas.glsl").contains("uniform sampler2DArray mmdSurfaceCanvas"));
        for (String resource : new String[]{com.shiroha.mmdskin.render.shader.SurfaceCanvasStamper.VERTEX_SHADER, com.shiroha.mmdskin.render.shader.SurfaceCanvasStamper.GEOMETRY_SHADER, com.shiroha.mmdskin.render.shader.SurfaceCanvasStamper.FRAGMENT_SHADER}) {
            String source = SurfaceShaderSource.load(resource);
            assertTrue(source.startsWith("#version 330 core"), resource);
            assertFalse(source.contains("glTexStorage"), resource);
            assertFalse(source.contains("glVertexAttribFormat"), resource);
        }
        assertTrue(SurfaceShaderSource.load("surface_canvas_stamp.frag.glsl").contains("float mmdSurfaceNoise(vec3 p)"));
    }

    private String read(String resource) throws Exception {
        try (InputStream input = getClass().getClassLoader().getResourceAsStream("assets/mmdskin/shader/" + resource)) {
            assertNotNull(input, resource);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
