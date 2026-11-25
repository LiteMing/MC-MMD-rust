package com.shiroha.mmdskin.render.material;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Finds body-skin submeshes that meet the lower edge of the face in bind pose. */
public final class NeckFaceBlendDetector {
    private static final int SUBMESH_STRIDE = 20;
    private static final float FACE_LOWER_BAND = 0.8f;
    private static final float FACE_NEIGHBOR_DISTANCE_SQUARED = 0.65f * 0.65f;
    private static final float FACE_RANGE_HEIGHT = 1.4f;

    private NeckFaceBlendDetector() {}

    public static void apply(ModelMaterial[] materials, ByteBuffer submeshes, int submeshCount,
                             ByteBuffer positions, ByteBuffer indices, int indexElementSize,
                             int vertexCount, float bandHeight) {
        boolean[] faceVerticesSeen = new boolean[vertexCount];
        List<Integer> faceVertices = new ArrayList<>();
        List<Integer> lowerFaceVertices = new ArrayList<>();
        float faceMinY = Float.POSITIVE_INFINITY;
        float faceMinX = Float.POSITIVE_INFINITY;
        float faceMaxX = Float.NEGATIVE_INFINITY;
        float faceMinZ = Float.POSITIVE_INFINITY;
        float faceMaxZ = Float.NEGATIVE_INFINITY;

        for (int meshIndex = 0; meshIndex < submeshCount; meshIndex++) {
            int base = meshIndex * SUBMESH_STRIDE;
            ModelMaterial material = material(materials, submeshes.getInt(base));
            if (material == null || material.faceShading() != 1
                    || submeshes.getFloat(base + 12) < 0.05f) continue;

            int first = submeshes.getInt(base + 4);
            int count = submeshes.getInt(base + 8);
            for (int offset = 0; offset < count; offset++) {
                int vertex = readIndex(indices, indexElementSize, first + offset);
                if (vertex < 0 || vertex >= vertexCount) continue;
                float x = component(positions, vertex, 0);
                float y = component(positions, vertex, 1);
                float z = component(positions, vertex, 2);
                if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) continue;
                faceMinY = Math.min(faceMinY, y);
                faceMinX = Math.min(faceMinX, x);
                faceMaxX = Math.max(faceMaxX, x);
                faceMinZ = Math.min(faceMinZ, z);
                faceMaxZ = Math.max(faceMaxZ, z);
                if (!faceVerticesSeen[vertex]) {
                    faceVerticesSeen[vertex] = true;
                    faceVertices.add(vertex);
                }
            }
        }

        if (!Float.isFinite(faceMinY) || faceVertices.isEmpty()) return;
        for (int vertex : faceVertices) {
            if (component(positions, vertex, 1) <= faceMinY + FACE_LOWER_BAND) {
                lowerFaceVertices.add(vertex);
            }
        }
        if (lowerFaceVertices.isEmpty()) return;

        boolean[] blendedMaterial = new boolean[materials.length];
        for (int meshIndex = 0; meshIndex < submeshCount; meshIndex++) {
            int base = meshIndex * SUBMESH_STRIDE;
            int materialIndex = submeshes.getInt(base);
            ModelMaterial material = material(materials, materialIndex);
            if (material == null || material.faceShading() != 0 || hidden(submeshes, base)
                    || !looksLikeSkin(material)) continue;

            int first = submeshes.getInt(base + 4);
            int count = submeshes.getInt(base + 8);
            boolean adjacent = false;
            for (int offset = 0; offset < count && !adjacent; offset++) {
                int vertex = readIndex(indices, indexElementSize, first + offset);
                if (vertex < 0 || vertex >= vertexCount) continue;
                float x = component(positions, vertex, 0);
                float y = component(positions, vertex, 1);
                float z = component(positions, vertex, 2);
                if (y < faceMinY - 0.6f || y > faceMinY + 1.0f
                        || x < faceMinX - 0.65f || x > faceMaxX + 0.65f
                        || z < faceMinZ - 0.65f || z > faceMaxZ + 0.65f) continue;
                adjacent = isNearFaceLowerEdge(x, y, z, lowerFaceVertices, positions);
            }
            if (adjacent && materialIndex >= 0 && materialIndex < blendedMaterial.length) {
                blendedMaterial[materialIndex] = true;
            }
        }

        for (int index = 0; index < materials.length; index++) {
            if (blendedMaterial[index]) {
                float resolvedBand = Float.isFinite(bandHeight)
                        ? Math.max(0.9f, Math.min(1.8f, bandHeight)) : FACE_RANGE_HEIGHT;
                materials[index].setFaceBlendRange(faceMinY - resolvedBand, faceMinY);
            }
        }
    }

    private static boolean isNearFaceLowerEdge(float x, float y, float z,
                                                List<Integer> lowerFaceVertices, ByteBuffer positions) {
        for (int faceVertex : lowerFaceVertices) {
            float dx = x - component(positions, faceVertex, 0);
            float dy = y - component(positions, faceVertex, 1);
            float dz = z - component(positions, faceVertex, 2);
            if (dx * dx + dy * dy + dz * dz <= FACE_NEIGHBOR_DISTANCE_SQUARED) return true;
        }
        return false;
    }

    private static boolean looksLikeSkin(ModelMaterial material) {
        String label = (material.name + " " + material.texturePath).toLowerCase(Locale.ROOT);
        return label.contains("肌") || label.contains("体") || label.contains("首")
                || label.contains("skin") || label.contains("body") || label.contains("neck");
    }

    private static boolean hidden(ByteBuffer submeshes, int base) {
        return submeshes.get(base + 16) == 0 || submeshes.getFloat(base + 12) < 0.05f;
    }

    private static ModelMaterial material(ModelMaterial[] materials, int index) {
        return index >= 0 && index < materials.length ? materials[index] : null;
    }

    private static float component(ByteBuffer positions, int vertex, int component) {
        return positions.getFloat(vertex * 12 + component * Float.BYTES);
    }

    private static int readIndex(ByteBuffer indices, int elementSize, int element) {
        int offset = element * elementSize;
        if (element < 0 || offset < 0 || offset + elementSize > indices.limit()) return -1;
        return switch (elementSize) {
            case 1 -> Byte.toUnsignedInt(indices.get(offset));
            case 2 -> Short.toUnsignedInt(indices.getShort(offset));
            case 4 -> indices.getInt(offset);
            default -> -1;
        };
    }
}
