package com.shiroha.mmdskin.surface;

import com.shiroha.mmdskin.surface.SurfaceCanvasGrid.Stroke;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import static com.shiroha.mmdskin.surface.SurfaceCanvasGrid.distanceToSegment;

/**
 * Drops replay strokes that no longer change the rendered canvas, so erasing never grows the history without bound.
 * <ul>
 *   <li>A source stroke whose whole footprint ends below {@link #RESIDUE} after every later stroke is invisible.
 *       Coverage is monotone in every source, so dropping several such strokes together keeps every other point
 *       at or below its old value.</li>
 *   <li>An eraser that no earlier kept source of its channel touches has nothing to remove.</li>
 *   <li>Past {@link #MAX_STROKES}, the oldest sources go first, as the per-channel source caps already do.</li>
 * </ul>
 * The CPU falloffs mirror {@code surface_canvas_stamp.frag.glsl}, rounded so sources are over- and erasers
 * under-estimated: a stroke is only dropped when the GPU result is at least as faint.
 */
final class SurfaceCanvasCompaction {
    /** Remaining coverage below this is invisible on the 8-bit canvas. */
    static final double RESIDUE = 6.0 / 255;
    static final int MAX_STROKES = 2048;
    /** {@code surface_canvas_stamp.frag.glsl} discards fragments at or below this amount, and amount <= strength. */
    static final double SHADER_DISCARD = .001;

    private SurfaceCanvasCompaction() {}

    /**
     * Compacts {@code strokes} in place. {@code changed} are strokes added or modified since the last pass and
     * {@code evicted} sources removed elsewhere since then; only strokes that touch them are re-examined.
     * {@code full} re-examines everything (used on load). Returns true when anything was removed.
     */
    static boolean compact(List<Stroke> strokes, Collection<Stroke> changed, Collection<Stroke> evicted, boolean full) {
        Set<Stroke> drop = identitySet();
        for (Stroke stroke : strokes) if (noEffect(stroke)) drop.add(stroke);

        Set<Stroke> recent = identitySet();
        recent.addAll(changed);
        for (Stroke source : strokes) {
            if (source.operation() != 0 || drop.contains(source) || "*".equals(source.material())) continue;
            if (!full && !recent.contains(source) && !touchesAny(source, recent)) continue;
            if (invisible(source, strokes, drop)) drop.add(source);
        }

        Set<Stroke> gone = identitySet();
        gone.addAll(drop);
        gone.addAll(evicted);
        boolean removed = !drop.isEmpty();
        if (removed) strokes.removeIf(drop::contains);
        removed |= dropOrphanErasers(strokes, recent, gone, full);

        if (strokes.size() > MAX_STROKES) {
            Set<Stroke> oldest = identitySet();
            int excess = strokes.size() - MAX_STROKES;
            for (Stroke stroke : strokes) {
                if (oldest.size() >= excess) break;
                if (stroke.operation() == 0) oldest.add(stroke);
            }
            strokes.removeIf(oldest::contains);
            dropOrphanErasers(strokes, Set.of(), oldest, false);
            removed = true;
        }
        return removed;
    }

    /** Erasers that are new or touched a removed source stay only while an earlier source of theirs remains. */
    private static boolean dropOrphanErasers(List<Stroke> strokes, Set<Stroke> recent, Set<Stroke> gone, boolean full) {
        Set<Stroke> orphans = identitySet();
        for (int i = 0; i < strokes.size(); i++) {
            Stroke eraser = strokes.get(i);
            if (eraser.operation() != 3 && eraser.operation() != 4) continue;
            if (!full && !recent.contains(eraser) && !touchesAny(eraser, gone)) continue;
            boolean useful = false;
            for (int j = 0; j < i && !useful; j++) {
                Stroke prior = strokes.get(j);
                useful = (prior.operation() == 0 || prior.operation() == 1) && !orphans.contains(prior)
                        && prior.channel() == eraser.channel() && matches(eraser.material(), prior.material())
                        && touches(eraser, prior);
            }
            if (!useful) orphans.add(eraser);
        }
        if (orphans.isEmpty()) return false;
        strokes.removeIf(orphans::contains);
        return true;
    }

    private static boolean noEffect(Stroke stroke) {
        int op = stroke.operation();
        if (op == 1) return !(stroke.strength() > SHADER_DISCARD);
        if (op == 0 || op == 3 || op == 4) return !(stroke.strength() > SHADER_DISCARD) || !(stroke.radius() > 0);
        return false;
    }

    private static boolean invisible(Stroke source, List<Stroke> strokes, Set<Stroke> drop) {
        List<Stroke> near = new ArrayList<>();
        for (Stroke stroke : strokes) {
            if (drop.contains(stroke) || stroke.channel() != source.channel()
                    || !matches(source.material(), stroke.material())) continue;
            if (stroke == source || touches(source, stroke)) near.add(stroke);
        }
        for (double[] p : samples(source)) {
            if (coverage(near, p[0], p[1], p[2]) >= RESIDUE) return false;
        }
        return true;
    }

    /** Points across the source footprint: the centerline, a ring at 0.6 r and the drip of a drip brush. */
    static List<double[]> samples(Stroke s) {
        double r = s.radius(), dx = s.bx() - s.ax(), dy = s.by() - s.ay(), dz = s.bz() - s.az();
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz), o = r * .6;
        int steps = Math.max(1, Math.min(48, (int) Math.ceil(length / (r * .5))));
        double[][] offsets = {{0, 0, 0}, {o, 0, 0}, {-o, 0, 0}, {0, o, 0}, {0, -o, 0}, {0, 0, o}, {0, 0, -o}};
        List<double[]> points = new ArrayList<>((steps + 1) * offsets.length + 6);
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            double x = s.ax() + t * dx, y = s.ay() + t * dy, z = s.az() + t * dz;
            for (double[] offset : offsets) points.add(new double[]{x + offset[0], y + offset[1], z + offset[2]});
        }
        if (s.brush() == 2) {
            for (int i = 1; i <= 5; i++) points.add(new double[]{s.bx(), s.by() - r * 2 * i / 5.0, s.bz()});
        }
        return points;
    }

    /** Final replayed coverage at a point, over strokes that already share the channel and material. */
    static double coverage(List<Stroke> strokes, double x, double y, double z) {
        double coverage = 0;
        for (Stroke stroke : strokes) {
            int op = stroke.operation();
            double amount = amount(stroke, x, y, z, op == 3 || op == 4);
            if (amount <= 0) continue;
            coverage = switch (op) {
                case 0, 1 -> coverage + amount * (1 - coverage);
                case 3 -> coverage * (1 - amount);
                case 4 -> Math.max(0, coverage - amount);
                default -> coverage;
            };
        }
        return coverage;
    }

    /** Shader coverage times strength. Noise terms take their upper bound for sources and lower bound for erasers. */
    static double amount(Stroke s, double x, double y, double z, boolean eraser) {
        double strength = clamp(s.strength());
        if (s.operation() == 1) {
            return strength * smoothStep(s.ay() - .04, s.ay() + .04, y) * (1 - smoothStep(s.by() - .04, s.by() + .04, y));
        }
        double r = s.radius();
        if (!(r > 0)) return 0;
        double d = distanceToSegment(x, y, z, s.ax(), s.ay(), s.az(), s.bx(), s.by(), s.bz());
        int brush = s.brush();
        double core = brush == 3 ? .94 : brush == 4 ? .25 : .82;
        double coverage = 1 - smoothStep(r * core, r, d);
        if (brush == 2) {
            double tipY = s.by() - r * 2;
            double drip = 1 - smoothStep(r * .82 * .32, r * .32,
                    distanceToSegment(x, y, z, s.bx(), s.by(), s.bz(), s.bx(), tipY, s.bz()));
            double tipDistance = Math.sqrt(square(x - s.bx()) + square(y - tipY) + square(z - s.bz()));
            coverage = Math.max(coverage, Math.max(drip, 1 - smoothStep(r * .32, r * .48, tipDistance)));
        }
        if (eraser) {
            if (brush == 1) coverage = 0;
            else if (brush == 4) coverage *= .75;
            else if (brush == 5) coverage *= .56;
        }
        return clamp(coverage * strength);
    }

    static boolean touches(Stroke a, Stroke b) {
        if (a.operation() == 1 || b.operation() == 1) {
            if (a.operation() == 1 && b.operation() == 1) return true;
            Stroke band = a.operation() == 1 ? a : b, other = band == a ? b : a;
            double reach = reach(other);
            return Math.max(other.ay(), other.by()) + reach >= band.ay() - .04
                    && Math.min(other.ay(), other.by()) - reach - (other.brush() == 2 ? other.radius() * 2.5 : 0) <= band.by() + .04;
        }
        return segmentDistance(a, b) < reach(a) + reach(b);
    }

    private static boolean touchesAny(Stroke stroke, Collection<Stroke> others) {
        for (Stroke other : others) {
            if (other == stroke || other.channel() != stroke.channel() || !matches(stroke.material(), other.material())) continue;
            if (touches(stroke, other)) return true;
        }
        return false;
    }

    /** Radius around the segment, with the drip brush's tail below its end point. */
    private static double reach(Stroke s) { return s.radius() * (s.brush() == 2 ? 2.5 : 1) + 1e-6; }

    /** Closest distance between two stroke segments. */
    static double segmentDistance(Stroke a, Stroke b) {
        double d1x = a.bx() - a.ax(), d1y = a.by() - a.ay(), d1z = a.bz() - a.az();
        double d2x = b.bx() - b.ax(), d2y = b.by() - b.ay(), d2z = b.bz() - b.az();
        double rx = a.ax() - b.ax(), ry = a.ay() - b.ay(), rz = a.az() - b.az();
        double aa = d1x * d1x + d1y * d1y + d1z * d1z, ee = d2x * d2x + d2y * d2y + d2z * d2z;
        double f = d2x * rx + d2y * ry + d2z * rz, s, t;
        if (aa <= 1e-12 && ee <= 1e-12) { s = 0; t = 0; }
        else if (aa <= 1e-12) { s = 0; t = clamp(f / ee); }
        else {
            double c = d1x * rx + d1y * ry + d1z * rz;
            if (ee <= 1e-12) { t = 0; s = clamp(-c / aa); }
            else {
                double bb = d1x * d2x + d1y * d2y + d1z * d2z, denominator = aa * ee - bb * bb;
                s = denominator > 1e-12 ? clamp((bb * f - c * ee) / denominator) : 0;
                t = (bb * s + f) / ee;
                if (t < 0) { t = 0; s = clamp(-c / aa); }
                else if (t > 1) { t = 1; s = clamp((bb - c) / aa); }
            }
        }
        double px = a.ax() + d1x * s - (b.ax() + d2x * t), py = a.ay() + d1y * s - (b.ay() + d2y * t);
        double pz = a.az() + d1z * s - (b.az() + d2z * t);
        return Math.sqrt(px * px + py * py + pz * pz);
    }

    static boolean matches(String a, String b) { return a.equals("*") || b.equals("*") || a.equals(b); }

    private static Set<Stroke> identitySet() { return Collections.newSetFromMap(new IdentityHashMap<>()); }

    private static double smoothStep(double lo, double hi, double value) {
        double t = hi > lo ? clamp((value - lo) / (hi - lo)) : (value < lo ? 0 : 1);
        return t * t * (3 - 2 * t);
    }

    private static double clamp(double value) { return Math.max(0, Math.min(1, value)); }

    private static double square(double value) { return value * value; }
}
