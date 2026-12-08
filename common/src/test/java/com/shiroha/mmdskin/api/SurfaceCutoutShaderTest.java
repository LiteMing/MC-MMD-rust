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
        for (String resource : new String[]{"surface_canvas_stamp.vert.glsl", "surface_canvas_stamp.geom.glsl", "surface_canvas_stamp.frag.glsl"}) {
            try (InputStream input = getClass().getClassLoader().getResourceAsStream("assets/mmdskin/shader/" + resource)) {
                assertNotNull(input, resource);
                String source = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(source.startsWith("#version 330 core"), resource);
                assertFalse(source.contains("glTexStorage"), resource);
                assertFalse(source.contains("glVertexAttribFormat"), resource);
            }
        }
    }
}
