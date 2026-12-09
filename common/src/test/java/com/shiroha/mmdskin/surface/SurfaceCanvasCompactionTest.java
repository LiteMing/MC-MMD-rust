package com.shiroha.mmdskin.surface;

import com.shiroha.mmdskin.surface.SurfaceCanvasGrid.Stroke;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SurfaceCanvasCompactionTest {
    private static Stroke pen(String material, double x, double y, double length) {
        return new Stroke(material, 16, 3, x, y, 0, x + length, y, 0, .14, .92, 0x202020, 1, 0);
    }

    private static Stroke sponge(String material, int channel, double x, double y, double length, int seed) {
        return new Stroke(material, channel, 4, x, y, 0, x + length, y, 0, .42, .55, 0, seed, channel == 16 ? 3 : 4);
    }

    @Test void fullyErasedPenAndItsErasersAreDropped() {
        var strokes = new ArrayList<Stroke>(List.of(pen("body", 0, 10, .6)));
        for (int i = 0; i < 12; i++) strokes.add(sponge("body", 16, -.1, 10, .8, i));
        assertTrue(SurfaceCanvasCompaction.compact(strokes, List.of(), List.of(), true));
        assertEquals(List.of(), strokes);
    }

    @Test void aPartlyErasedPenKeepsItsHistory() {
        var strokes = new ArrayList<Stroke>(List.of(pen("body", 0, 10, 2)));
        // The sponge only reaches the first half of the line.
        for (int i = 0; i < 12; i++) strokes.add(sponge("body", 16, -.2, 10, .6, i));
        strokes.add(sponge("hair", 16, -.2, 10, .6, 99));
        var before = List.copyOf(strokes);
        SurfaceCanvasCompaction.compact(strokes, List.of(), List.of(), true);
        assertEquals(13, strokes.size(), "the hair eraser touches no hair source");
        assertEquals(before.subList(0, 13), strokes);
    }

    @Test void compactionNeverChangesVisibleCoverage() {
        var random = new Random(7);
        var strokes = new ArrayList<Stroke>();
        for (int i = 0; i < 400; i++) {
            double x = random.nextDouble() * 4, y = 8 + random.nextDouble() * 2;
            String material = random.nextBoolean() ? "body" : "hair";
            if (random.nextInt(3) == 0) strokes.add(pen(material, x, y, random.nextDouble() * .8));
            else strokes.add(sponge(material, 16, x, y, random.nextDouble() * .5, i));
        }
        var before = List.copyOf(strokes);
        SurfaceCanvasCompaction.compact(strokes, List.of(), List.of(), true);
        assertTrue(strokes.size() < before.size());
        for (String material : List.of("body", "hair")) {
            var a = filter(before, material);
            var b = filter(strokes, material);
            for (double x = -.5; x <= 5; x += .05) for (double y = 7.5; y <= 10.5; y += .05) {
                double was = SurfaceCanvasCompaction.coverage(a, x, y, 0);
                double is = SurfaceCanvasCompaction.coverage(b, x, y, 0);
                assertTrue(is <= was + 1e-9, "coverage never rises");
                assertTrue(was - is < SurfaceCanvasCompaction.RESIDUE + 1e-6,
                        "a visible mark disappeared at " + x + "," + y + ": " + was + " -> " + is);
            }
        }
    }

    @Test void scrubbingAStrokeAwayDoesNotGrowTheHistory() {
        var grid = new SurfaceCanvasGrid();
        grid.stamp("body", 16, 3, 0, 10, 0, .6, 10, 0, .14, .92, 0x202020, 1);
        for (int i = 0; i < 400; i++) grid.recordOperation(sponge("body", 16, -.1, 10, .8, i));
        assertTrue(grid.strokes().size() <= SurfaceCanvasGrid.COMPACT_EVERY, "got " + grid.strokes().size());
        assertTrue(grid.strokes().stream().noneMatch(stroke -> stroke.operation() == 0));
    }

    @Test void loadingAnOldSaveDropsInvisibleStrokesAndEmptyAmbientDeposits() {
        var grid = new SurfaceCanvasGrid();
        grid.stamp("body", 16, 3, 0, 10, 0, .6, 10, 0, .14, .92, 0x202020, 1);
        grid.stamp("body", 16, 3, 3, 10, 0, 3.6, 10, 0, .14, .92, 0xff0000, 2);
        for (int i = 0; i < 20; i++) grid.recordOperation(sponge("body", 16, -.1, 10, .8, i));
        CompoundTag saved = grid.save();
        ListTag list = saved.getList("strokes", 10);
        for (int i = 0; i < 64; i++) {
            CompoundTag empty = new CompoundTag();
            empty.putString("m", "*"); empty.putInt("c", 1); empty.putInt("op", 1); empty.putDouble("by", 1);
            empty.putDouble("r", 1); empty.putDouble("s", 0);
            list.add(empty);
        }
        saved.put("strokes", list);
        var restored = SurfaceCanvasGrid.load(saved);
        assertEquals(1, restored.strokes().size());
        assertEquals(0xff0000, restored.strokes().get(0).rgb());
    }

    @Test void ambientDepositsOnOneBandMergeUntilAWipeSplitsThem() {
        var grid = new SurfaceCanvasGrid();
        for (int i = 0; i < 300; i++) grid.recordOperation(new Stroke("*", 1, 0, 0, 0, 0, 0, 1, 0, 1, .00022, 0, 277, 1));
        assertEquals(1, grid.strokes().size());
        assertEquals(1 - Math.pow(1 - .00022, 300), grid.strokes().get(0).strength(), 1e-9);
        grid.recordOperation(sponge("*", 1, 0, .5, .2, 1));
        grid.recordOperation(new Stroke("*", 1, 0, 0, 0, 0, 0, 1, 0, 1, .3, 0, 277, 1));
        grid.recordOperation(new Stroke("*", 1, 0, 0, 3, 0, 0, 6, 0, 1, .3, 0, 277, 1));
        assertEquals(4, grid.strokes().size(), "a wipe or another band starts a new deposit");
    }

    @Test void theOldestSourcesGoPastTheHardCap() {
        var strokes = new ArrayList<Stroke>();
        for (int i = 0; i < SurfaceCanvasCompaction.MAX_STROKES + 10; i++) strokes.add(pen("body", i * 2.0, 10, .1));
        assertTrue(SurfaceCanvasCompaction.compact(strokes, List.of(), List.of(), false));
        assertEquals(SurfaceCanvasCompaction.MAX_STROKES, strokes.size());
        assertEquals(20.0, strokes.get(0).ax(), 1e-9);
    }

    private static List<Stroke> filter(List<Stroke> strokes, String material) {
        return strokes.stream().filter(stroke -> SurfaceCanvasCompaction.matches(material, stroke.material())).toList();
    }
}
