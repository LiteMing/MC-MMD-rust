package com.shiroha.mmdskin.api;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.player.render.PlayerBoneRenderFrame;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Matrix4d;
import org.joml.Vector3d;

/**
 * Rest-space surface points to this frame's world positions and normals, on the client render thread after the
 * target's world draw (for example RenderLevelStageEvent AFTER_ENTITIES). Use it to attach particles or other
 * effects to a spot of a surface patch as the model moves; it knows nothing about what the spot is.
 */
public final class SurfacePointApi {
    /** Points farther than this (rest units) from every triangle resolve to nothing. */
    public static final float MAX_DISTANCE = 1.5f;
    private static final float CELL = .5f;
    private static final Map<ClothFragmentApi.RestMesh, Index> INDEX = new WeakHashMap<>();

    private SurfacePointApi() {}

    /**
     * {@code rest} holds x, y, z triples; {@code restNormals} (same length, or null) optional outward normals that
     * prefer cloth facing the same way, so a point between two layers snaps to the intended one. Returns six floats
     * per point: world position and unit world normal, NaN where unresolved. Returns null when the draw is not
     * available this frame (not drawn yet, shadow pass, other thread).
     */
    public static float[] worldPoints(LivingEntity entity, String model, float[] rest, float[] restNormals) {
        if (entity == null || model == null || rest == null || rest.length == 0 || rest.length % 3 != 0 || rest.length > 3 * 256)
            return new float[0];
        if (restNormals != null && restNormals.length != rest.length) restNormals = null;
        if (!RenderSystem.isOnRenderThread() || IrisCompat.isRenderingShadows()) return null;
        var worldFromModel = new Matrix4d();
        var draw = PlayerBoneRenderFrame.copySurfaceDraw(entity, model, worldFromModel);
        if (draw == null) return null;
        worldFromModel.invert();
        ClothFragmentApi.Mesh mesh;
        try {
            mesh = ClothFragmentApi.readMesh(NativeFunc.GetInst(), draw);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
        if (mesh == null) return null;
        Index index;
        synchronized (INDEX) { index = INDEX.computeIfAbsent(mesh.rest(), Index::new); }
        float[] out = new float[rest.length * 2];
        java.util.Arrays.fill(out, Float.NaN);
        for (int i = 0; i < rest.length / 3; i++) {
            float[] hint = restNormals == null ? null : new float[]{restNormals[i * 3], restNormals[i * 3 + 1], restNormals[i * 3 + 2]};
            var hit = index.nearest(rest[i * 3], rest[i * 3 + 1], rest[i * 3 + 2], hint);
            if (hit == null) continue;
            int[] t = mesh.rest().indices();
            float[] posed = mesh.posed();
            int a = t[hit.triangle * 3], b = t[hit.triangle * 3 + 1], c = t[hit.triangle * 3 + 2];
            var p = new Vector3d();
            for (int k = 0; k < 3; k++) {
                double v = hit.u * posed[a * 3 + k] + hit.v * posed[b * 3 + k] + hit.w * posed[c * 3 + k];
                if (k == 0) p.x = v; else if (k == 1) p.y = v; else p.z = v;
            }
            var e1 = new Vector3d(posed[b * 3] - posed[a * 3], posed[b * 3 + 1] - posed[a * 3 + 1], posed[b * 3 + 2] - posed[a * 3 + 2]);
            var e2 = new Vector3d(posed[c * 3] - posed[a * 3], posed[c * 3 + 1] - posed[a * 3 + 1], posed[c * 3 + 2] - posed[a * 3 + 2]);
            var n = e1.cross(e2);
            if (hit.flip) n.negate();
            worldFromModel.transformPosition(p);
            worldFromModel.transformDirection(n);
            if (!p.isFinite() || !(n.lengthSquared() > 1e-18)) continue;
            n.normalize();
            out[i * 6] = (float) p.x; out[i * 6 + 1] = (float) p.y; out[i * 6 + 2] = (float) p.z;
            out[i * 6 + 3] = (float) n.x; out[i * 6 + 4] = (float) n.y; out[i * 6 + 5] = (float) n.z;
        }
        return out;
    }

    /** Uniform grid over rest triangles. */
    static final class Index {
        record Hit(int triangle, double u, double v, double w, boolean flip) {}
        private final float[] p;
        private final int[] t;
        private final Map<Long, int[]> cells = new HashMap<>();

        Index(ClothFragmentApi.RestMesh mesh) { this(mesh.positions(), mesh.indices()); }

        Index(float[] positions, int[] indices) {
            p = positions;
            t = indices;
            var lists = new HashMap<Long, ArrayList<Integer>>();
            for (int tri = 0; tri * 3 + 2 < t.length; tri++) {
                int a = t[tri * 3], b = t[tri * 3 + 1], c = t[tri * 3 + 2];
                int[] lo = new int[3], hi = new int[3];
                for (int k = 0; k < 3; k++) {
                    float min = Math.min(p[a * 3 + k], Math.min(p[b * 3 + k], p[c * 3 + k]));
                    float max = Math.max(p[a * 3 + k], Math.max(p[b * 3 + k], p[c * 3 + k]));
                    lo[k] = cell(min); hi[k] = cell(max);
                }
                // Huge triangles would flood the grid; they are rare in PMX and found through their corner cells.
                if ((long) (hi[0] - lo[0] + 1) * (hi[1] - lo[1] + 1) * (hi[2] - lo[2] + 1) > 64) { hi = lo; }
                for (int x = lo[0]; x <= hi[0]; x++) for (int y = lo[1]; y <= hi[1]; y++) for (int z = lo[2]; z <= hi[2]; z++)
                    lists.computeIfAbsent(key(x, y, z), ignored -> new ArrayList<>()).add(tri);
            }
            lists.forEach((k, v) -> cells.put(k, v.stream().mapToInt(Integer::intValue).toArray()));
        }

        private static int cell(float v) { return (int) Math.floor(v / CELL); }
        private static long key(int x, int y, int z) { return ((long) (x & 0x1fffff) << 42) | ((long) (y & 0x1fffff) << 21) | (z & 0x1fffff); }

        /** Nearest triangle and barycentric weights; with a hint, cloth facing away counts 0.6 farther. */
        Hit nearest(float x, float y, float z, float[] hint) {
            Hit best = null;
            double least = Double.MAX_VALUE;
            int cx = cell(x), cy = cell(y), cz = cell(z);
            int reach = (int) Math.ceil(MAX_DISTANCE / CELL);
            var seen = new java.util.HashSet<Integer>();
            // Everything within r * CELL of the point lies in the cells of ring r; stop once the best is that close.
            for (int r = 1; r <= reach && (best == null || least > r * CELL); r++) {
                for (int dx = -r; dx <= r; dx++) for (int dy = -r; dy <= r; dy++) for (int dz = -r; dz <= r; dz++) {
                    int[] list = cells.get(key(cx + dx, cy + dy, cz + dz));
                    if (list == null) continue;
                    for (int tri : list) {
                        if (!seen.add(tri)) continue;
                        double[] q = closest(x, y, z, tri);
                        double d2 = (q[0] - x) * (q[0] - x) + (q[1] - y) * (q[1] - y) + (q[2] - z) * (q[2] - z);
                        double[] n = faceNormal(tri);
                        if (n[0] == 0 && n[1] == 0 && n[2] == 0) continue;
                        double score = Math.sqrt(d2);
                        if (score > MAX_DISTANCE) continue;
                        boolean flip = false;
                        if (hint != null && n[0] * hint[0] + n[1] * hint[1] + n[2] * hint[2] < 0) {
                            // Facing away from the hint: the far wall or a lining. Keep it as a last resort, with
                            // its normal turned to the hint so effects still leave on the intended side.
                            score += 0.6;
                            flip = true;
                        }
                        if (score < least) { least = score; best = new Hit(tri, q[3], q[4], q[5], flip); }
                    }
                }
            }
            return best;
        }

        private double[] faceNormal(int tri) {
            int a = t[tri * 3], b = t[tri * 3 + 1], c = t[tri * 3 + 2];
            double ux = p[b * 3] - p[a * 3], uy = p[b * 3 + 1] - p[a * 3 + 1], uz = p[b * 3 + 2] - p[a * 3 + 2];
            double vx = p[c * 3] - p[a * 3], vy = p[c * 3 + 1] - p[a * 3 + 1], vz = p[c * 3 + 2] - p[a * 3 + 2];
            double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
            double l = Math.sqrt(nx * nx + ny * ny + nz * nz);
            return l > 0 ? new double[]{nx / l, ny / l, nz / l} : new double[]{0, 0, 0};
        }

        /** Closest point on the triangle and its barycentric weights (a, b, c). Ericson, Real-Time Collision Detection 5.1.5. */
        private double[] closest(double px, double py, double pz, int tri) {
            int ia = t[tri * 3], ib = t[tri * 3 + 1], ic = t[tri * 3 + 2];
            double ax = p[ia * 3], ay = p[ia * 3 + 1], az = p[ia * 3 + 2];
            double abx = p[ib * 3] - ax, aby = p[ib * 3 + 1] - ay, abz = p[ib * 3 + 2] - az;
            double acx = p[ic * 3] - ax, acy = p[ic * 3 + 1] - ay, acz = p[ic * 3 + 2] - az;
            double apx = px - ax, apy = py - ay, apz = pz - az;
            double d1 = abx * apx + aby * apy + abz * apz, d2 = acx * apx + acy * apy + acz * apz;
            if (d1 <= 0 && d2 <= 0) return point(1, 0, 0, ax, ay, az, abx, aby, abz, acx, acy, acz);
            double bpx = apx - abx, bpy = apy - aby, bpz = apz - abz;
            double d3 = abx * bpx + aby * bpy + abz * bpz, d4 = acx * bpx + acy * bpy + acz * bpz;
            if (d3 >= 0 && d4 <= d3) return point(0, 1, 0, ax, ay, az, abx, aby, abz, acx, acy, acz);
            double vc = d1 * d4 - d3 * d2;
            if (vc <= 0 && d1 >= 0 && d3 <= 0) { double v = d1 / (d1 - d3); return point(1 - v, v, 0, ax, ay, az, abx, aby, abz, acx, acy, acz); }
            double cpx = apx - acx, cpy = apy - acy, cpz = apz - acz;
            double d5 = abx * cpx + aby * cpy + abz * cpz, d6 = acx * cpx + acy * cpy + acz * cpz;
            if (d6 >= 0 && d5 <= d6) return point(0, 0, 1, ax, ay, az, abx, aby, abz, acx, acy, acz);
            double vb = d5 * d2 - d1 * d6;
            if (vb <= 0 && d2 >= 0 && d6 <= 0) { double w = d2 / (d2 - d6); return point(1 - w, 0, w, ax, ay, az, abx, aby, abz, acx, acy, acz); }
            double va = d3 * d6 - d5 * d4;
            if (va <= 0 && d4 - d3 >= 0 && d5 - d6 >= 0) {
                double w = (d4 - d3) / ((d4 - d3) + (d5 - d6));
                return point(0, 1 - w, w, ax, ay, az, abx, aby, abz, acx, acy, acz);
            }
            double denom = 1 / (va + vb + vc);
            if (!Double.isFinite(denom)) return point(1, 0, 0, ax, ay, az, abx, aby, abz, acx, acy, acz);
            double v = vb * denom, w = vc * denom;
            return point(1 - v - w, v, w, ax, ay, az, abx, aby, abz, acx, acy, acz);
        }

        private static double[] point(double u, double v, double w, double ax, double ay, double az,
                                      double abx, double aby, double abz, double acx, double acy, double acz) {
            return new double[]{ax + abx * v + acx * w, ay + aby * v + acy * w, az + abz * v + acz * w, u, v, w};
        }
    }
}
