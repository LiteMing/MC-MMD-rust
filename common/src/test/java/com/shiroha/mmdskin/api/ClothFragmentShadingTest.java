package com.shiroha.mmdskin.api;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClothFragmentShadingTest {
    @Test
    void shaderPackSelectsShaderLighting() {
        assertEquals(ClothFragmentShading.Lighting.SHADER, ClothFragmentShading.lighting(true));
    }

    @Test
    void withoutShaderPackBakesToonLight() {
        assertEquals(ClothFragmentShading.Lighting.BAKED, ClothFragmentShading.lighting(false));
    }

    @Test
    void flatFragmentKeepsPosition() {
        var p = ClothFragmentShading.bend(new Vector3f(0.2f, 0.1f, -0.3f), 0);
        assertEquals(new Vector3f(0.2f, 0.1f, -0.3f), p);
    }

    @Test
    void bendCurlsAlongArcAndPreservesArcLength() {
        float bend = 1.5f;
        var p = ClothFragmentShading.bend(new Vector3f(0.4f, 0.1f, 0), bend);
        float radius = 1 / bend;
        assertEquals(radius, (float) Math.hypot(p.x, p.z - radius), 1e-5f);
        assertEquals(0.4f, radius * (float) Math.atan2(p.x, radius - p.z), 1e-5f);
        assertEquals(0.1f, p.y, 1e-6f);
    }

    @Test
    void normalFollowsSpinAndWinding() {
        var a = new Vector3f(0, 0, 0);
        var b = new Vector3f(1, 0, 0);
        var c = new Vector3f(0, 1, 0);
        assertNear(new Vector3f(0, 0, 1), ClothFragmentShading.normal(new Matrix4f(), a, b, c));
        assertNear(new Vector3f(0, 0, -1), ClothFragmentShading.normal(new Matrix4f(), a, c, b));
        var spun = new Matrix4f().translate(5, -2, 3).rotateY((float) Math.PI / 2).scale(0.1f);
        assertNear(new Vector3f(1, 0, 0), ClothFragmentShading.normal(spun, a, b, c));
    }

    @Test
    void degenerateTriangleGetsUpNormal() {
        var p = new Vector3f(1, 1, 1);
        assertNear(new Vector3f(0, 1, 0), ClothFragmentShading.normal(new Matrix4f(), p, p, p));
    }

    private static void assertNear(Vector3f expected, Vector3f actual) {
        assertEquals(expected.x, actual.x, 1e-5f);
        assertEquals(expected.y, actual.y, 1e-5f);
        assertEquals(expected.z, actual.z, 1e-5f);
    }
}
