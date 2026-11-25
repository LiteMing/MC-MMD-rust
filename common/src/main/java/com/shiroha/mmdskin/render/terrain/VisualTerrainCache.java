package com.shiroha.mmdskin.render.terrain;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Function;

/** Client render-thread cache of block-local baked surfaces. Collision eligibility is queried at the block position. */
public final class VisualTerrainCache {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final float BOARD_THICKNESS = 0.075f;
    private static final IdentityHashMap<BlockState, SurfaceEntry> SURFACES = new IdentityHashMap<>();
    private static final RandomSource RANDOM = RandomSource.create();
    private static long generation;

    @FunctionalInterface
    public interface QuadSource {
        List<BakedQuad> get(BakedModel model, BlockState state, Direction side, RandomSource random);
    }

    private static QuadSource quadSource = BakedModel::getQuads;

    private VisualTerrainCache() {}

    public static void setQuadSource(QuadSource source) {
        quadSource = source;
    }

    public static void clear() {
        SURFACES.clear();
        generation++;
    }

    static long generation() {
        return generation;
    }

    public static SurfaceEntry surface(BlockState state, VoxelShape collision) {
        return surface(state, collision, VisualTerrainCache::bake);
    }

    static SurfaceEntry surface(BlockState state, VoxelShape collision, Function<BlockState, SurfaceEntry> bake) {
        if (collision.isEmpty()) return null;
        return SURFACES.computeIfAbsent(state, bake);
    }

    private static SurfaceEntry bake(BlockState state) {
        if (state.getRenderShape() != RenderShape.MODEL) return new SurfaceEntry(new float[0], List.of());
        BakedModel model = Minecraft.getInstance().getBlockRenderer().getBlockModel(state);
        // Static model variants use a stable representative seed for the duration of the resource pack.
        long seed = state.getSeed(BlockPos.ZERO);
        var quads = new ArrayList<BakedQuad>();
        RANDOM.setSeed(seed);
        quads.addAll(quadSource.get(model, state, null, RANDOM));
        for (Direction side : DIRECTIONS) {
            RANDOM.setSeed(seed);
            quads.addAll(quadSource.get(model, state, side, RANDOM));
        }
        return fromQuads(quads);
    }

    static SurfaceEntry fromQuads(List<BakedQuad> quads) {
        var triangles = new float[quads.size() * 24];
        var slopes = new ArrayList<Slope>();
        int end = 0;
        for (BakedQuad quad : quads) {
            int[] vertices = quad.getVertices();
            int stride = vertices.length / 4;
            Vector3f[] points = new Vector3f[4];
            for (int i = 0; i < 4; i++) {
                int v = i * stride;
                points[i] = new Vector3f(Float.intBitsToFloat(vertices[v]),
                        Float.intBitsToFloat(vertices[v + 1]), Float.intBitsToFloat(vertices[v + 2]));
            }
            int start = end;
            int middle = triangle(points[0], points[1], points[2], triangles, end);
            end = triangle(points[0], points[2], points[3], triangles, middle);
            if (middle > start && end > middle) {
                Vector3f normal = new Vector3f(triangles[start + 9], triangles[start + 10], triangles[start + 11]);
                if (Math.abs(normal.dot(new Vector3f(points[3]).sub(points[0]))) < 1e-4) {
                    if (normal.y < 0.999f) slopes.add(Slope.fit(points, normal));
                    continue;
                }
            }
            if (middle > start) addTriangularSlope(points[0], points[1], points[2], triangles, start, slopes);
            if (end > middle) addTriangularSlope(points[0], points[2], points[3], triangles, middle, slopes);
        }
        return new SurfaceEntry(Arrays.copyOf(triangles, end), slopes);
    }

    private static void addTriangularSlope(Vector3f a, Vector3f b, Vector3f c, float[] triangles, int i,
                                           List<Slope> slopes) {
        Vector3f normal = new Vector3f(triangles[i + 9], triangles[i + 10], triangles[i + 11]);
        if (normal.y < 0.999f) slopes.add(Slope.fit(new Vector3f[]{a, b, c}, normal));
    }

    private static int triangle(Vector3f a, Vector3f b, Vector3f c, float[] out, int i) {
        Vector3f normal = b.sub(a, new Vector3f()).cross(c.sub(a, new Vector3f()));
        if (!(normal.lengthSquared() > 1e-12f) || !normal.normalize().isFinite() || normal.y <= 0.35f) return i;
        write(a, out, i);
        write(b, out, i + 3);
        write(c, out, i + 6);
        write(normal, out, i + 9);
        return i + 12;
    }

    private static void write(Vector3f value, float[] out, int i) {
        out[i] = value.x;
        out[i + 1] = value.y;
        out[i + 2] = value.z;
    }

    public static final class GroundHit {
        public double y;
        public float nx, ny, nz;

        public void reset() {
            set(Double.NEGATIVE_INFINITY, 0, 1, 0);
        }

        private void set(double y, float nx, float ny, float nz) {
            this.y = y;
            this.nx = nx;
            this.ny = ny;
            this.nz = nz;
        }
    }

    public static final class SurfaceEntry {
        private final float[] triangles;
        private final List<Slope> slopes;
        private final IdentityHashMap<VoxelShape, CollisionGeometry> shapes = new IdentityHashMap<>();

        private SurfaceEntry(float[] triangles, List<Slope> slopes) {
            this.triangles = triangles;
            this.slopes = slopes;
        }

        public void sample(VoxelShape shape, double x, double z, int blockY, Vec3 visualOffset,
                           double bottom, double top, GroundHit hit) {
            CollisionGeometry geometry = geometry(shape);
            double minY = Math.max(bottom - blockY, geometry.bounds.minY);
            double maxY = Math.min(top - blockY, geometry.bounds.maxY + 0.25);
            double visual = Double.NEGATIVE_INFINITY;
            int face = -1;
            for (int i = 0; i < triangles.length; i += 12) {
                double y = rayHeight(triangles, i, x - visualOffset.x, z - visualOffset.z) + visualOffset.y;
                if (y >= minY - 1e-6 && y <= maxY + 1e-6 && y > visual) {
                    visual = y;
                    face = i;
                }
            }
            if (face >= 0) {
                if (blockY + visual > hit.y) {
                    hit.set(blockY + visual, triangles[face + 9], triangles[face + 10], triangles[face + 11]);
                }
                return;
            }
            for (AABB box : geometry.boxes) {
                double y = box.maxY + blockY;
                if (y > hit.y && y >= bottom && y <= top
                        && x >= box.minX && x <= box.maxX && z >= box.minZ && z <= box.maxZ) {
                    hit.set(y, 0, 1, 0);
                }
            }
        }

        List<Proxy> proxies(VoxelShape shape, Vec3 offset) {
            CollisionGeometry collision = geometry(shape);
            if (offset.equals(Vec3.ZERO)) {
                if (collision.proxies == null) collision.proxies = proxies(collision, slopes);
                return collision.proxies;
            }
            return proxies(collision, slopes.stream().map(slope -> slope.offsetBy(offset)).toList());
        }

        private static List<Proxy> proxies(CollisionGeometry collision, List<Slope> slopes) {
            var boards = slopes.stream().filter(slope -> slope.supportedBy(collision.bounds)).toList();
            var result = new ArrayList<Proxy>();
            for (Slope board : boards) result.add(board.proxy);
            List<AABB> boxes = collision.boxes;
            for (Slope board : boards) {
                if (!board.rectangularFootprint) continue;
                var clipped = new ArrayList<AABB>();
                for (AABB box : boxes) board.clip(box, clipped);
                boxes = clipped;
            }
            for (AABB box : boxes) result.add(Proxy.box(box));
            return result;
        }

        private CollisionGeometry geometry(VoxelShape shape) {
            // Context-dependent shapes can return fresh instances. Bound the variants retained by each state.
            var entry = shapes.get(shape);
            if (entry != null) return entry;
            entry = new CollisionGeometry(shape);
            if (shapes.size() < 4) shapes.put(shape, entry);
            return entry;
        }
    }

    /** Möller–Trumbore specialized to D=(0,-1,0); test the resulting height against the caller's vertical ray. */
    private static double rayHeight(float[] t, int i, double x, double z) {
        double ax = x - t[i];
        double az = z - t[i + 2];
        double e1x = t[i + 3] - t[i], e1z = t[i + 5] - t[i + 2];
        double e2x = t[i + 6] - t[i], e2z = t[i + 8] - t[i + 2];
        double det = e1z * e2x - e1x * e2z;
        double u = (az * e2x - ax * e2z) / det;
        double v = (ax * e1z - az * e1x) / det;
        if (u < -1e-6 || v < -1e-6 || u + v > 1.000001) return Double.NEGATIVE_INFINITY;
        return t[i + 1] + u * (t[i + 4] - t[i + 1]) + v * (t[i + 7] - t[i + 1]);
    }

    private static final class CollisionGeometry {
        final AABB bounds;
        final List<AABB> boxes;
        List<Proxy> proxies;

        CollisionGeometry(VoxelShape shape) {
            bounds = shape.bounds();
            boxes = shape.toAabbs();
        }
    }

    record Proxy(Vector3f center, Vector3f halfExtents, Quaternionf rotation, AABB bounds) {
        static Proxy box(AABB bounds) {
            return new Proxy(new Vector3f((float) ((bounds.minX + bounds.maxX) * 0.5),
                    (float) ((bounds.minY + bounds.maxY) * 0.5), (float) ((bounds.minZ + bounds.maxZ) * 0.5)),
                    new Vector3f((float) (bounds.getXsize() * 0.5), (float) (bounds.getYsize() * 0.5),
                            (float) (bounds.getZsize() * 0.5)), new Quaternionf(), bounds);
        }
    }

    private record Slope(Proxy proxy, Vector3f point, Vector3f normal, AABB surface, boolean rectangularFootprint) {
        static Slope fit(Vector3f[] points, Vector3f normal) {
            Vector3f right = new Vector3f();
            for (int i = 0; i < points.length; i++) {
                Vector3f edge = points[(i + 1) % points.length].sub(points[i], new Vector3f());
                if (edge.lengthSquared() > right.lengthSquared()) right.set(edge);
            }
            right.normalize();
            Vector3f forward = right.cross(normal, new Vector3f()).normalize();
            float minU = Float.POSITIVE_INFINITY, minV = Float.POSITIVE_INFINITY;
            float maxU = Float.NEGATIVE_INFINITY, maxV = Float.NEGATIVE_INFINITY;
            AABB bounds = new AABB(points[0].x, points[0].y, points[0].z, points[0].x, points[0].y, points[0].z);
            for (Vector3f point : points) {
                float u = point.dot(right), v = point.dot(forward);
                minU = Math.min(minU, u);
                maxU = Math.max(maxU, u);
                minV = Math.min(minV, v);
                maxV = Math.max(maxV, v);
                bounds = bounds.minmax(new AABB(point.x, point.y, point.z, point.x, point.y, point.z));
            }
            float halfThickness = BOARD_THICKNESS * 0.5f;
            var center = new Vector3f(normal).mul(points[0].dot(normal) - halfThickness)
                    .fma((minU + maxU) * 0.5f, right).fma((minV + maxV) * 0.5f, forward);
            var half = new Vector3f((maxU - minU) * 0.5f, halfThickness, (maxV - minV) * 0.5f);
            var rotation = new Quaternionf().setFromNormalized(new org.joml.Matrix3f().setColumn(0, right)
                    .setColumn(1, normal).setColumn(2, forward));
            double hx = Math.abs(right.x) * half.x + Math.abs(normal.x) * half.y + Math.abs(forward.x) * half.z;
            double hy = Math.abs(right.y) * half.x + Math.abs(normal.y) * half.y + Math.abs(forward.y) * half.z;
            double hz = Math.abs(right.z) * half.x + Math.abs(normal.z) * half.y + Math.abs(forward.z) * half.z;
            var proxy = new Proxy(center, half, rotation, new AABB(center.x - hx, center.y - hy, center.z - hz,
                    center.x + hx, center.y + hy, center.z + hz));
            boolean rectangularFootprint = points.length == 4;
            for (Vector3f point : points) {
                rectangularFootprint &= (Math.abs(point.x - bounds.minX) < 1e-5 || Math.abs(point.x - bounds.maxX) < 1e-5)
                        && (Math.abs(point.z - bounds.minZ) < 1e-5 || Math.abs(point.z - bounds.maxZ) < 1e-5);
            }
            return new Slope(proxy, points[0], normal, bounds, rectangularFootprint);
        }

        Slope offsetBy(Vec3 offset) {
            Vector3f shift = new Vector3f((float) offset.x, (float) offset.y, (float) offset.z);
            var moved = new Proxy(new Vector3f(proxy.center).add(shift), proxy.halfExtents, proxy.rotation,
                    proxy.bounds.move(offset));
            return new Slope(moved, new Vector3f(point).add(shift), normal, surface.move(offset), rectangularFootprint);
        }

        boolean supportedBy(AABB collision) {
            return surface.maxY >= collision.minY && surface.minY <= collision.maxY + 0.25
                    && surface.maxX > collision.minX && surface.minX < collision.maxX
                    && surface.maxZ > collision.minZ && surface.minZ < collision.maxZ;
        }

        void clip(AABB box, List<AABB> result) {
            double minX = Math.max(box.minX, surface.minX), maxX = Math.min(box.maxX, surface.maxX);
            double minZ = Math.max(box.minZ, surface.minZ), maxZ = Math.min(box.maxZ, surface.maxZ);
            double x = normal.x > 0 ? maxX : minX;
            double z = normal.z > 0 ? maxZ : minZ;
            double lowerEdge = point.y - (normal.x * (x - point.x) + normal.z * (z - point.z)) / normal.y;
            double underBoard = lowerEdge - BOARD_THICKNESS / normal.y;
            if (minX >= maxX || minZ >= maxZ || box.maxY <= underBoard) {
                result.add(box);
                return;
            }
            // Keep the original box outside the projected slope footprint.
            addBox(result, box.minX, box.minY, box.minZ, minX, box.maxY, box.maxZ);
            addBox(result, maxX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
            addBox(result, minX, box.minY, box.minZ, maxX, box.maxY, minZ);
            addBox(result, minX, box.minY, maxZ, maxX, box.maxY, box.maxZ);
            addBox(result, minX, box.minY, minZ, maxX, underBoard, maxZ);
        }

        private static void addBox(List<AABB> boxes, double x0, double y0, double z0,
                                   double x1, double y1, double z1) {
            if (x1 - x0 > 1e-4 && y1 - y0 > 1e-4 && z1 - z0 > 1e-4) {
                boxes.add(new AABB(x0, y0, z0, x1, y1, z1));
            }
        }
    }
}
