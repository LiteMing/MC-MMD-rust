package com.shiroha.mmdskin.semantics;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Deterministic estimate of whether PMX materials have skin or another surface beneath them. */
public final class PmxUnderlayAnalyzer {
    public static final float SLICE_Y = 0.40f;
    public static final int SECTORS = 16;
    private static final Pattern SKIN = Pattern.compile("(?i)(肌|身体|素体|^体$|^首$|^脚$|\\bbody\\b|\\bskin\\b)");
    private static final Pattern EXCLUDED = Pattern.compile("(?i)(目|眉|口|歯|舌|涙|汗|照れ|青ざめ|顔|絆創膏|ニプレス|eye|brow|mouth|tooth|teeth|tongue|blush|tear|sweat|face)");

    private PmxUnderlayAnalyzer() {}

    public record Result(float skinCov, float inwardCov, float hollowGap, float hollowCoreSliceRatio, boolean hideSafe) {}
    private record Sample(float x, float y, float z, float radius, int slice, int sector, int material) {}

    public static List<Result> analyzeByIndex(List<float[]> vertices, List<Integer> indices,
            List<String> materialNames, List<Integer> faceCounts, Set<String> skinMaterialNames, Float headBoneY) {
        if (vertices == null || indices == null || materialNames == null || materialNames.isEmpty()) return List.of();
        int materials = materialNames.size();
        boolean[] skin = new boolean[materials];
        Set<String> explicit = skinMaterialNames == null ? Set.of() : skinMaterialNames;
        for (int m = 0; m < materials; m++) {
            String name = materialNames.get(m) == null ? "" : materialNames.get(m);
            skin[m] = explicit.contains(name) || SKIN.matcher(name).find() && !EXCLUDED.matcher(name).find();
        }
        float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        double sumX = 0, sumZ = 0, skinX = 0, skinZ = 0;
        int vertexCount = 0, skinVertexCount = 0;
        for (float[] v : vertices) {
            if (v == null || v.length < 3) continue;
            minY = Math.min(minY, v[1]); maxY = Math.max(maxY, v[1]);
            sumX += v[0]; sumZ += v[2]; vertexCount++;
        }
        if (vertexCount == 0) return List.of();
        int[] vertexMaterial = new int[vertices.size()]; Arrays.fill(vertexMaterial, -1);
        int faceOffset = 0;
        for (int m = 0; m < materials; m++) {
            int count = m < faceCounts.size() ? Math.max(0, faceCounts.get(m)) : 0;
            int end = Math.min(indices.size(), faceOffset + count);
            if (skin[m]) for (int i = faceOffset; i < end; i++) {
                int v = indices.get(i);
                if (v >= 0 && v < vertexMaterial.length) vertexMaterial[v] = m;
            }
            faceOffset = end;
        }
        for (int i = 0; i < vertexMaterial.length; i++) {
            float[] v = vertices.get(i);
            if (vertexMaterial[i] >= 0 && v != null && v.length >= 3
                    && v[1] <= minY + 0.75f * (maxY - minY)) {
                skinX += v[0]; skinZ += v[2]; skinVertexCount++;
            }
        }
        float cx = skinVertexCount == 0 ? (float)(sumX / vertexCount) : (float)(skinX / skinVertexCount);
        float cz = skinVertexCount == 0 ? (float)(sumZ / vertexCount) : (float)(skinZ / skinVertexCount);
        int sliceCount = Math.max(1, (int)Math.ceil((maxY - minY) / SLICE_Y) + 1);
        float headBaseY = headBoneY == null || !Float.isFinite(headBoneY)
                ? minY + 0.80f * (maxY - minY) : headBoneY;
        float torsoHalfWidth = Math.max(1.8f, 0.11f * (maxY - minY));
        var samplesByMaterial = new ArrayList<List<Sample>>(materials);
        for (int m = 0; m < materials; m++) samplesByMaterial.add(new ArrayList<>());
        faceOffset = 0;
        for (int m = 0; m < materials; m++) {
            int count = m < faceCounts.size() ? Math.max(0, faceCounts.get(m)) : 0;
            int end = Math.min(indices.size(), faceOffset + count);
            List<Sample> out = samplesByMaterial.get(m);
            for (int i = faceOffset; i + 2 < end; i += 3) {
                int ai = indices.get(i), bi = indices.get(i + 1), ci = indices.get(i + 2);
                if (!valid(ai, vertices) || !valid(bi, vertices) || !valid(ci, vertices)) continue;
                float[] a = vertices.get(ai), b = vertices.get(bi), c = vertices.get(ci);
                sample(out, a[0], a[1], a[2], cx, cz, minY, sliceCount, m);
                sample(out, b[0], b[1], b[2], cx, cz, minY, sliceCount, m);
                sample(out, c[0], c[1], c[2], cx, cz, minY, sliceCount, m);
                sample(out, (a[0]+b[0]+c[0])/3, (a[1]+b[1]+c[1])/3, (a[2]+b[2]+c[2])/3, cx, cz, minY, sliceCount, m);
                edge(out, a, b, cx, cz, minY, sliceCount, m);
                edge(out, b, c, cx, cz, minY, sliceCount, m);
                edge(out, c, a, cx, cz, minY, sliceCount, m);
            }
            faceOffset = end;
        }

        float[][] skinMin = new float[sliceCount][SECTORS];
        float[][] skinMax = new float[sliceCount][SECTORS];
        float[][] firstR = new float[sliceCount][SECTORS], secondR = new float[sliceCount][SECTORS];
        int[][] firstM = new int[sliceCount][SECTORS], secondM = new int[sliceCount][SECTORS];
        for (int s = 0; s < sliceCount; s++) {
            Arrays.fill(skinMin[s], Float.POSITIVE_INFINITY); Arrays.fill(skinMax[s], Float.NEGATIVE_INFINITY);
            Arrays.fill(firstR[s], Float.POSITIVE_INFINITY); Arrays.fill(secondR[s], Float.POSITIVE_INFINITY);
            Arrays.fill(firstM[s], -1); Arrays.fill(secondM[s], -1);
        }
        for (List<Sample> group : samplesByMaterial) for (Sample p : group) {
            int s = p.slice, a = p.sector;
            if (skin[p.material]) {
                skinMin[s][a] = Math.min(skinMin[s][a], p.radius);
                skinMax[s][a] = Math.max(skinMax[s][a], p.radius);
            }
            if (p.material == firstM[s][a]) {
                if (p.radius < firstR[s][a]) firstR[s][a] = p.radius;
            } else if (p.material == secondM[s][a]) {
                if (p.radius < secondR[s][a]) {
                    secondR[s][a] = p.radius;
                    if (secondR[s][a] < firstR[s][a]) {
                        float tmpR = firstR[s][a]; int tmpM = firstM[s][a];
                        firstR[s][a] = secondR[s][a]; firstM[s][a] = secondM[s][a];
                        secondR[s][a] = tmpR; secondM[s][a] = tmpM;
                    }
                }
            } else if (p.radius < firstR[s][a]) {
                secondR[s][a] = firstR[s][a]; secondM[s][a] = firstM[s][a];
                firstR[s][a] = p.radius; firstM[s][a] = p.material;
            } else if (p.radius < secondR[s][a]) {
                secondR[s][a] = p.radius; secondM[s][a] = p.material;
            }
        }
        var results = new ArrayList<Result>(materials);
        for (int m = 0; m < materials; m++) {
            List<Sample> own = samplesByMaterial.get(m);
            if (skin[m] || own.isEmpty()) { results.add(null); continue; }
            int skinHits = 0, inwardHits = 0;
            int[][] coreBySlice = new int[sliceCount][2];
            boolean[] coreSlicePresent = new boolean[sliceCount];
            for (Sample p : own) {
                if (hasSkin(p, skinMin, minY) || adjacentSkin(p, skinMin, minY)) skinHits++;
                if (hasInward(p, firstR, firstM, secondR, secondM) || adjacentInward(p, firstR, firstM, secondR, secondM)) inwardHits++;
                if (p.y >= minY + 0.42f * (maxY - minY) && p.y <= headBaseY - 0.2f
                        && Math.abs(p.x - cx) <= torsoHalfWidth) {
                    int[] counts = coreBySlice[p.slice];
                    coreSlicePresent[p.slice] = true;
                    counts[0]++;
                    if (hasCoreSkin(p, skinMin) || hasCoreInward(p, firstR, firstM, secondR, secondM)) counts[1]++;
                }
            }
            int totalCoreSlices = 0, hollowSlices = 0, longest = 0, run = 0;
            for (int s = 0; s < sliceCount; s++) {
                if (!coreSlicePresent[s]) { run = 0; continue; }
                totalCoreSlices++;
                int[] counts = coreBySlice[s];
                boolean hollow = counts[1] * 2 < counts[0];
                if (hollow) {
                    hollowSlices++;
                    run++;
                    longest = Math.max(longest, run);
                } else run = 0;
            }
            float skinCov = (float)skinHits / own.size();
            float inwardCov = (float)inwardHits / own.size();
            float hollowGap = longest * SLICE_Y;
            float hollowRatio = totalCoreSlices == 0 ? 0 : (float)hollowSlices / totalCoreSlices;
            float matMinY = Float.POSITIVE_INFINITY;
            for (Sample p : own) matMinY = Math.min(matMinY, p.y);
            boolean head = matMinY >= headBaseY - 0.6f;
            boolean safe = head ? inwardCov >= 0.45f
                    : hollowGap >= 0.80f || hollowRatio > 0.15f ? false
                    : skinCov >= 0.55f || inwardCov >= 0.70f;
            results.add(new Result(round(skinCov), round(inwardCov), round(hollowGap), round(hollowRatio), safe));
        }
        return java.util.Collections.unmodifiableList(results);
    }

    /** Conservative name aggregation for consumers that do not need material-slot identity. */
    public static Map<String, Result> analyze(List<float[]> vertices, List<Integer> indices,
            List<String> materialNames, List<Integer> faceCounts, Set<String> skinMaterialNames, Float headBoneY) {
        List<Result> indexed = analyzeByIndex(vertices, indices, materialNames, faceCounts, skinMaterialNames, headBoneY);
        Map<String, Result> merged = new LinkedHashMap<>();
        for (int i = 0; i < indexed.size(); i++) {
            Result next = indexed.get(i);
            if (next == null) continue;
            String name = materialNames.get(i);
            Result old = merged.get(name);
            merged.put(name, old == null ? next : new Result(Math.min(old.skinCov, next.skinCov),
                    Math.min(old.inwardCov, next.inwardCov), Math.max(old.hollowGap, next.hollowGap),
                    Math.max(old.hollowCoreSliceRatio, next.hollowCoreSliceRatio), old.hideSafe && next.hideSafe));
        }
        return Map.copyOf(merged);
    }

    public static Map<String, Result> analyze(List<float[]> vertices, List<Integer> indices,
            List<String> materialNames, List<Integer> faceCounts, Set<String> skinMaterialNames) {
        return analyze(vertices, indices, materialNames, faceCounts, skinMaterialNames, null);
    }

    public static Map<String, Result> analyze(List<float[]> vertices, List<Integer> indices,
            List<String> materialNames, Set<String> skinMaterialNames) {
        int perMaterial = materialNames == null || materialNames.isEmpty() ? 0 : indices.size() / materialNames.size();
        var counts = new ArrayList<Integer>();
        if (materialNames != null) for (int i = 0; i < materialNames.size(); i++) counts.add(perMaterial);
        return analyze(vertices, indices, materialNames, counts, skinMaterialNames, null);
    }

    private static boolean valid(int i, List<float[]> vertices) { return i >= 0 && i < vertices.size() && vertices.get(i) != null && vertices.get(i).length >= 3; }
    private static void sample(List<Sample> out, float x, float y, float z, float cx, float cz, float minY, int slices, int material) {
        int slice = Math.max(0, Math.min(slices - 1, (int)Math.floor((y - minY) / SLICE_Y)));
        double angle = Math.atan2(z - cz, x - cx);
        int sector = ((int)Math.floor((angle + Math.PI) * SECTORS / (2 * Math.PI))) & (SECTORS - 1);
        out.add(new Sample(x, y, z, (float)Math.hypot(x - cx, z - cz), slice, sector, material));
    }
    private static void edge(List<Sample> out, float[] a, float[] b, float cx, float cz, float minY, int slices, int material) {
        int n = Math.min(32, Math.max(1, (int)Math.ceil(Math.sqrt(sq(a[0]-b[0])+sq(a[1]-b[1])+sq(a[2]-b[2])) / SLICE_Y)));
        for (int i = 1; i < n; i++) sample(out, a[0]+(b[0]-a[0])*i/n, a[1]+(b[1]-a[1])*i/n,
                a[2]+(b[2]-a[2])*i/n, cx, cz, minY, slices, material);
    }
    private static boolean hasSkin(Sample p, float[][] min, float minY) { return min[p.slice][p.sector] <= p.radius - 0.05f; }
    private static boolean hasCoreSkin(Sample p, float[][] min) {
        for (int da = -1; da <= 1; da++) {
            if (min[p.slice][(p.sector + da + SECTORS) % SECTORS] <= p.radius + 0.15f) return true;
        }
        return false;
    }
    private static boolean hasCoreInward(Sample p, float[][] r1, int[][] m1, float[][] r2, int[][] m2) {
        int s = p.slice;
        for (int da = -1; da <= 1; da++) {
            int a = (p.sector + da + SECTORS) % SECTORS;
            if (m1[s][a] >= 0 && m1[s][a] != p.material && r1[s][a] <= p.radius - 0.05f
                    || m2[s][a] >= 0 && m2[s][a] != p.material && r2[s][a] <= p.radius - 0.05f) return true;
        }
        return false;
    }
    private static boolean adjacentSkin(Sample p, float[][] min, float minY) {
        for (int ds = -1; ds <= 1; ds++) for (int da = -1; da <= 1; da++) {
            if (ds == 0 && da == 0) continue;
            int s = p.slice + ds; if (s < 0 || s >= min.length) continue;
            if (min[s][(p.sector + da + SECTORS) % SECTORS] <= p.radius + 0.30f) return true;
        }
        return false;
    }
    private static boolean hasInward(Sample p, float[][] r1, int[][] m1, float[][] r2, int[][] m2) {
        int s = p.slice, a = p.sector;
        return m1[s][a] >= 0 && m1[s][a] != p.material && r1[s][a] <= p.radius - 0.05f
                || m2[s][a] >= 0 && m2[s][a] != p.material && r2[s][a] <= p.radius - 0.05f;
    }
    private static boolean adjacentInward(Sample p, float[][] r1, int[][] m1, float[][] r2, int[][] m2) {
        for (int ds = -1; ds <= 1; ds++) for (int da = -1; da <= 1; da++) {
            if (ds == 0 && da == 0) continue;
            int s = p.slice + ds; if (s < 0 || s >= r1.length) continue;
            int a = (p.sector + da + SECTORS) % SECTORS;
            if (m1[s][a] >= 0 && m1[s][a] != p.material && r1[s][a] <= p.radius - 0.05f
                    || m2[s][a] >= 0 && m2[s][a] != p.material && r2[s][a] <= p.radius - 0.05f) return true;
        }
        return false;
    }
    private static float sq(float value) { return value * value; }
    private static float round(float value) { return Math.round(value * 100f) / 100f; }
}
