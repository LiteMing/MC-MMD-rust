package com.shiroha.mmdskin.render.shader;

import java.nio.FloatBuffer;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.opengl.GL33C.*;

/** Geometry from the same index and skinned position buffers that supplied the visible pixel. */
public record MorphSurface(long model, float depth, Vector3f barycentric, Matrix4f clipFromModel, Vector4f clipPoint) {
    static MorphSurface read(long model, int first, int indexSize, int positions, FloatBuffer projection,
                             FloatBuffer view, float x, float y, MemoryStack stack) {
        var indices = stack.malloc(indexSize * 3);
        glGetBufferSubData(GL_ELEMENT_ARRAY_BUFFER, (long) first * indexSize, indices);
        glBindBuffer(GL_ARRAY_BUFFER, positions);
        Matrix4f clip = new Matrix4f().set(0, projection).mul(new Matrix4f().set(0, view));
        Vector4f[] corners = new Vector4f[3];
        var xyz = stack.mallocFloat(3);
        for (int i = 0; i < 3; i++) {
            long vertex = switch (indexSize) {
                case 1 -> Byte.toUnsignedInt(indices.get(i));
                case 2 -> Short.toUnsignedInt(indices.getShort(i * 2));
                case 4 -> Integer.toUnsignedLong(indices.getInt(i * 4));
                default -> throw new IllegalArgumentException("Unsupported mesh index size " + indexSize);
            };
            glGetBufferSubData(GL_ARRAY_BUFFER, vertex * 12L, xyz);
            corners[i] = clip.transform(new Vector4f(xyz.get(0), xyz.get(1), xyz.get(2), 1));
        }
        return intersect(model, clip, corners, x, y);
    }

    static MorphSurface intersect(long model, Matrix4f clip, Vector4f[] corners, float x, float y) {
        // Solve (clip.x - x*w, clip.y - y*w) = 0. The weights are perspective correct.
        Vector2f[] v = new Vector2f[3];
        for (int i = 0; i < 3; i++) {
            var p = corners[i];
            v[i] = new Vector2f(p.x - x * p.w, p.y - y * p.w);
        }
        Vector3f bary = new Vector3f(cross(v[1], v[2]), cross(v[2], v[0]), cross(v[0], v[1]));
        float total = bary.x + bary.y + bary.z;
        if (Math.abs(total) < 1e-14f) return null;
        bary.div(total).max(new Vector3f());
        bary.div(bary.x + bary.y + bary.z);
        Vector4f point = new Vector4f(corners[0]).mul(bary.x).fma(bary.y, corners[1]).fma(bary.z, corners[2]);
        if (!point.isFinite() || point.w <= 1e-6f) return null;
        return new MorphSurface(model, point.w, bary, clip, point);
    }

    private static float cross(Vector2f a, Vector2f b) { return a.x * b.y - a.y * b.x; }

    public Vector2f screenTangent(float x, float y, float z, int width, int height) {
        var d = clipFromModel.transform(new Vector4f(x, y, z, 0));
        float w = clipPoint.w;
        return new Vector2f((d.x - clipPoint.x / w * d.w) * width / (2 * w),
                -(d.y - clipPoint.y / w * d.w) * height / (2 * w));
    }
}
