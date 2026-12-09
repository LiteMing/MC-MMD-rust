package com.shiroha.mmdskin.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/** Local precipitation response on an exact PMX material, measured in undeformed model units.
 * Called on the client game/render thread. Adjacent segments with the same key form a stroke.
 * Strengths are 0..1. Refill is in seconds of full precipitation exposure, independently for rain and snow. */
public final class SurfaceWeatherMaskApi {
    public static final int LIMIT = 32;
    /** Doused water capsules per material bound to a draw, and per entity in total. */
    public static final int WATER_LIMIT = 16, WATER_TOTAL = 96;
    /** Doused water stays fully wet this long, then dries linearly over {@link #WATER_DRY_SECONDS}. */
    public static final float WATER_HOLD_SECONDS = 20, WATER_DRY_SECONDS = 60;
    private static final Map<Entity, Surface> surfaces = new WeakHashMap<>();
    private static final Map<Entity, Water> waters = new WeakHashMap<>();

    private SurfaceWeatherMaskApi() {}

    public static boolean stroke(Entity entity, String model, int material, String key,
                                 double ax, double ay, double az, double bx, double by, double bz,
                                 float radius, float detail, float film, float snow, float ridge, float refillSeconds) {
        if (entity == null || !entity.level().isClientSide || entity.isRemoved() || model == null
                || material < 0 || key == null || key.isBlank()
                || !(radius > 0 && radius <= 1000) || !(refillSeconds > 0 && refillSeconds <= 120)
                || !unit(detail) || !unit(film) || !unit(snow) || !unit(ridge)) return false;
        // A wiping stroke also soaks up doused water, rain or not.
        var water = waters.get(entity);
        boolean dried = film > 0 && water != null && water.model.equals(model)
                && water.absorb(material, new Vec3(ax, ay, az), new Vec3(bx, by, bz), radius, film, System.nanoTime());
        return stroke(entity, model, material, key, ax, ay, az, bx, by, bz, radius, detail, film, snow, ridge,
                refillSeconds, surfaces.get(entity)) || dried;
    }

    private static boolean stroke(Entity entity, String model, int material, String key,
                                  double ax, double ay, double az, double bx, double by, double bz, float radius,
                                  float detail, float film, float snow, float ridge, float refillSeconds, Surface surface) {
        if (surface == null || !model.equals(surface.model) || System.nanoTime() - surface.last > 1_000_000_000L)
            return false;
        var a = new Vec3(ax, ay, az);
        var b = new Vec3(bx, by, bz);
        if (!(a.lengthSqr() <= 1e12 && b.lengthSqr() <= 1e12) || a.equals(b)) return false;
        return surface.append(material, key, a, b, radius, detail, film, snow, ridge, refillSeconds);
    }

    private static boolean unit(float v) { return v >= 0 && v <= 1; }

    /** The renderer publishes its sampled exposure, including shelter and biome precipitation type. */
    public static void sampleWeather(Entity entity, String model, long now, boolean wet, boolean snowy,
                                     float rainExposure, float snowExposure) {
        if (entity == null || model == null) return;
        Surface surface = surfaces.get(entity);
        if (!wet && !snowy) {
            if (surface != null && model.equals(surface.model)) surfaces.remove(entity);
            return;
        }
        if (surface == null || !model.equals(surface.model)) {
            surface = new Surface(model);
            surfaces.put(entity, surface);
        }
        surface.update(now, wet, snowy, rainExposure, snowExposure);
    }

    /**
     * Wets a capsule of an exact PMX material as if soaked, without rain: a bucket or a wet tool. The rain
     * material then darkens it and runs beads and trails over it until it dries. Amount is 0..1.
     */
    public static boolean douse(Entity entity, String model, int material, String key,
                                double ax, double ay, double az, double bx, double by, double bz,
                                float radius, float amount) {
        if (entity == null || !entity.level().isClientSide || entity.isRemoved() || model == null || model.isBlank()
                || material < 0 || key == null || key.isBlank() || !(radius > 0 && radius <= 1000)
                || !(amount > 0 && amount <= 1)) return false;
        var a = new Vec3(ax, ay, az);
        var b = new Vec3(bx, by, bz);
        if (!(a.lengthSqr() <= 1e12 && b.lengthSqr() <= 1e12)) return false;
        var water = waters.get(entity);
        if (water == null || !water.model.equals(model)) waters.put(entity, water = new Water(model));
        return water.add(material, key, a, b, radius, amount, System.nanoTime());
    }

    /**
     * Server-authoritative form: places one capsule that has existed for {@code ageSeconds}, so it dries on the
     * same schedule as the server's copy. Call {@link #clearWater} first to replace an entity's whole state.
     */
    public static boolean douse(Entity entity, String model, int material, String key,
                                double ax, double ay, double az, double bx, double by, double bz,
                                float radius, float amount, float ageSeconds) {
        if (!(ageSeconds >= 0 && ageSeconds <= 3600)) return false;
        if (entity == null || !entity.level().isClientSide || entity.isRemoved() || model == null || model.isBlank()
                || material < 0 || key == null || key.isBlank() || !(radius > 0 && radius <= 1000)
                || !(amount > 0 && amount <= 1)) return false;
        var a = new Vec3(ax, ay, az);
        var b = new Vec3(bx, by, bz);
        if (!(a.lengthSqr() <= 1e12 && b.lengthSqr() <= 1e12)) return false;
        var water = waters.get(entity);
        if (water == null || !water.model.equals(model)) waters.put(entity, water = new Water(model));
        long now = System.nanoTime();
        water.put(material, key, a, b, radius, amount, now - (long) (ageSeconds * 1e9), now);
        return true;
    }

    /** Removes every doused capsule of this entity, before a full server snapshot. */
    public static void clearWater(Entity entity) {
        if (entity != null) waters.remove(entity);
    }

    /** Doused water still on this model, or null once it has all dried. */
    public static Water waterForDraw(Entity entity, String model) {
        var water = waters.get(entity);
        if (water == null || !water.model.equals(model)) return null;
        if (!water.wet(System.nanoTime())) { waters.remove(entity); return null; }
        return water;
    }

    public static boolean hasWater(Entity entity, String model) { return waterForDraw(entity, model) != null; }

    public static Surface forDraw(Entity entity, String model) {
        var s = surfaces.get(entity);
        return s != null && s.model.equals(model) ? s : null;
    }

    public static final class Surface {
        private final String model;
        private final ArrayList<Segment> segments = new ArrayList<>();
        private final List<Segment> view = java.util.Collections.unmodifiableList(segments);
        private long last;
        private boolean wet, snowy;
        private double rainDose, snowDose;

        Surface(String model) { this.model = model; }
        public List<Segment> segments() { return view; }

        void update(long now, boolean wet, boolean snowy, float rainExposure, float snowExposure) {
            double seconds = last == 0 ? 0 : Math.max(0, (now - last) * 1e-9);
            // A long gap also dries an unrendered surface in SurfaceRain.
            if (seconds > 12.2) segments.clear();
            // Do not charge an unseen interval at the weather sampled when coming back into view.
            if (seconds > 1) seconds = .2;
            rainDose += this.wet && !wet ? 121 : rainExposure * seconds;
            snowDose += this.snowy && !snowy ? 121 : snowExposure * seconds;
            this.wet = wet;
            this.snowy = snowy;
            last = now;
            for (int i = segments.size() - 1; i >= 0; i--) {
                var s = segments.get(i);
                if (rainStrength(s) == 0 && snowStrength(s) == 0) segments.remove(i);
            }
        }

        public float rainStrength(Segment s) {
            return wet && (s.detail > 0 || s.film > 0 || s.ridge > 0)
                    ? (float)Math.max(0, 1 - (rainDose - s.rainStart) / s.refill) : 0;
        }
        public float snowStrength(Segment s) {
            return snowy && s.snow > 0 ? (float)Math.max(0, 1 - (snowDose - s.snowStart) / s.refill) : 0;
        }

        boolean append(int material, String key, Vec3 a, Vec3 b, float radius,
                       float detail, float film, float snow, float ridge, float refill) {
            if (!wet) { detail = 0; film = 0; ridge = 0; }
            if (!snowy) snow = 0;
            if (detail == 0 && film == 0 && snow == 0 && ridge == 0) return false;
            int sameMaterial = 0;
            int weakest = -1;
            float least = Float.POSITIVE_INFINITY;
            for (int i = segments.size() - 1; i >= 0; i--) {
                var s = segments.get(i);
                if (s.material != material) continue;
                sameMaterial++;
                if (s.tip && s.key.equals(key)) {
                    s.tip = false;
                    Vec3 next = b.subtract(s.a);
                    if (s.b.distanceToSqr(a) < 1e-8 && s.radius == radius && s.refill == refill
                            && s.detail == detail && s.film == film && s.snow == snow && s.ridge == ridge
                            && next.lengthSqr() <= 64 * radius * radius && next.dot(b.subtract(a)) > 0
                            && a.subtract(s.a).dot(b.subtract(a)) >= 0
                            && a.subtract(s.a).cross(next).lengthSqr() <= .025 * radius * radius * next.lengthSqr()) {
                        s.b = b;
                        s.tip = true;
                        s.rainStart = rainDose;
                        s.snowStart = snowDose;
                        return true;
                    }
                }
                float strength = Math.max(rainStrength(s), snowStrength(s));
                if (strength <= least) { weakest = i; least = strength; }
            }
            if (sameMaterial >= LIMIT) segments.remove(weakest);
            else if (segments.size() >= 256) return false;
            segments.add(new Segment(material,key,a,b,radius,detail,film,snow,ridge,refill,rainDose,snowDose));
            return true;
        }
    }

    /** Doused water capsules of one model. */
    public static final class Water {
        private final String model;
        private final ArrayList<Puddle> puddles = new ArrayList<>();
        private final List<Puddle> view = java.util.Collections.unmodifiableList(puddles);
        private long sampled;

        Water(String model) { this.model = model; }
        public List<Puddle> puddles() { return view; }
        /** Current wetness of every puddle, refreshed by {@link #wet}. */
        public float amount(Puddle puddle) { return puddle.current; }

        boolean wet(long now) {
            sampled = now;
            boolean any = false;
            for (int i = puddles.size() - 1; i >= 0; i--) {
                var p = puddles.get(i);
                p.current = p.at(now);
                if (p.current <= .002f) puddles.remove(i);
                else any = true;
            }
            return any;
        }

        boolean add(int material, String key, Vec3 a, Vec3 b, float radius, float amount, long now) {
            for (int i = puddles.size() - 1; i >= 0; i--) {
                var p = puddles.get(i);
                if (p.material != material || !p.key.equals(key) || !p.tip) continue;
                p.tip = false;
                // Continue one pour along a short straight run; a new direction starts a new capsule.
                Vec3 run = b.subtract(p.a);
                if (p.b.distanceToSqr(a) <= radius * radius && p.radius == radius && run.lengthSqr() <= 36 * radius * radius
                        && (a.equals(b) || run.dot(b.subtract(a)) > 0)) {
                    p.b = b;
                    p.amount = Math.min(1, Math.max(p.at(now), amount));
                    p.since = now;
                    p.tip = true;
                    p.current = p.amount;
                    return true;
                }
            }
            put(material, key, a, b, radius, amount, now, now).tip = true;
            return true;
        }

        /** Adds a capsule that no later pour extends; {@link #add} re-opens it for its own pour. */
        Puddle put(int material, String key, Vec3 a, Vec3 b, float radius, float amount, long since, long now) {
            long sameMaterial = puddles.stream().filter(p -> p.material == material).count();
            boolean full = sameMaterial >= WATER_LIMIT;
            if (full || puddles.size() >= WATER_TOTAL) {
                // A busy material replaces its own driest capsule and never evicts another material's.
                int driest = -1;
                float least = Float.POSITIVE_INFINITY;
                for (int i = 0; i < puddles.size(); i++) {
                    var p = puddles.get(i);
                    float value = p.at(now);
                    if ((!full || p.material == material) && value < least) { least = value; driest = i; }
                }
                if (driest >= 0) puddles.remove(driest);
            }
            var puddle = new Puddle(material, key, a, b, radius, amount, since);
            puddle.current = puddle.at(now);
            puddle.tip = false;
            puddles.add(puddle);
            return puddle;
        }

        /** A wipe of radius {@code radius} removes up to {@code film} of the water it overlaps. */
        boolean absorb(int material, Vec3 a, Vec3 b, float radius, float film, long now) {
            boolean changed = false;
            for (int i = puddles.size() - 1; i >= 0; i--) {
                var p = puddles.get(i);
                if (p.material != material) continue;
                double reach = p.radius + radius;
                if (segmentDistanceSquared(p.a, p.b, a, b) > reach * reach) continue;
                p.amount = Math.max(0, p.at(now) - film * .5f);
                p.since = now;
                p.current = p.amount;
                changed = true;
                if (p.amount <= .002f) puddles.remove(i);
            }
            return changed;
        }
    }

    public static final class Puddle {
        public final int material;
        private final String key;
        public final Vec3 a;
        private Vec3 b;
        public final float radius;
        private float amount, current;
        private long since;
        private boolean tip = true;

        Puddle(int material, String key, Vec3 a, Vec3 b, float radius, float amount, long now) {
            this.material = material; this.key = key; this.a = a; this.b = b; this.radius = radius;
            this.amount = this.current = amount; this.since = now;
        }
        public Vec3 end() { return b; }

        float at(long now) {
            double age = Math.max(0, (now - since) * 1e-9) - WATER_HOLD_SECONDS;
            return age <= 0 ? amount : (float) Math.max(0, amount * (1 - age / WATER_DRY_SECONDS));
        }
    }

    static double segmentDistanceSquared(Vec3 p1, Vec3 q1, Vec3 p2, Vec3 q2) {
        Vec3 d1 = q1.subtract(p1), d2 = q2.subtract(p2), r = p1.subtract(p2);
        double a = d1.lengthSqr(), e = d2.lengthSqr(), f = d2.dot(r), s, t;
        if (a <= 1e-12 && e <= 1e-12) return r.lengthSqr();
        if (a <= 1e-12) { s = 0; t = Math.max(0, Math.min(1, f / e)); }
        else {
            double c = d1.dot(r);
            if (e <= 1e-12) { t = 0; s = Math.max(0, Math.min(1, -c / a)); }
            else {
                double bb = d1.dot(d2), den = a * e - bb * bb;
                s = den > 1e-12 ? Math.max(0, Math.min(1, (bb * f - c * e) / den)) : 0;
                t = (bb * s + f) / e;
                if (t < 0) { t = 0; s = Math.max(0, Math.min(1, -c / a)); }
                else if (t > 1) { t = 1; s = Math.max(0, Math.min(1, (bb - c) / a)); }
            }
        }
        return p1.add(d1.scale(s)).distanceToSqr(p2.add(d2.scale(t)));
    }

    public static final class Segment {
        public final int material;
        private final String key;
        public final Vec3 a;
        private Vec3 b;
        public final float radius, detail, film, snow, ridge, refill;
        private double rainStart, snowStart;
        private boolean tip = true;
        Segment(int material, String key, Vec3 a, Vec3 b, float radius, float detail, float film,
                float snow, float ridge, float refill, double rainStart, double snowStart) {
            this.material = material; this.key = key; this.a = a; this.b = b;
            this.radius = radius; this.detail = detail; this.film = film; this.snow = snow;
            this.ridge = ridge; this.refill = refill; this.rainStart = rainStart; this.snowStart = snowStart;
        }
        public Vec3 end() { return b; }
        public float tipRidge() { return tip ? ridge : 0; }
    }
}
