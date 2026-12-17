package com.shiroha.mmdskin.surface;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;

/**
 * A discrete rest-space mark drawn per fragment by the material shaders. Styles 1-5 are the preset analytic looks
 * (cut, bruise, burn, puncture, pad) of an ellipsoid at (x, y, z) with radii (rx, ry, rz); {@link #STRIP} is a band
 * along a polyline. MmdSkin gives the styles no gameplay meaning.
 *
 * <p>{@code normal} (unit, or empty) is the surface normal at the centre: with it, rx runs along the horizontal
 * tangent, ry along the surface towards up and rz along the normal, so a mark keeps its shape on skin facing any
 * way; without it the shape lies in the rest xy plane. A strip has {@code points} (x, y, z each, 2-32 points),
 * matching {@code pointNormals}, a {@code halfWidth}, an optional resource-pack {@code texture} with its
 * {@code uv} rectangle (u0, v0, u1, v1; the v span runs across the band, the u span repeats along it), and a
 * {@code relief} that bumps the shading normal by the band's profile and the texture's lightness (0 = flat).
 *
 * <p>{@code fillGaps} (strips only, rest units squared, 0 = off) opts a strip into gap filling: small patches of
 * its material that no such strip covers but that they enclose are drawn over too, with the look of the nearest
 * one (see {@code SurfaceDecalGaps}). {@link #GAP_FILL} marks those derived fills on the client; they are never
 * saved or sent.
 */
public record Decal(String material, int style, double x, double y, double z,
                    double rx, double ry, double rz, int rgb, double opacity, double jagged, int seed,
                    float[] normal, float[] points, float[] pointNormals, double halfWidth,
                    String texture, float[] uv, double relief, double fillGaps) {
    public static final int STRIP = 6, PINCH_BLUSH = 7, MAX_POINTS = 32;
    /** Largest gap area a strip may ask to fill, and the value marking a derived fill. */
    public static final double MAX_FILL_GAPS = 4, GAP_FILL = -1;
    private static final float[] NONE = new float[0];

    public Decal {
        if (material == null || material.isBlank()) throw new IllegalArgumentException("decal material");
        if (style < 1 || style > PINCH_BLUSH) throw new IllegalArgumentException("decal style " + style);
        normal = unit(normal);
        points = points == null ? NONE : points.clone();
        pointNormals = pointNormals == null ? NONE : pointNormals.clone();
        uv = uv == null ? NONE : uv.clone();
        if (!finite(x, y, z, rx, ry, rz, opacity, jagged, halfWidth, relief)) throw new IllegalArgumentException("decal number");
        if (style == STRIP) {
            if (points.length < 6 || points.length % 3 != 0 || points.length > MAX_POINTS * 3 || !finite(points))
                throw new IllegalArgumentException("strip points");
            if (pointNormals.length != points.length || !finite(pointNormals)) throw new IllegalArgumentException("strip normals");
            if (!(halfWidth > 0 && halfWidth <= 2)) throw new IllegalArgumentException("strip width");
            if (texture != null && (texture.isBlank() || ResourceLocation.tryParse(texture) == null))
                throw new IllegalArgumentException("strip texture");
            if (texture != null && (uv.length != 4 || !finite(uv) || uv[0] < 0 || uv[1] < 0 || uv[2] > 1 || uv[3] > 1
                    || uv[2] <= uv[0] || uv[3] <= uv[1])) throw new IllegalArgumentException("strip uv");
            // The first point stands for the strip where a single position is asked for.
            x = points[0]; y = points[1]; z = points[2];
            rx = ry = rz = halfWidth;
        } else {
            if (points.length != 0 || texture != null) throw new IllegalArgumentException("only strips have points or a texture");
            if (!(rx > 0 && ry > 0 && rz > 0 && rx <= 8 && ry <= 8 && rz <= 8)) throw new IllegalArgumentException("decal radii");
        }
        if (!(relief >= 0 && relief <= 4)) throw new IllegalArgumentException("decal relief");
        if (!(fillGaps == GAP_FILL || fillGaps >= 0 && fillGaps <= MAX_FILL_GAPS)) throw new IllegalArgumentException("decal fillGaps");
        if (style != STRIP) fillGaps = 0;
        opacity = Math.max(0, Math.min(1, opacity));
        jagged = Math.max(0, Math.min(1, jagged));
    }

    /** A decal that does not take part in gap filling. */
    public Decal(String material, int style, double x, double y, double z,
                 double rx, double ry, double rz, int rgb, double opacity, double jagged, int seed,
                 float[] normal, float[] points, float[] pointNormals, double halfWidth,
                 String texture, float[] uv, double relief) {
        this(material, style, x, y, z, rx, ry, rz, rgb, opacity, jagged, seed, normal, points, pointNormals, halfWidth,
                texture, uv, relief, 0);
    }

    /** A preset-style mark without a surface normal: lies in the rest xy plane. */
    public static Decal mark(String material, int style, double x, double y, double z, double rx, double ry, double rz,
                             int rgb, double opacity, double jagged, int seed) {
        return new Decal(material, style, x, y, z, rx, ry, rz, rgb, opacity, jagged, seed, null, null, null, 0, null, null, 0);
    }

    /** A strip that asks for gap filling: {@link #fillGaps} above 0. */
    public boolean fillsGaps() { return fillGaps > 0; }
    /** A fill derived on the client for the gaps of {@link #fillsGaps} strips. */
    public boolean isGapFill() { return fillGaps == GAP_FILL; }

    @Override public boolean equals(Object o) {
        return o instanceof Decal d && style == d.style && rgb == d.rgb && seed == d.seed && material.equals(d.material)
                && Double.compare(x, d.x) == 0 && Double.compare(y, d.y) == 0 && Double.compare(z, d.z) == 0
                && Double.compare(rx, d.rx) == 0 && Double.compare(ry, d.ry) == 0 && Double.compare(rz, d.rz) == 0
                && Double.compare(opacity, d.opacity) == 0 && Double.compare(jagged, d.jagged) == 0
                && Double.compare(halfWidth, d.halfWidth) == 0 && Double.compare(relief, d.relief) == 0
                && Double.compare(fillGaps, d.fillGaps) == 0
                && java.util.Objects.equals(texture, d.texture) && java.util.Arrays.equals(normal, d.normal)
                && java.util.Arrays.equals(points, d.points) && java.util.Arrays.equals(pointNormals, d.pointNormals)
                && java.util.Arrays.equals(uv, d.uv);
    }

    @Override public int hashCode() {
        return java.util.Objects.hash(material, style, x, y, z, seed, java.util.Arrays.hashCode(points));
    }

    public boolean isStrip() { return style == STRIP; }
    public int pointCount() { return points.length / 3; }

    public CompoundTag toTag() {
        CompoundTag tag = new CompoundTag();
        tag.putString("m", material); tag.putInt("style", style);
        tag.putDouble("x", x); tag.putDouble("y", y); tag.putDouble("z", z);
        tag.putDouble("rx", rx); tag.putDouble("ry", ry); tag.putDouble("rz", rz);
        tag.putInt("rgb", rgb); tag.putDouble("opacity", opacity); tag.putDouble("jagged", jagged); tag.putInt("seed", seed);
        if (normal.length == 3) tag.put("n", floats(normal));
        if (relief > 0) tag.putDouble("relief", relief);
        if (fillGaps > 0) tag.putDouble("fill", fillGaps);
        if (style == STRIP) {
            tag.put("pts", floats(points)); tag.put("pns", floats(pointNormals)); tag.putDouble("w", halfWidth);
            if (texture != null) { tag.putString("tex", texture); tag.put("uv", floats(uv)); }
        }
        return tag;
    }

    /** Null for a tag that does not describe a valid decal. */
    public static Decal fromTag(CompoundTag t) {
        try {
            return new Decal(t.getString("m"), t.getInt("style"), t.getDouble("x"), t.getDouble("y"), t.getDouble("z"),
                    t.getDouble("rx"), t.getDouble("ry"), t.getDouble("rz"), t.getInt("rgb"), t.getDouble("opacity"),
                    t.getDouble("jagged"), t.getInt("seed"), floats(t, "n"), floats(t, "pts"), floats(t, "pns"),
                    t.getDouble("w"), t.contains("tex", Tag.TAG_STRING) ? t.getString("tex") : null, floats(t, "uv"),
                    t.getDouble("relief"), Math.max(0, t.getDouble("fill")));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    public static float[] floats(CompoundTag tag, String key) {
        if (!tag.contains(key, Tag.TAG_LIST)) return NONE;
        ListTag list = tag.getList(key, Tag.TAG_FLOAT);
        float[] out = new float[list.size()];
        for (int i = 0; i < out.length; i++) out[i] = list.getFloat(i);
        return out;
    }

    private static ListTag floats(float[] values) {
        ListTag list = new ListTag();
        for (float v : values) list.add(FloatTag.valueOf(v));
        return list;
    }

    private static float[] unit(float[] n) {
        if (n == null || n.length == 0) return NONE;
        if (n.length != 3 || !finite(n)) throw new IllegalArgumentException("decal normal");
        double length = Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
        if (length < 1e-4) return NONE;
        return new float[]{(float) (n[0] / length), (float) (n[1] / length), (float) (n[2] / length)};
    }

    private static boolean finite(double... values) {
        for (double v : values) if (!Double.isFinite(v)) return false;
        return true;
    }

    private static boolean finite(float[] values) {
        for (float v : values) if (!Float.isFinite(v)) return false;
        return true;
    }
}
