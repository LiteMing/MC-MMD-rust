package com.shiroha.mmdskin.semantics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Headless geometric estimate of whether a PMX material has surface beneath it. */
public final class PmxUnderlayAnalyzer {
    private static final float STEP = 0.40f;
    private static final Pattern SKIN = Pattern.compile("(?i)(肌|身体|素体|^体$|^首$|^脚$|\\bbody\\b|\\bskin\\b)");
    private static final Pattern EXCLUDED = Pattern.compile("(?i)(目|眉|口|歯|舌|涙|汗|照れ|青ざめ|顔|絆創膏|ニプレス|eye|brow|mouth|tooth|teeth|tongue|blush|tear|sweat|face)");

    private PmxUnderlayAnalyzer() {}

    public record Result(float skinCov, float inwardCov, float hollowGap, float hollowCoreSliceRatio, boolean hideSafe) {}
    private record Point(float x, float y, float z, float radius, int material) {}

    public static Map<String, Result> analyze(List<float[]> vertices, List<Integer> indices,
                                               List<String> materialNames, Set<String> skinMaterialNames) {
        var counts = new ArrayList<Integer>();
        for (int i = 0; i < materialNames.size(); i++) counts.add(indices.size() / Math.max(1, materialNames.size()));
        return analyze(vertices, indices, materialNames, counts, skinMaterialNames);
    }

    public static Map<String, Result> analyze(List<float[]> vertices, List<Integer> indices,
                                               List<String> materialNames, List<Integer> faceCounts,
                                               Set<String> skinMaterialNames) {
        if (vertices == null || indices == null || materialNames == null) return Map.of();
        Set<String> explicit = skinMaterialNames == null ? Set.of() : skinMaterialNames;
        float cx = 0, cz = 0, minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        for (float[] v : vertices) { cx += v[0]; cz += v[2]; minY = Math.min(minY, v[1]); maxY = Math.max(maxY, v[1]); }
        if (!vertices.isEmpty()) { cx /= vertices.size(); cz /= vertices.size(); }
        float headBaseY = minY + (maxY - minY) * 0.82f;
        float torsoHalfWidth = Math.max(0.4f, (maxY - minY) * 0.08f);
        var samples = new ArrayList<List<Point>>(materialNames.size());
        var seenSamples = new ArrayList<Set<Long>>(materialNames.size());
        for (int m = 0; m < materialNames.size(); m++) { samples.add(new ArrayList<>()); seenSamples.add(new HashSet<>()); }
        int material = 0, currentEnd = faceCounts.isEmpty() ? 0 : faceCounts.get(0);
        for (int offset = 0; offset + 2 < indices.size(); offset += 3) {
            while (material + 1 < materialNames.size() && offset >= currentEnd) { material++; currentEnd += faceCounts.get(material); }
            int a = indices.get(offset), b = indices.get(offset + 1), c = indices.get(offset + 2);
            if (a < 0 || b < 0 || c < 0 || a >= vertices.size() || b >= vertices.size() || c >= vertices.size()) continue;
            float[] va = vertices.get(a), vb = vertices.get(b), vc = vertices.get(c);
            var target = samples.get(material);
            var seen = seenSamples.get(material);
            add(target, seen, va, cx, cz, material); add(target, seen, vb, cx, cz, material); add(target, seen, vc, cx, cz, material);
            add(target, seen, new float[]{(va[0]+vb[0]+vc[0])/3, (va[1]+vb[1]+vc[1])/3, (va[2]+vb[2]+vc[2])/3}, cx, cz, material);
            edge(target, seen, va, vb, cx, cz, material); edge(target, seen, vb, vc, cx, cz, material); edge(target, seen, vc, va, cx, cz, material);
        }
        boolean[] isSkin = new boolean[materialNames.size()];
        var bins = new HashMap<Long, List<Point>>();
        for (var group : samples) for (Point p : group) bins.computeIfAbsent(cell(p.x, p.z), unused -> new ArrayList<>()).add(p);
        for (int i = 0; i < isSkin.length; i++) isSkin[i] = explicit.contains(materialNames.get(i))
                || SKIN.matcher(materialNames.get(i)).find() && !EXCLUDED.matcher(materialNames.get(i)).find();
        var result = new HashMap<String, Result>();
        for (int i = 0; i < materialNames.size(); i++) {
            List<Point> own = samples.get(i);
            if (isSkin[i] || own.isEmpty()) continue;
            // Strictly inward backing is evaluated against all other material samples.
            int skinHit = 0, inwardHit = 0, core = 0, hollow = 0;
            float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
            for (Point p : own) {
                boolean backedSkin = backed(p, bins, isSkin, i, true);
                boolean backedInward = backed(p, bins, isSkin, i, false);
                if (backedSkin) skinHit++;
                if (backedInward) inwardHit++;
                if (Math.abs(p.x-cx) <= torsoHalfWidth && p.y < headBaseY && p.y > minY + (maxY-minY)*0.35f) {
                    core++; low = Math.min(low, p.y); high = Math.max(high, p.y); if (!backedInward) hollow++;
                }
            }
            float gap = core > 0 && hollow > 0 ? Math.min(high-low, hollow * STEP) : 0;
            float skinCov = round((float)skinHit/own.size()), inwardCov = round((float)inwardHit/own.size());
            float ratio = core == 0 ? 0 : (float)hollow/core;
            float min = own.stream().map(Point::y).min(Float::compare).orElse(0f);
            boolean safe = min >= headBaseY ? inwardCov >= .50f : gap >= .80f || ratio > .15f ? false : skinCov >= .60f || inwardCov >= .72f;
            result.put(materialNames.get(i), new Result(skinCov, inwardCov, round(gap), round(ratio), safe));
        }
        return Map.copyOf(result);
    }

    private static void add(List<Point> out, Set<Long> seen, float[] v, float cx, float cz, int material) {
        long x=Math.round(v[0]*5), y=Math.round(v[1]*5), z=Math.round(v[2]*5);
        long key=(x & 0x1fffffL)<<42 | (y & 0x1fffffL)<<21 | (z & 0x1fffffL);
        if (seen.add(key)) out.add(new Point(v[0],v[1],v[2],(float)Math.hypot(v[0]-cx,v[2]-cz),material));
    }
    private static void edge(List<Point> out, Set<Long> seen, float[] a, float[] b, float cx, float cz, int material) {
        int n = Math.min(64, Math.max(1, (int)Math.ceil(Math.sqrt(sq(a[0]-b[0])+sq(a[1]-b[1])+sq(a[2]-b[2]))/STEP)));
        for (int i=1;i<n;i++) add(out,seen,new float[]{a[0]+(b[0]-a[0])*i/n,a[1]+(b[1]-a[1])*i/n,a[2]+(b[2]-a[2])*i/n},cx,cz,material);
    }
    private static boolean backed(Point p, Map<Long, List<Point>> bins, boolean[] skin, int ownMaterial, boolean allowNear) {
        int bx = (int)Math.floor(p.x/.45f), bz = (int)Math.floor(p.z/.45f);
        for (int x=bx-1;x<=bx+1;x++) for (int z=bz-1;z<=bz+1;z++)
            for (Point q : bins.getOrDefault(cell(x,z), List.of())) {
                if (q.material == ownMaterial || allowNear && !skin[q.material] || !allowNear && q.radius > p.radius - .05f
                        || Math.abs(p.y-q.y)>STEP) continue;
                if (allowNear && sq(p.x-q.x)+sq(p.y-q.y)+sq(p.z-q.z)<=.45f*.45f
                        || q.radius<=p.radius-.05f && sq(p.x-q.x)+sq(p.z-q.z)<=.45f*.45f) return true;
            }
        return false;
    }
    private static long cell(float x, float z) {
        return cell((int)Math.floor(x/.45f), (int)Math.floor(z/.45f));
    }
    private static long cell(int x, int z) {
        long a = x, b = z;
        return (a << 32) ^ (b & 0xffffffffL);
    }
    private static float sq(float x) { return x*x; }
    private static float round(float x) { return Math.round(x*100f)/100f; }
}
