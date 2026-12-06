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
    private static final Map<Entity, Surface> surfaces = new WeakHashMap<>();

    private SurfaceWeatherMaskApi() {}

    public static boolean stroke(Entity entity, String model, int material, String key,
                                 double ax, double ay, double az, double bx, double by, double bz,
                                 float radius, float detail, float film, float snow, float ridge, float refillSeconds) {
        if (entity == null || !entity.level().isClientSide || entity.isRemoved() || model == null
                || material < 0 || key == null || key.isBlank()
                || !(radius > 0 && radius <= 1000) || !(refillSeconds > 0 && refillSeconds <= 120)
                || !unit(detail) || !unit(film) || !unit(snow) || !unit(ridge)) return false;
        var surface = surfaces.get(entity);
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
