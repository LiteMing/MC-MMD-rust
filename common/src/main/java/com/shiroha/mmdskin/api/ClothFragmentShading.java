package com.shiroha.mmdskin.api;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Vertex data for fragment draws. Without a shader pack the toon light is baked into vertex color; with one the
 * pack's entity program lights the fragment from its lightmap coordinate and normal, so color carries no light.
 */
final class ClothFragmentShading {
    enum Lighting { BAKED, SHADER }

    private ClothFragmentShading() {}

    static Lighting lighting(boolean shaderPack) {
        return shaderPack ? Lighting.SHADER : Lighting.BAKED;
    }

    /** Fragment-local position curled around the local Z axis by {@code bend}. */
    static Vector3f bend(Vector3f position, float bend) {
        if (Math.abs(bend) <= 0.0001f) return new Vector3f(position);
        double angle = position.x * bend;
        return new Vector3f((float) (Math.sin(angle) / bend), position.y,
                position.z + (float) ((1 - Math.cos(angle)) / bend));
    }

    /** Unit face normal of a triangle after {@code matrix}, in the matrix's output space; +Y when degenerate. */
    static Vector3f normal(Matrix4f matrix, Vector3f a, Vector3f b, Vector3f c) {
        var pa = matrix.transformPosition(new Vector3f(a));
        var ab = matrix.transformPosition(new Vector3f(b)).sub(pa);
        var ac = matrix.transformPosition(new Vector3f(c)).sub(pa);
        var n = ab.cross(ac);
        float length = n.length();
        return length > 1e-12f && Float.isFinite(length) ? n.div(length) : new Vector3f(0, 1, 0);
    }
}
