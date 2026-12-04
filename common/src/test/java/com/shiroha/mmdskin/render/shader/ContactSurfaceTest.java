package com.shiroha.mmdskin.render.shader;

import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ContactSurfaceTest {
    @Test void tracksTheSameSpotOnDeformingGeometryIndependentlyOfTheCamera() {
        var clip = new Matrix4f().ortho(-10, 10, -10, 10, -10, 10).translate(1, 2, 0);
        var vertices = new Vector4f[]{new Vector4f(0,0,0,1), new Vector4f(4,0,0,1), new Vector4f(0,4,0,1)};
        var projected = new Vector4f[3];
        for (int i = 0; i < 3; i++) projected[i] = clip.transform(new Vector4f(vertices[i]));
        var hit = MorphSurface.intersect(1L, clip, projected, .2f, .3f);
        assertNotNull(hit);
        assertEquals(1f, hit.modelPosition().x, 1e-5);
        assertEquals(1f, hit.modelPosition().y, 1e-5);
        vertices[2].z = 2f;
        var moved = MorphSurface.interpolate(vertices, hit.barycentric());
        assertEquals(1f, moved.x, 1e-5);
        assertEquals(1f, moved.y, 1e-5);
        assertEquals(.5f, moved.z, 1e-5);
    }
}
