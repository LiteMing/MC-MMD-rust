package com.shiroha.mmdskin.render.material;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Finds body-skin submeshes that meet the lower edge of the face in bind pose,
 * computes a tight cylindrical neck seam blend and albedo match, and fits a
 * smooth head ellipsoid for artifact-free anime face shading.
 */
public final class NeckFaceBlendDetector {
    private static final int SUBMESH_STRIDE = 20;
    private static final float FACE_LOWER_BAND = 0.55f;
    private static final float FACE_NEIGHBOR_DISTANCE_SQUARED = 0.45f * 0.45f;
    private static final float SHARED_EDGE_DISTANCE_SQUARED = 0.001f * 0.001f;
    private static final float FACE_RANGE_HEIGHT = 0.42f;
    private static final float MIN_BAND_HEIGHT = 0.22f;
    private static final float MAX_BAND_HEIGHT = 0.58f;
    private static final float MAX_LUMA_DIFF = 0.35f;
    private static final float MIN_VALID_RATIO = 0.72f;
    private static final float MAX_VALID_RATIO = 1.38f;
    private static final float MIN_CLAMP_RATIO = 0.82f;
    private static final float MAX_CLAMP_RATIO = 1.18f;

    private static final String[] NON_SKIN_EXCLUSION_TOKENS = {
            "リボン", "ネクタイ", "タイ", "襟", "えり", "衿", "飾り", "服", "ふく", "衣",
            "シャツ", "ブラウス", "ドレス", "スカート", "パンツ", "ズボン", "ジャケット", "コート",
            "ベスト", "マント", "ケープ", "フリル", "レース", "インナー", "下着", "靴", "ブーツ",
            "ソックス", "タイツ", "手袋", "グローブ", "チョーカー", "ネックレス", "マフラー", "スカーフ",
            "ベルト", "鎧", "アーマー", "花", "宝石", "金属", "ボタン",
            "领", "结", "饰", "裙", "鞋", "袜", "甲",
            "ribbon", "necktie", "bowtie", "tie", "collar", "cloth", "clothes", "shirt", "blouse",
            "dress", "skirt", "pants", "jacket", "coat", "vest", "cape", "cloak", "frill", "lace",
            "inner", "underwear", "shoe", "boot", "sock", "tight", "glove", "choker", "necklace",
            "scarf", "muffler", "belt", "armor", "armour", "metal", "button", "jewelry", "jewel",
            "gem", "flower", "accessory", "acc"
    };

    @FunctionalInterface
    public interface TextureSampler {
        boolean sample(ModelMaterial material, float u, float v, float[] rgbaOut);
    }

    private NeckFaceBlendDetector() {}

    public static void apply(ModelMaterial[] materials, ByteBuffer submeshes, int submeshCount,
                             ByteBuffer positions, ByteBuffer indices, int indexElementSize,
                             int vertexCount, float bandHeight) {
        apply(materials, submeshes, submeshCount, positions, indices, indexElementSize, vertexCount, bandHeight, null, null);
    }

    public static void apply(ModelMaterial[] materials, ByteBuffer submeshes, int submeshCount,
                             ByteBuffer positions, ByteBuffer indices, int indexElementSize,
                             int vertexCount, float bandHeight, ByteBuffer uvs, TextureSampler sampler) {
        boolean[] faceVerticesSeen = new boolean[vertexCount];
        List<Integer> faceVertices = new ArrayList<>();
        List<Integer> faceVertexMaterials = new ArrayList<>();
        List<Integer> lowerFaceVertices = new ArrayList<>();
        List<Integer> lowerFaceMaterials = new ArrayList<>();
        float faceMinY = Float.POSITIVE_INFINITY;
        float faceMaxY = Float.NEGATIVE_INFINITY;
        float faceMinX = Float.POSITIVE_INFINITY;
        float faceMaxX = Float.NEGATIVE_INFINITY;
        float faceMinZ = Float.POSITIVE_INFINITY;
        float faceMaxZ = Float.NEGATIVE_INFINITY;

        for (int meshIndex = 0; meshIndex < submeshCount; meshIndex++) {
            int base = meshIndex * SUBMESH_STRIDE;
            int materialIndex = submeshes.getInt(base);
            ModelMaterial material = material(materials, materialIndex);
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
                faceMaxY = Math.max(faceMaxY, y);
                faceMinX = Math.min(faceMinX, x);
                faceMaxX = Math.max(faceMaxX, x);
                faceMinZ = Math.min(faceMinZ, z);
                faceMaxZ = Math.max(faceMaxZ, z);
                if (!faceVerticesSeen[vertex]) {
                    faceVerticesSeen[vertex] = true;
                    faceVertices.add(vertex);
                    faceVertexMaterials.add(materialIndex);
                }
            }
        }

        if (!Float.isFinite(faceMinY) || !Float.isFinite(faceMaxY) || faceVertices.isEmpty()) return;

        // PMX has no decal flag. Recognize an authored translucent shadow sheet
        // only if its entire mesh is inside the head region (a ground shadow is not).
        float margin = 0.35f * (faceMaxY - faceMinY);
        for (int mesh = 0; mesh < submeshCount; mesh++) {
            int base = mesh * SUBMESH_STRIDE;
            ModelMaterial m = material(materials, submeshes.getInt(base));
            if (m == null || m.name == null || m.faceShading() != 0) continue;
            String name = m.name.strip().toLowerCase(Locale.ROOT).replaceAll("[ _-]", "");
            if (!(name.equals("影") || name.equals("髪影") || name.equals("前髪影") || name.equals("发影")
                    || name.equals("髮影") || name.equals("hairshadow") || name.equals("bangsshadow"))) continue;
            int first = submeshes.getInt(base + 4), count = submeshes.getInt(base + 8);
            float opacity = submeshes.getFloat(base + 12);
            boolean inside = count > 0 && opacity > 0f && (opacity < 0.99f || m.hasAlpha);
            for (int j = 0; inside && j < count; j++) {
                int v = readIndex(indices, indexElementSize, first + j);
                if (v < 0 || v >= vertexCount) { inside = false; break; }
                float x = component(positions, v, 0), y = component(positions, v, 1), z = component(positions, v, 2);
                inside = x >= faceMinX - margin && x <= faceMaxX + margin
                        && y >= faceMinY - margin && y <= faceMaxY + margin
                        && z >= faceMinZ - margin && z <= faceMaxZ + margin;
            }
            m.faceShadowOverlay = inside;
        }

        // Fit a smooth bind-pose head ellipsoid for artifact-free anime face shading.
        boolean facesNegativeZ = Math.abs(faceMinZ) >= Math.abs(faceMaxZ);
        float rx = Math.max(0.35f, (faceMaxX - faceMinX) * 0.5f);
        float ry = Math.max(0.40f, (faceMaxY - faceMinY) * 0.5f);
        float rz = Math.max(rx * 1.05f, (faceMaxZ - faceMinZ) * 0.52f);
        float ellipsoidCenterX = 0.5f * (faceMinX + faceMaxX);
        float ellipsoidCenterY = faceMinY + (faceMaxY - faceMinY) * 0.48f;
        float ellipsoidCenterZ = facesNegativeZ ? (faceMinZ + rz) : (faceMaxZ - rz);
        float ellipsoidInvRx = 1.0f / rx;
        float ellipsoidInvRy = 1.0f / (ry * 1.15f);
        float ellipsoidInvRz = 1.0f / rz;

        for (ModelMaterial material : materials) {
            if (material != null && (material.faceShading() == 1 || material.faceShading() == 2)) {
                material.setFaceEllipsoid(ellipsoidCenterX, ellipsoidCenterY, ellipsoidCenterZ,
                        ellipsoidInvRx, ellipsoidInvRy, ellipsoidInvRz);
            }
        }

        float lowerMinX = Float.POSITIVE_INFINITY;
        float lowerMaxX = Float.NEGATIVE_INFINITY;
        float lowerMinZ = Float.POSITIVE_INFINITY;
        float lowerMaxZ = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < faceVertices.size(); i++) {
            int vertex = faceVertices.get(i);
            float y = component(positions, vertex, 1);
            if (y <= faceMinY + FACE_LOWER_BAND) {
                float x = component(positions, vertex, 0);
                float z = component(positions, vertex, 2);
                lowerMinX = Math.min(lowerMinX, x);
                lowerMaxX = Math.max(lowerMaxX, x);
                lowerMinZ = Math.min(lowerMinZ, z);
                lowerMaxZ = Math.max(lowerMaxZ, z);
                lowerFaceVertices.add(vertex);
                lowerFaceMaterials.add(faceVertexMaterials.get(i));
            }
        }
        if (lowerFaceVertices.isEmpty()) return;

        float neckCenterX = 0.5f * (lowerMinX + lowerMaxX);
        float neckCenterZ = 0.5f * (lowerMinZ + lowerMaxZ);
        float neckHalfSpan = Math.max(0.32f, 0.5f * Math.max(lowerMaxX - lowerMinX, lowerMaxZ - lowerMinZ));
        float neckInnerRadius = Math.min(0.75f, neckHalfSpan * 0.92f);
        float neckOuterRadius = Math.min(1.05f, neckInnerRadius + 0.26f);

        boolean canSampleColor = uvs != null && sampler != null && uvs.limit() >= vertexCount * 8;
        float[] faceEdgeRgb = null;
        if (canSampleColor) {
            faceEdgeRgb = sampleAverageRgb(materials, lowerFaceVertices, lowerFaceMaterials, uvs, sampler);
        }

        boolean[] blendedMaterial = new boolean[materials.length];
        @SuppressWarnings("unchecked")
        List<Integer>[] neckSeamVertices = canSampleColor && faceEdgeRgb != null ? new List[materials.length] : null;
        boolean[] neckVerticesSeen = neckSeamVertices != null ? new boolean[vertexCount] : null;

        for (int meshIndex = 0; meshIndex < submeshCount; meshIndex++) {
            int base = meshIndex * SUBMESH_STRIDE;
            int materialIndex = submeshes.getInt(base);
            ModelMaterial material = material(materials, materialIndex);
            if (material == null || material.faceShading() != 0 || hidden(submeshes, base)
                    || !looksLikeSkin(material)) continue;

            int first = submeshes.getInt(base + 4);
            int count = submeshes.getInt(base + 8);
            boolean adjacent = false;
            for (int offset = 0; offset < count; offset++) {
                if (adjacent && neckSeamVertices == null) break;
                int vertex = readIndex(indices, indexElementSize, first + offset);
                if (vertex < 0 || vertex >= vertexCount) continue;
                float x = component(positions, vertex, 0);
                float y = component(positions, vertex, 1);
                float z = component(positions, vertex, 2);
                if (y < faceMinY - 0.55f || y > faceMinY + 0.70f
                        || x < faceMinX - 0.45f || x > faceMaxX + 0.45f
                        || z < faceMinZ - 0.45f || z > faceMaxZ + 0.45f) continue;
                if (isNearFaceLowerEdge(x, y, z, lowerFaceVertices, positions)) {
                    adjacent = true;
                    if (neckSeamVertices != null && !neckVerticesSeen[vertex]) {
                        neckVerticesSeen[vertex] = true;
                        if (neckSeamVertices[materialIndex] == null) {
                            neckSeamVertices[materialIndex] = new ArrayList<>();
                        }
                        neckSeamVertices[materialIndex].add(vertex);
                    }
                }
            }
            if (adjacent && materialIndex >= 0 && materialIndex < blendedMaterial.length) {
                blendedMaterial[materialIndex] = true;
            }
        }

        float resolvedBand = Float.isFinite(bandHeight)
                ? Math.max(MIN_BAND_HEIGHT, Math.min(MAX_BAND_HEIGHT, bandHeight))
                : FACE_RANGE_HEIGHT;

        for (int index = 0; index < materials.length; index++) {
            if (!blendedMaterial[index]) continue;

            float[] colorMatch = null;
            if (neckSeamVertices != null && neckSeamVertices[index] != null && !neckSeamVertices[index].isEmpty()) {
                SeamColors shared = sampleSharedEdge(materials, lowerFaceVertices, lowerFaceMaterials,
                        materials[index], neckSeamVertices[index], positions, uvs, sampler);
                float[] targetRgb = shared != null ? shared.face() : faceEdgeRgb;
                float[] neckEdgeRgb = shared != null ? shared.neck()
                        : sampleMaterialAverageRgb(materials[index], neckSeamVertices[index], uvs, sampler);
                if (neckEdgeRgb != null) {
                    if (!isColorCompatibleForNeckBlend(targetRgb, neckEdgeRgb)) {
                        continue;
                    }
                    colorMatch = computeColorMatch(targetRgb, neckEdgeRgb);
                }
            }

            materials[index].setFaceBlendRange(faceMinY - resolvedBand, faceMinY);
            materials[index].setNeckBlendBounds(neckCenterX, neckCenterZ, neckInnerRadius, neckOuterRadius);
            materials[index].setFaceEllipsoid(ellipsoidCenterX, ellipsoidCenterY, ellipsoidCenterZ,
                    ellipsoidInvRx, ellipsoidInvRy, ellipsoidInvRz);
            if (colorMatch != null) {
                materials[index].setFaceColorMatch(colorMatch[0], colorMatch[1], colorMatch[2]);
            }
        }
    }

    /**
     * Checks whether a seam-adjacent material has skin-compatible luminance and chromaticity
     * relative to the lower face edge (rejects colored collars, ribbons, or dark clothing).
     */
    public static boolean isColorCompatibleForNeckBlend(float[] faceRgb, float[] neckRgb) {
        if (faceRgb == null || neckRgb == null || faceRgb.length < 3 || neckRgb.length < 3) {
            return false;
        }
        for (int i = 0; i < 3; i++) {
            if (!Float.isFinite(faceRgb[i]) || !Float.isFinite(neckRgb[i]) || neckRgb[i] < 0.05f) {
                return false;
            }
        }
        float faceLuma = 0.299f * faceRgb[0] + 0.587f * faceRgb[1] + 0.114f * faceRgb[2];
        float neckLuma = 0.299f * neckRgb[0] + 0.587f * neckRgb[1] + 0.114f * neckRgb[2];
        if (Math.abs(faceLuma - neckLuma) >= MAX_LUMA_DIFF) {
            return false;
        }
        float minRatio = Float.POSITIVE_INFINITY;
        float maxRatio = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < 3; i++) {
            float r = faceRgb[i] / Math.max(neckRgb[i], 0.05f);
            if (r < MIN_VALID_RATIO || r > MAX_VALID_RATIO) {
                return false;
            }
            minRatio = Math.min(minRatio, r);
            maxRatio = Math.max(maxRatio, r);
        }
        return maxRatio / Math.max(minRatio, 0.05f) <= 1.48f;
    }

    /**
     * Computes a safe, clamped RGB multiplier to align neck-top albedo toward face-bottom albedo.
     * Returns (1, 1, 1) if the two surfaces differ too much (e.g. dark collar/scarf touching chin).
     */
    public static float[] computeColorMatch(float[] faceRgb, float[] neckRgb) {
        if (!isColorCompatibleForNeckBlend(faceRgb, neckRgb)) {
            return new float[]{1.0f, 1.0f, 1.0f};
        }
        float[] ratio = new float[3];
        for (int i = 0; i < 3; i++) {
            float r = faceRgb[i] / Math.max(neckRgb[i], 0.05f);
            ratio[i] = Math.max(MIN_CLAMP_RATIO, Math.min(MAX_CLAMP_RATIO, r));
        }
        return ratio;
    }

    static boolean looksLikeSkin(ModelMaterial material) {
        String name = material.name == null ? "" : material.name;
        String tex = material.texturePath == null ? "" : material.texturePath;
        tex = tex.replace('\\', '/');
        String label = (name + " " + tex.substring(tex.lastIndexOf('/') + 1)).toLowerCase(Locale.ROOT);
        for (String excluded : NON_SKIN_EXCLUSION_TOKENS) {
            if (label.contains(excluded)) {
                return false;
            }
        }
        return label.contains("肌") || label.contains("体") || label.contains("首")
                  || label.contains("skin") || label.contains("body") || label.contains("neck")
                  || name.equalsIgnoreCase("Joint-Face");
    }

    private record SeamColors(float[] face, float[] neck) {}

    // The lower face band can include dense, brightly painted lips and the inside of the mouth.
    // Prefer corresponding UV samples on either side of the split. Retain the loose-band fallback
    // for models with overlapping parts, different edge tessellation, or too few usable samples.
    private static SeamColors sampleSharedEdge(ModelMaterial[] materials, List<Integer> faceVertices,
                                               List<Integer> faceMaterials, ModelMaterial neck,
                                               List<Integer> neckVertices, ByteBuffer positions,
                                               ByteBuffer uvs, TextureSampler sampler) {
        if (neckVertices.size() < 3) return null;
        float[] face = new float[3], body = new float[3];
        float[] faceRgba = new float[4], bodyRgba = new float[4];
        var paired = new java.util.BitSet(faceVertices.size());
        int count = 0;
        for (int v : neckVertices) {
            float x = component(positions, v, 0);
            float y = component(positions, v, 1);
            float z = component(positions, v, 2);
            int best = -1;
            float bestDistance = SHARED_EDGE_DISTANCE_SQUARED;
            for (int j = 0; j < faceVertices.size(); j++) {
                int f = faceVertices.get(j);
                float dx = x - component(positions, f, 0);
                float dy = y - component(positions, f, 1);
                float dz = z - component(positions, f, 2);
                float distance = dx * dx + dy * dy + dz * dz;
                if (distance < bestDistance) {
                    best = j;
                    bestDistance = distance;
                }
            }
            if (best < 0 || paired.get(best)) continue;
            ModelMaterial skin = material(materials, faceMaterials.get(best));
            if (skin == null || !sampleVertexRgb(skin, faceVertices.get(best), uvs, sampler, faceRgba)
                    || !sampleVertexRgb(neck, v, uvs, sampler, bodyRgba)) continue;
            paired.set(best);
            for (int c = 0; c < 3; c++) {
                face[c] += faceRgba[c];
                body[c] += bodyRgba[c];
            }
            count++;
        }
        if (count < 3) return null;
        for (int c = 0; c < 3; c++) {
            face[c] /= count;
            body[c] /= count;
        }
        return new SeamColors(face, body);
    }

    private static float[] sampleAverageRgb(ModelMaterial[] materials, List<Integer> vertices,
                                            List<Integer> materialIndices, ByteBuffer uvs, TextureSampler sampler) {
        float sumR = 0f, sumG = 0f, sumB = 0f;
        int valid = 0;
        float[] rgba = new float[4];
        for (int i = 0; i < vertices.size(); i++) {
            ModelMaterial material = material(materials, materialIndices.get(i));
            if (material == null) continue;
            if (sampleVertexRgb(material, vertices.get(i), uvs, sampler, rgba)) {
                sumR += rgba[0];
                sumG += rgba[1];
                sumB += rgba[2];
                valid++;
            }
        }
        return valid >= 3 ? new float[]{sumR / valid, sumG / valid, sumB / valid} : null;
    }

    private static float[] sampleMaterialAverageRgb(ModelMaterial material, List<Integer> vertices,
                                                    ByteBuffer uvs, TextureSampler sampler) {
        float sumR = 0f, sumG = 0f, sumB = 0f;
        int valid = 0;
        float[] rgba = new float[4];
        for (int vertex : vertices) {
            if (sampleVertexRgb(material, vertex, uvs, sampler, rgba)) {
                sumR += rgba[0];
                sumG += rgba[1];
                sumB += rgba[2];
                valid++;
            }
        }
        return valid >= 3 ? new float[]{sumR / valid, sumG / valid, sumB / valid} : null;
    }

    private static boolean sampleVertexRgb(ModelMaterial material, int vertex, ByteBuffer uvs,
                                           TextureSampler sampler, float[] rgba) {
        float u = uvs.getFloat(vertex * 8);
        float v = uvs.getFloat(vertex * 8 + Float.BYTES);
        if (!Float.isFinite(u) || !Float.isFinite(v)) return false;

        float r = 1.0f, g = 1.0f, b = 1.0f;
        if (material.tex != 0) {
            if (!sampler.sample(material, u, v, rgba) || rgba[3] < 0.5f) return false;
            r = rgba[0];
            g = rgba[1];
            b = rgba[2];
        }
        float[] pmx = material.pmx != null ? material.pmx.values() : null;
        if (pmx != null && pmx.length >= 3) {
            r *= pmx[0];
            g *= pmx[1];
            b *= pmx[2];
        }
        rgba[0] = r;
        rgba[1] = g;
        rgba[2] = b;
        rgba[3] = 1.0f;
        return true;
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
