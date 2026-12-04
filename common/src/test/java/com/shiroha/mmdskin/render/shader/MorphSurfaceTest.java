package com.shiroha.mmdskin.render.shader;

import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MorphSurfaceTest {
    @Test
    void picksSkinnedTriangleWithPerspectiveAndFlipsScreenY() {
        var clip = new Matrix4f().perspective(1.1f, 1.5f, .1f, 100f);
        Vector4f[] vertices = {new Vector4f(-1, 0, -2, 1), new Vector4f(1, 0, -3, 1), new Vector4f(0, 2, -4, 1)};
        for (var v : vertices) clip.transform(v);
        var hit = new Vector4f(vertices[0]).mul(.2f).fma(.3f, vertices[1]).fma(.5f, vertices[2]);
        var surface = MorphSurface.intersect(10, clip, vertices, hit.x / hit.w, hit.y / hit.w);
        assertNotNull(surface);
        assertEquals(.2f, surface.barycentric().x, .0001f);
        assertEquals(.5f, surface.barycentric().z, .0001f);
        assertTrue(surface.screenTangent(0, 1, 0, 800, 600).y < 0);
        assertNull(MorphSurface.intersect(10, clip, new Vector4f[]{hit,hit,hit}, 0, 0));
    }
}
