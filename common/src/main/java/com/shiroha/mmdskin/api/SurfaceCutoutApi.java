package com.shiroha.mmdskin.api;

import com.google.common.collect.MapMaker;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleSupplier;
import net.minecraft.world.entity.Entity;

/**
 * Client-side cutouts in the same undeformed model space as rest space. Every pass (Toon, outline, Iris material and
 * shadow, mending guide) draws them through a rest-space index grid, so the count does not affect fragment cost.
 * A shader pack that cannot compile the grid keeps a uniform loop over the first 24 per material.
 */
public final class SurfaceCutoutApi {
    /** Guard against runaway callers only; it is not a rendering budget. */
    public static final int LIMIT = 4096;
    /** Logical cut paths per entity. One path may contain up to {@link #PATH_POINT_LIMIT} surface samples. */
    public static final int PATH_LIMIT = 16;
    public static final int PATH_POINT_LIMIT = 64;
    private static final Map<Entity, List<Patch>> PATCHES = new MapMaker().weakKeys().makeMap();
    private static final Map<Entity, List<PathCutout>> PATHS = new MapMaker().weakKeys().makeMap();

    private SurfaceCutoutApi() {}

    /**
     * Time-driven growth and edge glow, evaluated by the shaders so the patch list (and its index grid) stays the same
     * while it plays. Radii scale from {@code growFrom} to 1 over {@code growTicks} from {@code start} (ease-out).
     * The edge band glows between the two packed RGB24 colours with a flowing noise while growing and fades over
     * {@code coolTicks} after; {@code glow} scales the emission (0 = colour only, no glow).
     * Times are client game ticks including the partial tick.
     */
    public record Animation(double start, float growTicks, float growFrom, float coolTicks, int glowLow, int glowHigh, float glow) {
        public float scaleAt(double now) {
            if (!(growTicks > 0)) return 1;
            double t = Math.max(0, Math.min(1, (now - start) / growTicks));
            double ease = 1 - (1 - t) * (1 - t);
            return (float) (growFrom + (1 - growFrom) * ease);
        }
        public float heatAt(double now) {
            double age = now - start;
            if (age < 0) return 1;
            if (age < growTicks) return 1;
            return coolTicks > 0 ? (float) Math.max(0, 1 - (age - growTicks) / coolTicks) : 0;
        }
        public boolean finishedAt(double now) { return now - start >= growTicks + Math.max(0, coolTicks); }
    }

    private static DoubleSupplier clock = SurfaceCutoutApi::clientTicks;
    private static double timeBase = Double.NaN;

    /** Client game time plus the partial tick; 0 without a client level. */
    private static double clientTicks() {
        try {
            var mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.level == null) return 0;
            return mc.level.getGameTime() + mc.getFrameTime();
        } catch (RuntimeException | LinkageError serverSide) {
            return 0;
        }
    }

    /** Replaces the animation clock, for tests and embedding; null restores the client clock. */
    public static synchronized void setClock(DoubleSupplier ticks) {
        clock = ticks == null ? SurfaceCutoutApi::clientTicks : ticks;
        timeBase = Double.NaN;
    }

    public static synchronized double now() { return clock.getAsDouble(); }

    /**
     * Origin of the float time the shaders see: animation starts are uploaded relative to it so floats keep tick
     * precision. Moves (and the caller must rebuild uploads) when the clock leaves +-4M ticks of it.
     */
    public static synchronized double timeBase() {
        double now = now();
        if (Double.isNaN(timeBase) || Math.abs(now - timeBase) > 4_000_000) timeBase = Math.floor(now);
        return timeBase;
    }

    /**
     * Starts growth and glow on an existing patch, from now. Returns false when no patch has this model and key.
     * Calling it again restarts the animation; {@link #putMaterials} replaces the patch and drops it.
     */
    public static boolean animate(Entity entity, String model, String key, float growFrom, float growTicks,
                                  float coolTicks, int glowLow, int glowHigh, float glow) {
        if (entity == null || !validName(model) || !validName(key)
                || !(growFrom > 0 && growFrom <= 1) || !(growTicks >= 0 && growTicks <= 1200)
                || !(coolTicks >= 0 && coolTicks <= 1200) || !(glow >= 0 && glow <= 4)
                || (glowLow & 0xff000000) != 0 || (glowHigh & 0xff000000) != 0) return false;
        var animation = new Animation(now(), growTicks, growFrom, coolTicks, glowLow, glowHigh, glow);
        synchronized (PATCHES) {
            var current = PATCHES.get(entity);
            if (current == null) return false;
            var next = new ArrayList<Patch>(current.size());
            boolean found = false;
            for (var p : current) {
                if (p.model().equals(model) && p.key().equals(key)) { next.add(p.animated(animation)); found = true; }
                else next.add(p);
            }
            if (found) PATCHES.put(entity, List.copyOf(next));
            return found;
        }
    }

    /**
     * {@code nx, ny, nz} is the unit surface normal at the hit and {@code thickness} the half-thickness of the
     * cut along it. Thickness 0 cuts the whole ellipsoid, as patches did before 0.9.40.
     */
    public record Patch(String model, String key, Set<String> materials, float x, float y, float z,
                        float rx, float ry, float rz, float strength, float jagged,
                        float edgeWidth, int edgeRgb, int seed, float nx, float ny, float nz, float thickness,
                        Animation animation) {
        public Patch {
            materials = Set.copyOf(materials);
        }

        public Patch(String model, String key, Set<String> materials, float x, float y, float z,
                     float rx, float ry, float rz, float strength, float jagged, float edgeWidth, int edgeRgb, int seed,
                     float nx, float ny, float nz, float thickness) {
            this(model, key, materials, x, y, z, rx, ry, rz, strength, jagged, edgeWidth, edgeRgb, seed, nx, ny, nz, thickness, null);
        }

        /** A copy with this animation; for tests and callers that build patch lists themselves. */
        public Patch animatedForTest(Animation next) { return animated(next); }

        Patch animated(Animation next) {
            return new Patch(model, key, materials, x, y, z, rx, ry, rz, strength, jagged, edgeWidth, edgeRgb, seed,
                    nx, ny, nz, thickness, next);
        }

        public Patch(String model, String key, Set<String> materials, float x, float y, float z,
                     float rx, float ry, float rz, float strength, float jagged, float edgeWidth, int edgeRgb, int seed) {
            this(model, key, materials, x, y, z, rx, ry, rz, strength, jagged, edgeWidth, edgeRgb, seed, 0, 0, 0, 0);
        }

        /** Distance from {@code (px, py, pz)} to the cut plane, or 0 for a patch without a plane. */
        public float planeDistance(float px, float py, float pz) {
            return thickness > 0 ? Math.abs((px - x) * nx + (py - y) * ny + (pz - z) * nz) : 0;
        }

        public boolean matches(String model, String material) {
            return this.model.equals(model) && material != null && materials.contains(material);
        }
    }

    /** A single narrow cut following a sampled line on one or more garment materials. */
    public record PathCutout(String model, String key, Set<String> materials, float[] points, float[] normals,
                             float halfWidth, float halfThickness, float edgeWidth, int edgeRgb) {
        public PathCutout {
            materials = Set.copyOf(materials);
            points = points.clone();
            normals = normals.clone();
        }

        @Override public float[] points() { return points.clone(); }
        @Override public float[] normals() { return normals.clone(); }

        public int segmentCount() { return points.length / 3 - 1; }

        /** Returns the path as at most {@code maxSegments} line pieces, resampling only when a shader fallback needs it. */
        public List<CutSegment> segments(int maxSegments) {
            int count = Math.min(segmentCount(), maxSegments);
            if (count <= 0) return List.of();
            float[] sampledPoints = new float[(count + 1) * 3], sampledNormals = new float[sampledPoints.length];
            if (count == segmentCount()) {
                System.arraycopy(points, 0, sampledPoints, 0, points.length);
                System.arraycopy(normals, 0, sampledNormals, 0, normals.length);
            } else {
                float[] cumulative = new float[points.length / 3];
                for (int i = 1; i < cumulative.length; i++) {
                    int a = (i - 1) * 3, b = i * 3;
                    float dx = points[b] - points[a], dy = points[b + 1] - points[a + 1], dz = points[b + 2] - points[a + 2];
                    cumulative[i] = cumulative[i - 1] + (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                }
                float total = cumulative[cumulative.length - 1];
                int segment = 0;
                for (int sample = 0; sample <= count; sample++) {
                    float target = total * sample / count;
                    while (segment + 1 < cumulative.length - 1 && cumulative[segment + 1] < target) segment++;
                    int a = segment * 3, b = a + 3;
                    float span = cumulative[segment + 1] - cumulative[segment];
                    float t = span > 1e-8f ? (target - cumulative[segment]) / span : 0;
                    int out = sample * 3;
                    for (int axis = 0; axis < 3; axis++) sampledPoints[out + axis] = points[a + axis] + (points[b + axis] - points[a + axis]) * t;
                    float nx = normals[a] + (normals[b] - normals[a]) * t;
                    float ny = normals[a + 1] + (normals[b + 1] - normals[a + 1]) * t;
                    float nz = normals[a + 2] + (normals[b + 2] - normals[a + 2]) * t;
                    float normalLength = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                    if (normalLength > 1e-5f) { nx /= normalLength; ny /= normalLength; nz /= normalLength; }
                    else { nx = normals[a]; ny = normals[a + 1]; nz = normals[a + 2]; }
                    sampledNormals[out] = nx; sampledNormals[out + 1] = ny; sampledNormals[out + 2] = nz;
                }
            }
            var sampled = new PathCutout(model, key, materials, sampledPoints, sampledNormals,
                    halfWidth, halfThickness, edgeWidth, edgeRgb);
            var result = new ArrayList<CutSegment>(count);
            for (int i = 0; i < count; i++) result.add(sampled.segment(i));
            return List.copyOf(result);
        }

        public CutSegment segment(int index) {
            if (index < 0 || index >= segmentCount()) throw new IndexOutOfBoundsException(index);
            int a = index * 3, b = a + 3;
            float nx = normals[a] + normals[b], ny = normals[a + 1] + normals[b + 1], nz = normals[a + 2] + normals[b + 2];
            float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (length < 1e-5f) { nx = normals[a]; ny = normals[a + 1]; nz = normals[a + 2]; }
            else { nx /= length; ny /= length; nz /= length; }
            return new CutSegment(model, key, materials,
                    points[a], points[a + 1], points[a + 2], points[b], points[b + 1], points[b + 2],
                    nx, ny, nz, halfWidth, halfThickness, edgeWidth, edgeRgb);
        }
    }

    /** One indexed render segment of a path. The plane slab keeps the opposite cloth wall intact. */
    public record CutSegment(String model, String key, Set<String> materials,
                             float ax, float ay, float az, float bx, float by, float bz,
                             float nx, float ny, float nz, float halfWidth, float halfThickness,
                             float edgeWidth, int edgeRgb) {
        public CutSegment { materials = Set.copyOf(materials); }

        public boolean matches(String model, String material) {
            return this.model.equals(model) && material != null && materials.contains(material);
        }

        /** Distance to the cut centerline within its local surface slab, or positive infinity beyond the slab. */
        public float distance(float x, float y, float z) {
            return distance(x, y, z, halfThickness);
        }

        /** Centerline distance without the slab test, used to rank path rows that share a grid cell. */
        public float distanceToCenterline(float x, float y, float z) {
            return distance(x, y, z, 0);
        }

        private float distance(float x, float y, float z, float thickness) {
            return pathDistance(x - ax, y - ay, z - az, bx - ax, by - ay, bz - az, nx, ny, nz, thickness);
        }
    }

    // Project first, then find the closest point. A 3D nearest point shifts along a sloped
    // segment when the cloth sits above the sampled centerline, breaking hairline cuts.
    static float pathDistance(float rx, float ry, float rz, float dx, float dy, float dz,
                              float nx, float ny, float nz, float thickness) {
        float rise = dx * nx + dy * ny + dz * nz;
        float depth = rx * nx + ry * ny + rz * nz;
        dx -= rise * nx; dy -= rise * ny; dz -= rise * nz;
        rx -= depth * nx; ry -= depth * ny; rz -= depth * nz;
        float lengthSquared = dx * dx + dy * dy + dz * dz;
        float t = lengthSquared > 1e-12f
                ? Math.max(0, Math.min(1, (rx * dx + ry * dy + rz * dz) / lengthSquared)) : 0;
        if (thickness > 0 && Math.abs(depth - t * rise) >= thickness) return Float.POSITIVE_INFINITY;
        rx -= t * dx; ry -= t * dy; rz -= t * dz;
        return (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
    }

    public static boolean put(Entity entity, String model, String key, String material,
                              float x, float y, float z, float rx, float ry, float rz,
                              float strength, float jagged, float edgeWidth, int edgeRgb, int seed) {
        return putMaterials(entity, model, key, new String[]{material}, x, y, z, rx, ry, rz,
                strength, jagged, edgeWidth, edgeRgb, seed);
    }

    /** Replaces the patch for this model and key. Zero strength clears it. Names match exactly. */
    public static boolean putMaterials(Entity entity, String model, String key, String[] materials,
                                       float x, float y, float z, float rx, float ry, float rz,
                                       float strength, float jagged, float edgeWidth, int edgeRgb, int seed) {
        return putMaterials(entity, model, key, materials, x, y, z, rx, ry, rz, strength, jagged, edgeWidth, edgeRgb, seed,
                0, 0, 0, 0);
    }

    /**
     * As {@link #putMaterials(Entity, String, String, String[], float, float, float, float, float, float, float,
     * float, float, int, int)}, cutting only within {@code thickness} of the surface plane through the center
     * with normal {@code (nx, ny, nz)}. Thickness 0 or a zero normal cuts the whole ellipsoid.
     */
    public static boolean putMaterials(Entity entity, String model, String key, String[] materials,
                                       float x, float y, float z, float rx, float ry, float rz,
                                       float strength, float jagged, float edgeWidth, int edgeRgb, int seed,
                                       float nx, float ny, float nz, float thickness) {
        float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (!(thickness >= 0 && thickness <= 8) || !Float.isFinite(length)) return false;
        if (thickness == 0 || length < 1e-4f) { nx = ny = nz = thickness = 0; }
        else { nx /= length; ny /= length; nz /= length; }
        if (entity == null || !entity.level().isClientSide() || entity.isRemoved()
                || !validName(model) || !validName(key) || materials == null || materials.length == 0
                || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
                || !validRadius(rx) || !validRadius(ry) || !validRadius(rz)
                || !(strength >= 0 && strength <= 1) || !(jagged >= 0 && jagged <= 1)
                || !(edgeWidth >= 0 && edgeWidth <= 0.5f) || (edgeRgb & 0xff000000) != 0) return false;

        var names = new LinkedHashSet<String>();
        for (String material : materials) {
            if (!validName(material)) return false;
            names.add(material);
        }
        var patch = new Patch(model, key, names, x, y, z, rx, ry, rz, strength, jagged, edgeWidth, edgeRgb, seed,
                nx, ny, nz, thickness);
        synchronized (PATCHES) {
            var next = new ArrayList<>(PATCHES.getOrDefault(entity, List.of()));
            next.removeIf(p -> p.model().equals(model) && p.key().equals(key));
            if (strength > 0) {
                if (next.size() >= LIMIT) return false;
                next.add(patch);
            }
            if (next.isEmpty()) PATCHES.remove(entity);
            else PATCHES.put(entity, List.copyOf(next));
            return true;
        }
    }

    public static void clear(Entity entity, String model, String key) {
        if (entity == null) return;
        synchronized (PATCHES) {
            var next = PATCHES.getOrDefault(entity, List.of()).stream()
                    .filter(p -> !(p.model().equals(model) && p.key().equals(key))).toList();
            if (next.isEmpty()) PATCHES.remove(entity);
            else PATCHES.put(entity, next);
        }
        synchronized (PATHS) {
            var next = PATHS.getOrDefault(entity, List.of()).stream()
                    .filter(path -> !(path.model().equals(model) && path.key().equals(key))).toList();
            if (next.isEmpty()) PATHS.remove(entity);
            else PATHS.put(entity, next);
        }
    }

    /** Replaces one persistent line cut. Coordinates and normals alternate by sample in the supplied flat arrays. */
    public static boolean putPathMaterials(Entity entity, String model, String key, String[] materials,
                                           float[] points, float[] normals, float halfWidth, float halfThickness,
                                           float edgeWidth, int edgeRgb) {
        var path = validatedPath(entity, model, key, materials, points, normals, halfWidth, halfThickness, edgeWidth, edgeRgb);
        if (path == null) return false;
        synchronized (PATHS) {
            var next = new ArrayList<>(PATHS.getOrDefault(entity, List.of()));
            next.removeIf(existing -> existing.model().equals(model) && existing.key().equals(key));
            if (next.size() >= PATH_LIMIT) return false;
            next.add(path);
            PATHS.put(entity, List.copyOf(next));
        }
        return true;
    }

    private static PathCutout validatedPath(Entity entity, String model, String key, String[] materials,
                                           float[] points, float[] normals, float halfWidth, float halfThickness,
                                           float edgeWidth, int edgeRgb) {
        if (entity == null || !entity.level().isClientSide() || entity.isRemoved()
                || !validName(model) || !validName(key) || materials == null || materials.length == 0 || materials.length > 64
                || points == null || points.length < 6 || points.length > PATH_POINT_LIMIT * 3 || points.length % 3 != 0
                || normals == null || normals.length != points.length
                || !(halfWidth > 0 && halfWidth <= 0.5f) || !Float.isFinite(halfWidth)
                || !(halfThickness > 0 && halfThickness <= 8) || !Float.isFinite(halfThickness)
                || !(edgeWidth >= 0 && edgeWidth <= 0.5f) || !Float.isFinite(edgeWidth)
                || (edgeRgb & 0xff000000) != 0) return null;
        var names = new LinkedHashSet<String>();
        for (String material : materials) {
            if (!validName(material)) return null;
            names.add(material);
        }
        float[] normalizedNormals = normals.clone();
        float totalLength = 0;
        for (int i = 0; i < points.length; i += 3) {
            float nx = normalizedNormals[i], ny = normalizedNormals[i + 1], nz = normalizedNormals[i + 2];
            float normalLength = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (!Float.isFinite(points[i]) || !Float.isFinite(points[i + 1]) || !Float.isFinite(points[i + 2])
                    || !Float.isFinite(normalLength) || normalLength < 1e-4f) return null;
            normalizedNormals[i] = nx / normalLength;
            normalizedNormals[i + 1] = ny / normalLength;
            normalizedNormals[i + 2] = nz / normalLength;
            if (i >= 3) {
                float dx = points[i] - points[i - 3], dy = points[i + 1] - points[i - 2], dz = points[i + 2] - points[i - 1];
                totalLength += (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            }
        }
        if (!(totalLength >= 0.05f) || !Float.isFinite(totalLength)) return null;
        return new PathCutout(model, key, names, points, normalizedNormals, halfWidth, halfThickness, edgeWidth, edgeRgb);
    }

    private record Preview(java.lang.ref.WeakReference<Entity> owner, List<PathCutout> base, List<PathCutout> combined, long expires) {}
    private static volatile Preview preview;

    /** Local reversible cut. Never enters persistence, island jobs or the fragment emission queue. */
    public static boolean previewPath(Entity entity, String model, String[] materials, float[] points, float[] normals,
                                      float width, float thickness, float edge, int rgb) {
        var path = validatedPath(entity, model, "preview", materials, points, normals, width, thickness, edge, rgb);
        if (path == null) return false;
        var base = paths(entity);
        if (base.size() >= PATH_LIMIT) return false;
        var combined = new ArrayList<>(base);
        combined.add(path);
        preview = new Preview(new java.lang.ref.WeakReference<>(entity), base, List.copyOf(combined), entity.level().getGameTime() + 100);
        return true;
    }

    public static void clearPreviewPath(Entity entity) {
        var live = preview;
        if (live != null && live.owner.get() == entity) preview = null;
    }

    public static void clearModel(Entity entity, String model) {
        if (entity == null) return;
        clearPreviewPath(entity);
        SurfaceCutoutIslands.clear(entity);
        synchronized (PATCHES) {
            var next = PATCHES.getOrDefault(entity, List.of()).stream().filter(p -> !p.model().equals(model)).toList();
            if (next.isEmpty()) PATCHES.remove(entity);
            else PATCHES.put(entity, next);
        }
        synchronized (PATHS) {
            var next = PATHS.getOrDefault(entity, List.of()).stream().filter(path -> !path.model().equals(model)).toList();
            if (next.isEmpty()) PATHS.remove(entity);
            else PATHS.put(entity, next);
        }
    }

    /**
     * Declares one piece of fabric of {@code model}: the materials that form it and rest-space points (x, y, z, ...)
     * where it hangs. Visible cloth of these materials that the entity's patches sever from every anchor is cut away
     * too, at mesh precision, by derived patches that {@link #forDraw} adds (see {@link SurfaceCutoutIslands}).
     * Without anchors, each intact piece of the mesh keeps its largest visible bit. The same material set again
     * replaces the declaration. Client side; returns false for invalid input.
     */
    public static boolean setCloth(String model, String[] materials, float[] anchors) {
        return SurfaceCutoutIslands.setCloth(model, materials, anchors);
    }

    /** Removes every cloth declared for {@code model}; its severed bits are then drawn as before. */
    public static void clearCloths(String model) {
        SurfaceCutoutIslands.clearCloths(model);
    }

    /** The caller's own patches, without derived ones. */
    public static List<Patch> patches(Entity entity) {
        if (entity == null) return List.of();
        synchronized (PATCHES) {
            return PATCHES.getOrDefault(entity, List.of());
        }
    }

    /** The entity's persistent line cuts, without derived cloth-island patches. */
    public static List<PathCutout> paths(Entity entity) {
        if (entity == null) return List.of();
        synchronized (PATHS) { return PATHS.getOrDefault(entity, List.of()); }
    }

    /** Line cuts for rendering. The returned immutable list remains stable until a path is replaced or cleared. */
    public static List<PathCutout> pathsForDraw(Entity entity) {
        var base = paths(entity);
        var live = preview;
        if (entity == null || live == null || live.owner.get() != entity) return base;
        if (!entity.isRemoved() && live.base == base && entity.level().getGameTime() < live.expires) return live.combined;
        clearPreviewPath(entity);
        return base;
    }

    /** What every pass draws: the entity's patches plus those cutting away cloth they severed (declared cloths). */
    public static List<Patch> forDraw(Entity entity) {
        return SurfaceCutoutIslands.withIslands(entity, patches(entity), paths(entity));
    }

    /** Whether either an ellipsoid or path cutout applies to {@code model}. */
    public static boolean hasCutouts(Entity entity, String model) {
        if (entity == null || model == null) return false;
        for (var patch : forDraw(entity)) if (patch.model().equals(model)) return true;
        for (var path : pathsForDraw(entity)) if (path.model().equals(model)) return true;
        return false;
    }

    private static boolean validName(String name) {
        return name != null && !name.isBlank();
    }

    private static boolean validRadius(float radius) {
        return radius > 0 && Float.isFinite(radius) && Float.isFinite(1f / radius);
    }
}
