package com.shiroha.mmdskin.surface;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

/** Headless thin-shell canvas model. Surface stamps only visit cells near their centerline. */
public final class SurfaceCanvasGrid {
    public static final float CELL_SIZE = .5f;
    public static final int DIRT_CAP = 128, BLOOD_CAP = 128, PAINT_CAP = 512;
    public static final double[] HEIGHT_EDGES = {0, 3, 6, 9, 12, 15, 19};
    private final LinkedHashMap<CellKey, Cell> cells = new LinkedHashMap<>(32, .75f, true);
    private final float[] ambient = new float[6];
    private final java.util.HashSet<CellKey> wipedDirtCells = new java.util.HashSet<>();
    private final ArrayList<Stroke> strokes = new ArrayList<>();
    /** Strokes added or merged, and sources evicted, since the last compaction pass. */
    private final ArrayList<Stroke> changedStrokes = new ArrayList<>(), evictedStrokes = new ArrayList<>();
    static final int COMPACT_EVERY = 32;
    private List<Decal> decals = new ArrayList<>();

    public synchronized StrokeResult stamp(String material, int channel, int brush, double ax, double ay, double az,
            double bx, double by, double bz, double radius, double strength, int rgb, int seed) {
        double effectiveRadius = Math.min(radius, .45);
        if (!(effectiveRadius > 0) || !(strength > 0)) return result(false, 0, 0, 0);
        int cap = channel == 1 ? DIRT_CAP : channel == 2 ? BLOOD_CAP : channel == 16 ? PAINT_CAP : 128;
        Stroke incoming = new Stroke(material, channel, brush, ax, ay, az, bx, by, bz, effectiveRadius, strength, rgb, seed, 0);
        boolean replaced = mergeOrAppend(incoming, cap);
        replaced |= compactIfDue();
        for (int x = floorCell(Math.min(ax, bx) - effectiveRadius); x <= floorCell(Math.max(ax, bx) + effectiveRadius); x++)
            for (int y = floorCell(Math.min(ay, by) - effectiveRadius); y <= floorCell(Math.max(ay, by) + effectiveRadius); y++)
                for (int z = floorCell(Math.min(az, bz) - effectiveRadius); z <= floorCell(Math.max(az, bz) + effectiveRadius); z++) {
                    double cx = (x + .5) * CELL_SIZE, cy = (y + .5) * CELL_SIZE, cz = (z + .5) * CELL_SIZE;
                    if (distanceToSegment(cx, cy, cz, ax, ay, az, bx, by, bz) <= effectiveRadius + CELL_SIZE * .8661) {
                        CellKey key = new CellKey(material, x, y, z);
                        Cell cell = cells.computeIfAbsent(key, ignored -> new Cell());
                        cell.add(channel, strength, rgb);
                    }
                }
        evict(channel, cap);
        return new StrokeResult(true, 0, 0, 0, coverage(1), coverage(2), coverage(16), 0, replaced, 0);
    }

    public synchronized StrokeResult erase(String material, int mask, int brush, double ax, double ay, double az,
            double bx, double by, double bz, double radius, double strength, int seed) {
        double eraseRadius = Math.max(0, radius) + .50;
        float removedDirt = 0, removedBlood = 0, removedPaint = 0, removedSoot = 0;
        double red = 0, green = 0, blue = 0;
        for (var entry : cells.entrySet()) {
            CellKey key = entry.getKey();
            if (!key.material.equals("*") && !material.equals("*") && !key.material.equals(material)) continue;
            double cx = (key.x + .5) * CELL_SIZE, cy = (key.y + .5) * CELL_SIZE, cz = (key.z + .5) * CELL_SIZE;
            if (distanceToSegment(cx, cy, cz, ax, ay, az, bx, by, bz) > eraseRadius) continue;
            Cell cell = entry.getValue();
            float localDirt = cell.erase(1, mask, strength);
            float localBlood = cell.erase(2, mask, strength);
            removedSoot += cell.erase(8, mask, strength);
            float localPaint = cell.erase(16, mask, strength);
            removedDirt += localDirt;
            removedBlood += localBlood;
            removedPaint += localPaint;
            red += localPaint * ((cell.rgb >> 16) & 255);
            green += localPaint * ((cell.rgb >> 8) & 255);
            blue += localPaint * (cell.rgb & 255);
            if ((mask & 1) != 0 && key.material.equals("*")) wipedDirtCells.add(key);
        }
        cells.values().removeIf(Cell::empty);
        double minY = Math.min(ay, by) - eraseRadius, maxY = Math.max(ay, by) + eraseRadius;
        for (int i = 0; i < 6; i++) {
            if ((mask & 1) != 0 && HEIGHT_EDGES[i + 1] >= minY && HEIGHT_EDGES[i] <= maxY && ambient[i] > 0) {
                float before = ambient[i];
                float step = Math.max(0.02f, (float) strength * 0.08f);
                ambient[i] = Math.max(0, before - step);
                removedDirt += before - ambient[i];
                if (ambient[i] < .03f) ambient[i] = 0;
            }
        }
        // The coarse cells can run out before a soft eraser removes the rendered color.
        // Retain the replay and check its remaining coverage when the cells miss a channel.
        int missing = mask & ((removedDirt == 0 ? 1 : 0) | (removedBlood == 0 ? 2 : 0) | (removedPaint == 0 ? 16 : 0));
        if (missing != 0 && radius > 0 && strength > 0) {
            var residual = SurfaceCanvasStrokeCoverage.erase(strokes, material, missing, brush, ax, ay, az,
                    bx, by, bz, radius, strength);
            removedDirt += residual.dirt();
            removedBlood += residual.blood();
            var paint = residual.paint();
            removedPaint += paint.amount();
            red += paint.amount() * ((paint.rgb() >> 16) & 255);
            green += paint.amount() * ((paint.rgb() >> 8) & 255);
            blue += paint.amount() * (paint.rgb() & 255);
        }
        int affected = (removedDirt > 0 ? 1 : 0) | (removedBlood > 0 ? 2 : 0)
                | (removedSoot > 0 ? 8 : 0) | (removedPaint > 0 ? 16 : 0);
        int pigment = removedPaint > 0 ? (int) Math.round(red / removedPaint) << 16
                | (int) Math.round(green / removedPaint) << 8 | (int) Math.round(blue / removedPaint) : 0;
        return new StrokeResult(affected != 0, removedDirt, removedBlood, removedPaint,
                coverage(1), coverage(2), coverage(16), affected, false, pigment);
    }

    public synchronized void deposit(double yMin, double yMax, double amount, boolean set) {
        for (int i = 0; i < 6; i++) {
            double center = (HEIGHT_EDGES[i] + HEIGHT_EDGES[i + 1]) * .5;
            if (center >= yMin && center <= yMax) {
                ambient[i] = (float) (set ? Math.max(0, Math.min(1, amount)) : Math.min(1, ambient[i] + amount));
                if (ambient[i] == 0) {
                    int band = i;
                    wipedDirtCells.removeIf(key -> key.y >= Math.floor(HEIGHT_EDGES[band] / CELL_SIZE)
                            && key.y < Math.ceil(HEIGHT_EDGES[band + 1] / CELL_SIZE));
                }
            }
        }
    }

    public synchronized float coverage(int channel) {
        double sum = 0;
        for (Cell cell : cells.values()) sum += cell.value(channel);
        if (channel == 1) for (float value : ambient) sum += value;
        return (float) Math.max(0, Math.min(1, sum / Math.max(1, cells.size() + (channel == 1 ? 6 : 0))));
    }
    public synchronized float sample(int channel, double x, double y, double z, double radius) {
        float value = 0;
        for (var entry : cells.entrySet()) {
            CellKey k = entry.getKey();
            if (Math.sqrt(square((k.x + .5) * CELL_SIZE - x) + square((k.y + .5) * CELL_SIZE - y)
                    + square((k.z + .5) * CELL_SIZE - z)) <= radius) value = Math.max(value, entry.getValue().value(channel));
        }
        return value;
    }
    public synchronized void setDecals(List<Decal> value) { decals = List.copyOf(value); }
    public synchronized List<Decal> decals() { return decals; }
    public synchronized float[] ambientBands() { return ambient.clone(); }
    public synchronized List<Stroke> strokes() { return List.copyOf(strokes); }
    /** Appends a replay operation. Returns true when this also compacted away strokes, so clients need a full sync. */
    public synchronized boolean recordOperation(Stroke stroke) {
        if (stroke.operation == 3 || stroke.operation == 4) {
            int channel = stroke.channel;
            // An eraser can only change the source strokes preceding it.
            if (strokes.stream().noneMatch(prior -> prior.channel == channel && prior.operation < 3)) return false;
        }
        if (stroke.operation == 1 && mergeBand(stroke)) return compactIfDue();
        strokes.add(stroke);
        changedStrokes.add(stroke);
        return compactIfDue();
    }

    /** Drops strokes that no longer change the rendered canvas; see {@link SurfaceCanvasCompaction}. */
    public synchronized boolean compact() {
        boolean removed = SurfaceCanvasCompaction.compact(strokes, changedStrokes, evictedStrokes, false);
        changedStrokes.clear();
        evictedStrokes.clear();
        return removed;
    }

    /**
     * Ambient dirt arrives as many small deposits on one height band. Consecutive deposits with the same band and
     * noise seed replay exactly as one: c + a(1-c) then + b(1-c') equals one stamp of 1-(1-a)(1-b).
     */
    private boolean mergeBand(Stroke deposit) {
        for (int i = strokes.size() - 1; i >= 0; i--) {
            Stroke prior = strokes.get(i);
            if (prior.channel != deposit.channel) continue;
            if (prior.operation != 1 || prior.ay != deposit.ay || prior.by != deposit.by || prior.seed != deposit.seed
                    || prior.brush != deposit.brush || !prior.material.equals(deposit.material)) return false;
            double a = Math.max(0, Math.min(1, prior.strength)), b = Math.max(0, Math.min(1, deposit.strength));
            Stroke merged = new Stroke(prior.material, prior.channel, prior.brush, prior.ax, prior.ay, prior.az,
                    prior.bx, prior.by, prior.bz, prior.radius, 1 - (1 - a) * (1 - b), prior.rgb, prior.seed, 1);
            strokes.set(i, merged);
            changedStrokes.add(merged);
            return true;
        }
        return false;
    }

    private boolean compactIfDue() {
        return changedStrokes.size() >= COMPACT_EVERY && compact();
    }
    public synchronized boolean hasContent() {
        if (!cells.isEmpty() || !strokes.isEmpty() || !decals.isEmpty()) return true;
        for (float value : ambient) if (value > 0) return true;
        return false;
    }

    public synchronized CompoundTag save() {
        CompoundTag root = new CompoundTag();
        ListTag bands = new ListTag();
        for (float value : ambient) bands.add(net.minecraft.nbt.FloatTag.valueOf(value));
        root.put("bands", bands);
        ListTag cellList = new ListTag();
        for (var entry : cells.entrySet()) {
            CompoundTag tag = new CompoundTag(); CellKey key = entry.getKey(); Cell cell = entry.getValue();
            tag.putString("m", key.material); tag.putInt("x", key.x); tag.putInt("y", key.y); tag.putInt("z", key.z);
            tag.putFloat("d", cell.dirt); tag.putFloat("b", cell.blood); tag.putFloat("s", cell.soot);
            tag.putFloat("p", cell.paint); tag.putInt("c", cell.rgb); cellList.add(tag);
        }
        root.put("cells", cellList);
        ListTag strokeList = new ListTag();
        for (Stroke stroke : strokes) {
            CompoundTag tag = new CompoundTag(); tag.putString("m", stroke.material); tag.putInt("c", stroke.channel);
            tag.putInt("b", stroke.brush); tag.putDouble("ax", stroke.ax); tag.putDouble("ay", stroke.ay); tag.putDouble("az", stroke.az);
            tag.putDouble("bx", stroke.bx); tag.putDouble("by", stroke.by); tag.putDouble("bz", stroke.bz);
            tag.putDouble("r", stroke.radius); tag.putDouble("s", stroke.strength); tag.putInt("rgb", stroke.rgb);
            tag.putInt("seed", stroke.seed); tag.putInt("op", stroke.operation); strokeList.add(tag);
        }
        root.put("strokes", strokeList);
        ListTag decalList = new ListTag();
        for (Decal decal : decals) {
            CompoundTag tag = new CompoundTag(); tag.putString("m", decal.material()); tag.putInt("style", decal.style());
            tag.putDouble("x", decal.x()); tag.putDouble("y", decal.y()); tag.putDouble("z", decal.z());
            tag.putDouble("rx", decal.rx()); tag.putDouble("ry", decal.ry()); tag.putDouble("rz", decal.rz());
            tag.putInt("rgb", decal.rgb()); tag.putDouble("opacity", decal.opacity()); tag.putDouble("jagged", decal.jagged());
            tag.putInt("seed", decal.seed()); decalList.add(tag);
        }
        root.put("decals", decalList);
        return root;
    }

    public static SurfaceCanvasGrid load(CompoundTag root) {
        SurfaceCanvasGrid grid = new SurfaceCanvasGrid();
        ListTag bands = root.getList("bands", 5);
        for (int i = 0; i < Math.min(6, bands.size()); i++) grid.ambient[i] = Math.max(0, Math.min(1, bands.getFloat(i)));
        ListTag cellList = root.getList("cells", 10);
        for (int i = 0; i < cellList.size(); i++) {
            CompoundTag tag = cellList.getCompound(i); Cell cell = new Cell(); cell.dirt = tag.getFloat("d");
            cell.blood = tag.getFloat("b"); cell.soot = tag.getFloat("s"); cell.paint = tag.getFloat("p"); cell.rgb = tag.getInt("c");
            grid.cells.put(new CellKey(tag.getString("m"), tag.getInt("x"), tag.getInt("y"), tag.getInt("z")), cell);
        }
        ListTag strokeList = root.getList("strokes", 10);
        for (int i = 0; i < strokeList.size(); i++) {
            CompoundTag t = strokeList.getCompound(i);
            grid.strokes.add(new Stroke(t.getString("m"),t.getInt("c"),t.getInt("b"),t.getDouble("ax"),t.getDouble("ay"),t.getDouble("az"),
                    t.getDouble("bx"),t.getDouble("by"),t.getDouble("bz"),t.getDouble("r"),t.getDouble("s"),t.getInt("rgb"),t.getInt("seed"),t.getInt("op")));
        }
        // Saves from 0.9.31-0.9.33 kept every eraser; clean them once on load.
        SurfaceCanvasCompaction.compact(grid.strokes, java.util.List.of(), java.util.List.of(), true);
        ListTag decalList = root.getList("decals", 10);
        grid.decals = new ArrayList<>();
        for (int i = 0; i < decalList.size(); i++) {
            CompoundTag t = decalList.getCompound(i);
            grid.decals.add(new Decal(t.getString("m"),t.getInt("style"),t.getDouble("x"),t.getDouble("y"),t.getDouble("z"),
                    t.getDouble("rx"),t.getDouble("ry"),t.getDouble("rz"),t.getInt("rgb"),t.getDouble("opacity"),t.getDouble("jagged"),t.getInt("seed")));
        }
        return grid;
    }

    public synchronized void clear(int channelMask) {
        cells.values().forEach(cell -> { for (int bit : new int[]{1,2,4,8,16}) if ((channelMask & bit) != 0) cell.clear(bit); });
        cells.values().removeIf(Cell::empty);
        if ((channelMask & 1) != 0) { java.util.Arrays.fill(ambient, 0); wipedDirtCells.clear(); }
        if ((channelMask & 2) != 0) strokes.removeIf(s -> s.channel == 2);
        if ((channelMask & 1) != 0) strokes.removeIf(s -> s.channel == 1);
        if ((channelMask & 8) != 0) strokes.removeIf(s -> s.channel == 8);
        if ((channelMask & 16) != 0) strokes.removeIf(s -> s.channel == 16);
        if ((channelMask & 32) != 0) { decals = List.of(); }
        changedStrokes.removeIf(stroke -> !strokes.contains(stroke));
        evictedStrokes.clear();
    }

    private boolean mergeOrAppend(Stroke stroke, int cap) {
        for (int i = strokes.size() - 1; i >= 0; i--) {
            Stroke prior = strokes.get(i);
            if (prior.channel == stroke.channel && prior.operation != 0
                    && (prior.material.equals("*") || prior.material.equals(stroke.material))) break;
            if (prior.operation != 0 || stroke.operation != 0 || prior.channel != stroke.channel || prior.brush != stroke.brush || prior.rgb != stroke.rgb
                    || !prior.material.equals(stroke.material) || prior.radius != stroke.radius) continue;
            double len = distance(prior.ax, prior.ay, prior.az, stroke.bx, stroke.by, stroke.bz);
            double ux = prior.bx - prior.ax, uy = prior.by - prior.ay, uz = prior.bz - prior.az;
            double vx = stroke.bx - stroke.ax, vy = stroke.by - stroke.ay, vz = stroke.bz - stroke.az;
            double crossX = uy * vz - uz * vy, crossY = uz * vx - ux * vz, crossZ = ux * vy - uy * vx;
            if (distance(prior.bx, prior.by, prior.bz, stroke.ax, stroke.ay, stroke.az) <= .04
                    && ux * vx + uy * vy + uz * vz >= 0 && crossX * crossX + crossY * crossY + crossZ * crossZ <= .0016
                    && len <= 2.5) {
                Stroke merged = new Stroke(stroke.material, stroke.channel, stroke.brush, prior.ax, prior.ay, prior.az,
                        stroke.bx, stroke.by, stroke.bz, stroke.radius, stroke.strength, stroke.rgb, stroke.seed, stroke.operation);
                strokes.set(i, merged);
                changedStrokes.add(merged);
                return false;
            }
        }
        long count = strokes.stream().filter(s -> s.channel == stroke.channel && s.operation == 0).count();
        if (count >= cap) {
            for (int i = 0; i < strokes.size(); i++) {
                Stroke prior = strokes.get(i);
                if (prior.channel == stroke.channel && prior.operation == 0) {
                    evictedStrokes.add(strokes.remove(i));
                    break;
                }
            }
        }
        strokes.add(stroke);
        changedStrokes.add(stroke);
        return count >= cap;
    }
    private void evict(int channel, int cap) {
        while (cells.values().stream().filter(c -> c.value(channel) > 0).count() > cap) {
            CellKey first = cells.keySet().iterator().next(); Cell c = cells.get(first); c.clear(channel);
            if (c.empty()) cells.remove(first);
        }
    }
    private static int floorCell(double value) { return (int) Math.floor(value / CELL_SIZE); }
    static double distanceToSegment(double x,double y,double z,double ax,double ay,double az,double bx,double by,double bz) {
        double dx=bx-ax,dy=by-ay,dz=bz-az,den=dx*dx+dy*dy+dz*dz;
        double t=den==0?0:Math.max(0,Math.min(1,((x-ax)*dx+(y-ay)*dy+(z-az)*dz)/den));
        return distance(x,y,z,ax+t*dx,ay+t*dy,az+t*dz);
    }
    private static double distance(double x,double y,double z,double a,double b,double c) { return Math.sqrt(square(x-a)+square(y-b)+square(z-c)); }
    private static double square(double x) { return x*x; }
    private StrokeResult result(boolean hit, float dirt, float blood, float paint) {
        return new StrokeResult(hit, dirt, blood, paint, coverage(1), coverage(2), coverage(16), 0, false, 0);
    }
    public record Stroke(String material,int channel,int brush,double ax,double ay,double az,double bx,double by,double bz,
                         double radius,double strength,int rgb,int seed,int operation) {
        public Stroke(String material,int channel,int brush,double ax,double ay,double az,double bx,double by,double bz,
                      double radius,double strength,int rgb,int seed) {
            this(material,channel,brush,ax,ay,az,bx,by,bz,radius,strength,rgb,seed,0);
        }
    }
    private record CellKey(String material,int x,int y,int z) {}
    private static final class Cell {
        float dirt,blood,soot,paint; int rgb;
        void add(int channel,double strength,int color) {
            float amount=(float)Math.max(0,Math.min(1,strength));
            if(channel==1)dirt=blend(dirt,amount); else if(channel==2)blood=blend(blood,amount);
            else if(channel==8)soot=blend(soot,amount);
            else if (channel == 16 && amount > 0) {
                float retained = paint * (1 - amount);
                paint = retained + amount;
                int mixed = 0;
                for (int shift = 16; shift >= 0; shift -= 8) {
                    float component = ((rgb >> shift) & 255) * retained + ((color >> shift) & 255) * amount;
                    mixed |= Math.round(component / paint) << shift;
                }
                rgb = mixed;
            }
        }
        float erase(int channel,int mask,double strength) {
            if((mask&channel)==0)return 0; float before=value(channel); float after=Math.max(0,before-(float)strength);
            if(channel==1)dirt=after; else if(channel==2)blood=after; else if(channel==8)soot=after; else if(channel==16)paint=after;
            return before-after;
        }
        float value(int channel){return channel==1?dirt:channel==2?blood:channel==8?soot:channel==16?paint:0;}
        void clear(int channel){if(channel==1)dirt=0; else if(channel==2)blood=0; else if(channel==8)soot=0; else if(channel==16)paint=0;}
        boolean empty(){return dirt==0&&blood==0&&soot==0&&paint==0;}
        private static float blend(float a,float b){return a+b*(1-a);}
    }
    public record StrokeResult(boolean hitAny,float removedDirt,float removedBlood,float removedPaint,
                               float dirtCoverage,float bloodCoverage,float paintCoverage,int affectedChannels,boolean replaced,
                               int removedPaintRgb) {}
}
