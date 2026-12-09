package com.shiroha.mmdskin.render.shader;

import java.nio.FloatBuffer;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.opengl.GL33C.*;

/** Geometry from the same index and skinned position buffers that supplied the visible pixel. */
public record MorphSurface(long model, float depth, Vector3f barycentric, Matrix4f clipFromModel, Vector4f clipPoint,
                           Vector3f normal) {
    public MorphSurface(long model, float depth, Vector3f barycentric, Matrix4f clipFromModel, Vector4f clipPoint) {
        this(model, depth, barycentric, clipFromModel, clipPoint, null);
    }

    static MorphSurface read(long model, int first, int indexSize, int positions, FloatBuffer projection,
                             FloatBuffer view, float x, float y, MemoryStack stack) {
        Matrix4f clip = new Matrix4f().set(0, projection).mul(new Matrix4f().set(0, view));
        var corners = corners(first, indexSize, positions, stack);
        // Unnormalised skinned-triangle normal in model space, taken before the clip transform.
        var normal = new Vector3f(corners[1].x - corners[0].x, corners[1].y - corners[0].y, corners[1].z - corners[0].z)
                .cross(corners[2].x - corners[0].x, corners[2].y - corners[0].y, corners[2].z - corners[0].z);
        for (var corner : corners) clip.transform(corner);
        return intersect(model, clip, corners, x, y, normal.lengthSquared() > 1e-20f && normal.isFinite() ? normal.normalize() : null);
    }

    private static Vector4f[] corners(int first, int indexSize, int positions, MemoryStack stack) {
        var indices = stack.malloc(indexSize * 3);
        glGetBufferSubData(GL_ELEMENT_ARRAY_BUFFER, (long) first * indexSize, indices);
        glBindBuffer(GL_ARRAY_BUFFER, positions);
        var corners = new Vector4f[3];
        var xyz = stack.mallocFloat(3);
        for (int i = 0; i < 3; i++) {
            long vertex = switch (indexSize) {
                case 1 -> Byte.toUnsignedInt(indices.get(i));
                case 2 -> Short.toUnsignedInt(indices.getShort(i * 2));
                case 4 -> Integer.toUnsignedLong(indices.getInt(i * 4));
                default -> throw new IllegalArgumentException("Unsupported mesh index size " + indexSize);
            };
            glGetBufferSubData(GL_ARRAY_BUFFER, vertex * 12L, xyz);
            corners[i] = new Vector4f(xyz.get(0), xyz.get(1), xyz.get(2), 1);
        }
        return corners;
    }

    /** Same triangle and barycentric weights on a later draw. The renderer has bound its draw index buffer. */
    public Vector3f samplePosition(int first, int indexSize, int positions) {
        int previous = glGetInteger(GL_ARRAY_BUFFER_BINDING);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var vertices = corners(first, indexSize, positions, stack);
            var point = interpolate(vertices, barycentric);
            return new Vector3f(point.x, point.y, point.z);
        } finally {
            glBindBuffer(GL_ARRAY_BUFFER, previous);
        }
    }

    public Vector3f modelPosition() {
        var point = new Matrix4f(clipFromModel).invert().transform(new Vector4f(clipPoint));
        return new Vector3f(point.x, point.y, point.z).div(point.w);
    }

    static Vector4f interpolate(Vector4f[] vertices, Vector3f weights) {
        return new Vector4f(vertices[0]).mul(weights.x).fma(weights.y, vertices[1]).fma(weights.z, vertices[2]);
    }

    static MorphSurface intersect(long model, Matrix4f clip, Vector4f[] corners, float x, float y) {
        return intersect(model, clip, corners, x, y, null);
    }

    static MorphSurface intersect(long model, Matrix4f clip, Vector4f[] corners, float x, float y, Vector3f normal) {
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
        Vector4f point = interpolate(corners, bary);
        if (!point.isFinite() || point.w <= 1e-6f) return null;
        return new MorphSurface(model, point.w, bary, clip, point, normal);
    }

    private static float cross(Vector2f a, Vector2f b) { return a.x * b.y - a.y * b.x; }

    public Vector2f screenTangent(float x, float y, float z, int width, int height) {
        var d = clipFromModel.transform(new Vector4f(x, y, z, 0));
        return screenTangent(clipPoint, d, width, height);
    }

    public static Vector2f screenTangent(Vector4f origin, Vector4f direction, int width, int height) {
        float w = origin.w;
        return new Vector2f((direction.x - origin.x / w * direction.w) * width / (2 * w),
                -(direction.y - origin.y / w * direction.w) * height / (2 * w));
    }
}
