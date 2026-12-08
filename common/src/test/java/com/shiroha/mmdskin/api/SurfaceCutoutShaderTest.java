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
        String overlay = SurfaceShaderSource.load("toon_main_body.frag.glsl");
        String body = verify("toon_main_body.frag.glsl", 941, true);
        String outline = verify("toon_outline_body.frag.glsl", 254, false);
        String iris = verify("iris_entity_material.glsl", 934, true);
        String shadow = verify("iris_entity_shadow_cutout.glsl", 241, false);
        assertTrue(body.contains("if (mmdSurfaceCutout(rainAnchor, texColor.rgb)) discard;"));
        assertTrue(body.contains("mmdSurfaceNormal(shadingNormal, viewPos, rainAnchor)"));
        assertTrue(body.contains("vec3 baseNormal = normal;"));
        assertTrue(body.contains("mmdMappedNormal(baseNormal, viewPos, texCoord0)"));
        assertFalse(body.contains("mmdMappedNormal(normal, viewPos, texCoord0)"));
        assertTrue(body.contains("mmdSurfaceNormal(detailNormal, viewPos, rainAnchor)"));
        assertTrue(outline.contains("mmdSurfaceCutout(rainAnchor, edge)) discard;"));
        assertTrue(SurfaceShaderSource.load("toon_outline_body.vert.glsl").contains("rainAnchor = RainReference;"));
        assertTrue(iris.contains("mmdSurfaceCutout(mmdRainData.xyz, edge.rgb)) discard;"));
        assertTrue(iris.contains("mmdSurfaceCutout(mmdRainData.xyz, color.rgb)) discard;"));
        assertTrue(iris.contains("mmdSurfaceNormal(shadingNormal, mmdViewPosition, mmdRainData.xyz)"));
        assertTrue(iris.contains("vec3 mmdBaseNormal = normal;"));
        assertTrue(iris.contains("mmdMappedNormal(mmdBaseNormal, mmdViewPosition, mmdMaterialUv)"));
        assertFalse(iris.contains("mmdMappedNormal(normal, mmdViewPosition, mmdMaterialUv)"));
        assertTrue(iris.contains("mmdSurfaceNormal(mmdDetailNormal, mmdViewPosition, mmdRainData.xyz)"));
        assertTrue(shadow.contains("mmdSurfaceCutout(mmdShadowRest, albedo)) discard;"));
        assertTrue(overlay.contains("vec3 mmdSurfaceColor(vec3 albedo, vec3 rest)"));
        assertTrue(overlay.contains("vec3 mmdSurfaceNormal(vec3 normal, vec3 viewPos, vec3 rest)"));
        assertTrue(overlay.contains("const int STYLE_BANDAGE = 6;"));
        assertTrue(overlay.contains("int style = int(floor(mmdPatchDetail[i].z + 0.5));"));
        assertFalse(overlay.contains("abs(sin((delta.x*0.82+delta.y*0.57)*34.0"));
    }

    private static String verify(String resource, int expectedComponents, boolean overlay) {
        String source = SurfaceShaderSource.load(resource);
        assertFalse(MARKER.matcher(source).find(), resource);
        assertEquals(1, source.split("bool mmdSurfaceCutout", -1).length - 1);
        assertEquals(1, source.split("float mmdPatchNoise", -1).length - 1);
        assertTrue(source.contains("uniform int mmdCutoutCount;"));
        if (overlay) {
            assertTrue(source.contains("uniform vec4 mmdPatchDetail[" + SurfaceOverlayApi.LIMIT + "]"), resource);
            assertTrue(source.contains("vec3 mmdSurfaceNormal("));
        } else {
            assertFalse(source.contains("uniform vec4 mmdPatchDetail[" + SurfaceOverlayApi.LIMIT + "]"), resource);
        }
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

