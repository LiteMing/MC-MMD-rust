package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.render.shader.SurfaceShaderSource;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SurfaceCutoutShaderTest {
    private static final Pattern MARKER = Pattern.compile("/\\* MMD_[A-Z_]+ \\*/");
    private static final Pattern UNIFORM = Pattern.compile(
            "(?m)^uniform (\\w+) \\w+(?:\\[(\\d+)])?;");

    @Test
    void injectsTheSameCutoutInTheToonBodyOutlineAndIrisMaterial() {
        String body = verify("toon_main_body.frag.glsl", 877);
        String outline = verify("toon_outline_body.frag.glsl", 254);
        String iris = verify("iris_entity_material.glsl", 870);
        String shadow = verify("iris_entity_shadow_cutout.glsl", 241);
        assertTrue(body.contains("if (mmdSurfaceCutout(rainAnchor, texColor.rgb)) discard;"));
        assertTrue(outline.contains("mmdSurfaceCutout(rainAnchor, edge)) discard;"));
        assertTrue(SurfaceShaderSource.load("toon_outline_body.vert.glsl").contains("rainAnchor = RainReference;"));
        assertTrue(iris.contains("mmdSurfaceCutout(mmdRainData.xyz, edge.rgb)) discard;"));
        assertTrue(iris.contains("mmdSurfaceCutout(mmdRainData.xyz, color.rgb)) discard;"));
        assertTrue(shadow.contains("mmdSurfaceCutout(mmdShadowRest, albedo)) discard;"));
    }

    private static String verify(String resource, int expectedComponents) {
        String source = SurfaceShaderSource.load(resource);
        assertFalse(MARKER.matcher(source).find(), resource);
        assertEquals(1, source.split("bool mmdSurfaceCutout", -1).length - 1);
        assertEquals(1, source.split("float mmdPatchNoise", -1).length - 1);
        assertTrue(source.contains("uniform int mmdCutoutCount;"));
        for (String uniform : new String[]{"mmdCutoutCenter", "mmdCutoutShape", "mmdCutoutEdge"}) {
            assertTrue(source.contains(uniform + "[" + SurfaceCutoutApi.LIMIT + "]"));
        }
        int components = UNIFORM.matcher(source).results().mapToInt(uniform -> {
            int width = switch (uniform.group(1)) {
                case "vec2", "ivec2" -> 2;
                case "vec3" -> 3;
                case "vec4" -> 4;
                case "mat3" -> 9;
                default -> 1;
            };
            return width * (uniform.group(2) == null ? 1 : Integer.parseInt(uniform.group(2)));
        }).sum();
        assertEquals(expectedComponents, components, resource);
        assertTrue(components < 1024);
        return source;
    }
}

