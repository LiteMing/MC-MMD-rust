package com.shiroha.mmdskin.surface;

import java.util.List;
import com.shiroha.mmdskin.surface.SurfaceCanvasGrid.Stroke;

import static com.shiroha.mmdskin.surface.SurfaceCanvasGrid.distanceToSegment;

/** Estimates drawable coverage where the coarse canvas cells cannot report a hit. */
final class SurfaceCanvasStrokeCoverage {
    private static final double TEXEL_STEP = 1.0 / 255;
    private static final int[] SIGNS = {-1, 1};

    private SurfaceCanvasStrokeCoverage() {}

    static Removal erase(List<Stroke> strokes, String material, int mask, int brush, double ax, double ay, double az,
                          double bx, double by, double bz, double radius, double strength) {
        Stroke eraser = new Stroke(material, mask, brush, ax, ay, az, bx, by, bz, radius, strength, 0, 0, 4);
        int available = 0;
        for (Stroke stroke : strokes) {
            if (stroke.operation() < 3 && matches(material, stroke.material())) available |= stroke.channel();
        }
        int channels = mask & available;
        return new Removal((channels & 1) == 0 ? 0 : removal(strokes, eraser, 1),
                (channels & 2) == 0 ? 0 : removal(strokes, eraser, 2),
                (channels & 16) == 0 ? Sample.EMPTY : paintRemoval(strokes, eraser));
    }

    private static float removal(List<Stroke> strokes, Stroke eraser, int channel) {
        return findRemoval(strokes, eraser, channel).amount();
    }

    private static Sample paintRemoval(List<Stroke> strokes, Stroke eraser) {
        return findRemoval(strokes, eraser, 16);
    }

    private static Sample findRemoval(List<Stroke> strokes, Stroke eraser, int channel) {
        double dx = eraser.bx() - eraser.ax(), dy = eraser.by() - eraser.ay(), dz = eraser.bz() - eraser.az();
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        int steps = Math.min(32, (int) Math.ceil(length / (eraser.radius() * .5)));
        double offset = eraser.radius() * .5;
        for (int i = 0; i <= steps; i++) {
            double t = steps == 0 ? 0 : (double) i / steps;
            double x = eraser.ax() + t * dx, y = eraser.ay() + t * dy, z = eraser.az() + t * dz;
            Sample center = removalAt(strokes, eraser, channel, x, y, z);
            if (center.amount >= TEXEL_STEP) return center;
            for (int sign : SIGNS) {
                double step = sign * offset;
                Sample nearby = removalAt(strokes, eraser, channel, x + step, y, z);
                if (nearby.amount >= TEXEL_STEP) return nearby;
                nearby = removalAt(strokes, eraser, channel, x, y + step, z);
                if (nearby.amount >= TEXEL_STEP) return nearby;
                nearby = removalAt(strokes, eraser, channel, x, y, z + step);
                if (nearby.amount >= TEXEL_STEP) return nearby;
            }
        }
        // A narrow painted line can sit between the eraser's sample points.
        for (Stroke stroke : strokes) {
            if (stroke.operation() != 0 || stroke.channel() != channel || !matches(eraser.material(), stroke.material())) continue;
            double sx = stroke.bx() - stroke.ax(), sy = stroke.by() - stroke.ay(), sz = stroke.bz() - stroke.az();
            double span = Math.sqrt(sx * sx + sy * sy + sz * sz);
            int samples = Math.min(32, (int) Math.ceil(span / (eraser.radius() * .5)));
            for (int i = 0; i <= samples; i++) {
                double t = samples == 0 ? 0 : (double) i / samples;
                double x = stroke.ax() + t * sx, y = stroke.ay() + t * sy, z = stroke.az() + t * sz;
                if (amountAt(eraser, x, y, z) < TEXEL_STEP) continue;
                Sample removed = removalAt(strokes, eraser, channel, x, y, z);
                if (removed.amount >= TEXEL_STEP) return removed;
            }
        }
        return Sample.EMPTY;
    }

    private static Sample removalAt(List<Stroke> strokes, Stroke eraser, int channel, double x, double y, double z) {
        double coverage = 0;
        double r = 0, g = 0, b = 0;
        for (Stroke stroke : strokes) {
            if (stroke.channel() != channel || !matches(eraser.material(), stroke.material())) continue;
            double amount = amountAt(stroke, x, y, z);
            if (channel == 16 && amount > 0) {
                if (stroke.operation() == 0) {
                    r = r * (1 - amount) + ((stroke.rgb() >> 16) & 255) * amount;
                    g = g * (1 - amount) + ((stroke.rgb() >> 8) & 255) * amount;
                    b = b * (1 - amount) + (stroke.rgb() & 255) * amount;
                } else if (stroke.operation() == 3) {
                    r *= 1 - amount;
                    g *= 1 - amount;
                    b *= 1 - amount;
                }
            }
            coverage = switch (stroke.operation()) {
                case 0, 1 -> coverage + amount * (1 - coverage);
                case 3 -> coverage * (1 - amount);
                case 4 -> Math.max(0, coverage - amount);
                default -> coverage;
            };
        }
        double amount = amountAt(eraser, x, y, z);
        if (coverage == 0 || amount == 0) return Sample.EMPTY;
        int rgb = channel == 16 ? (int) Math.round(r / coverage) << 16 | (int) Math.round(g / coverage) << 8
                | (int) Math.round(b / coverage) : 0;
        return new Sample((float) (channel == 16 ? coverage * amount : Math.min(coverage, amount)), rgb);
    }

    private static double amountAt(Stroke stroke, double x, double y, double z) {
        if (stroke.operation() == 1) {
            return stroke.strength() * smoothStep(stroke.ay() - .04, stroke.ay() + .04, y)
                    * (1 - smoothStep(stroke.by() - .04, stroke.by() + .04, y));
        }
        double d = distanceToSegment(x, y, z, stroke.ax(), stroke.ay(), stroke.az(), stroke.bx(), stroke.by(), stroke.bz());
        // Use the lower end of the shader's sponge falloff so the CPU won't stop erasing early.
        double strength = strokeAmount(stroke, d);
        if (stroke.brush() == 2) {
            double tipY = stroke.by() - stroke.radius() * 2;
            double dripDistance = distanceToSegment(x, y, z, stroke.bx(), stroke.by(), stroke.bz(), stroke.bx(), tipY, stroke.bz());
            double tipDistance = Math.sqrt(Math.pow(x - stroke.bx(), 2) + Math.pow(y - tipY, 2) + Math.pow(z - stroke.bz(), 2));
            double drip = 1 - smoothStep(stroke.radius() * .2624, stroke.radius() * .32, dripDistance);
            double tip = 1 - smoothStep(stroke.radius() * .32, stroke.radius() * .48, tipDistance);
            strength = Math.max(strength, Math.max(drip, tip) * clamp(stroke.strength()));
        }
        return strength;
    }

    private static double strokeAmount(Stroke stroke, double distance) {
        double core = switch (stroke.brush()) {
            case 3 -> .94;
            case 4 -> .25;
            default -> .82;
        };
        return (1 - smoothStep(stroke.radius() * core, stroke.radius(), distance))
                * clamp(stroke.strength()) * (stroke.brush() == 4 ? .75 : 1);
    }

    private static double smoothStep(double lo, double hi, double value) {
        double t = hi > lo ? clamp((value - lo) / (hi - lo)) : (value < lo ? 0 : 1);
        return t * t * (3 - 2 * t);
    }

    private static double clamp(double value) {
        return Math.max(0, Math.min(1, value));
    }

    private static boolean matches(String requested, String material) {
        return requested.equals("*") || material.equals("*") || requested.equals(material);
    }

    record Sample(float amount, int rgb) { private static final Sample EMPTY = new Sample(0, 0); }
    record Removal(float dirt, float blood, Sample paint) {}
}
