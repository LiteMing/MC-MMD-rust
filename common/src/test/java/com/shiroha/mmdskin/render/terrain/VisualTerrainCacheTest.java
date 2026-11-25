package com.shiroha.mmdskin.render.terrain;

import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class VisualTerrainCacheTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void samplesBothTrianglesOfTheLecternTopAndFitsAThickBoard() {
        var state = Blocks.LECTERN.defaultBlockState();
        var collision = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, CollisionContext.empty());
        double angle = Math.toRadians(22.5);
        var entry = VisualTerrainCache.fromQuads(List.of(quad(lecternTop(angle, false))));
        var hit = new VisualTerrainCache.GroundHit();
        for (double x : new double[]{0.15, 0.85}) {
            for (double z : new double[]{0.25, 0.65}) {
                hit.reset();
                entry.sample(collision, x, z, 5, Vec3.ZERO, 5.4, 6.3, hit);
                double expected = 5.5 + (0.5 + Math.sin(angle) * (z - 0.5)) / Math.cos(angle);
                assertEquals(expected, hit.y, 1e-6);
                assertEquals(0, hit.nx, 1e-6);
                assertEquals(Math.cos(angle), hit.ny, 1e-6);
                assertEquals(-Math.sin(angle), hit.nz, 1e-6);
            }
        }
        var board = entry.proxies(collision, Vec3.ZERO).get(0);
        assertEquals(0.075, board.halfExtents().y * 2, 1e-6);
        Vector3f normal = board.rotation().transform(new Vector3f(0, 1, 0));
        assertEquals(Math.cos(angle), normal.y, 1e-6);
        assertEquals(-Math.sin(angle), normal.z, 1e-6);

        var opposite = VisualTerrainCache.fromQuads(List.of(quad(lecternTop(angle, true))));
        hit.reset();
        opposite.sample(collision, 0.5, 0.75, 5, Vec3.ZERO, 5.4, 6.3, hit);
        assertEquals(5.5 + (0.5 - Math.sin(angle) * 0.25) / Math.cos(angle), hit.y, 1e-6);
        assertEquals(Math.sin(angle), hit.nz, 1e-6);
    }

    @Test
    void preservesTheSolidAreaBesideAPartialSlope() {
        var shape = net.minecraft.world.phys.shapes.Shapes.block();
        var entry = VisualTerrainCache.fromQuads(List.of(quad(new float[][]{
                {0.25f, 0.6f, 0}, {0.25f, 0.95f, 1}, {0.75f, 0.95f, 1}, {0.75f, 0.6f, 0}
        })));
        assertTrue(entry.proxies(shape, Vec3.ZERO).stream().anyMatch(box ->
                box.bounds().minX == 0 && box.bounds().maxX == 0.25 && box.bounds().maxY == 1));
        assertTrue(entry.proxies(shape, Vec3.ZERO).stream().anyMatch(box ->
                box.bounds().minX == 0.75 && box.bounds().maxX == 1 && box.bounds().maxY == 1));
    }

    @Test
    void rejectsExcessHeightAndFallsBackToCollision() {
        var collision = Blocks.OAK_SLAB.defaultBlockState()
                .getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, CollisionContext.empty());
        var entry = VisualTerrainCache.fromQuads(List.of(quad(new float[][]{
                {0, 0.9f, 0}, {0, 0.9f, 1}, {1, 0.9f, 1}, {1, 0.9f, 0}
        })));
        var hit = new VisualTerrainCache.GroundHit();
        hit.reset();
        entry.sample(collision, 0.5, 0.5, 0, Vec3.ZERO, -0.1, 1.25, hit);
        assertEquals(0.5, hit.y, 1e-6);
        assertEquals(1, hit.ny, 1e-6);
    }

    @Test
    void grassAndFlowersSkipVisualExtractionAndSolidStateIsCachedUntilReload() {
        var bakes = new AtomicInteger();
        java.util.function.Function<net.minecraft.world.level.block.state.BlockState, VisualTerrainCache.SurfaceEntry> bake =
                state -> {
                    bakes.incrementAndGet();
                    return VisualTerrainCache.fromQuads(List.of());
                };
        VisualTerrainCache.clear();
        for (var block : List.of(Blocks.GRASS, Blocks.POPPY)) {
            var state = block.defaultBlockState();
            var collision = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, CollisionContext.empty());
            assertNull(VisualTerrainCache.surface(state, collision, bake));
        }
        assertEquals(0, bakes.get());

        var state = Blocks.LECTERN.defaultBlockState();
        var collision = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, CollisionContext.empty());
        var first = VisualTerrainCache.surface(state, collision, bake);
        assertSame(first, VisualTerrainCache.surface(state, collision, bake));
        VisualTerrainCache.clear();
        assertNotSame(first, VisualTerrainCache.surface(state, collision, bake));
        assertEquals(2, bakes.get());
        VisualTerrainCache.clear();
    }

    private static float[][] lecternTop(double angle, boolean opposite) {
        float[][] points = {{0.0125f / 16, 1, 3f / 16}, {0.0125f / 16, 1, 1},
                {15.9875f / 16, 1, 1}, {15.9875f / 16, 1, 3f / 16}};
        for (float[] p : points) {
            double z = p[2] - 0.5;
            p[1] = (float) (0.5 + 0.5 * Math.cos(angle) + z * Math.sin(angle));
            p[2] = (float) (0.5 - 0.5 * Math.sin(angle) + z * Math.cos(angle));
            if (opposite) {
                p[0] = 1 - p[0];
                p[2] = 1 - p[2];
            }
        }
        return points;
    }

    private static BakedQuad quad(float[][] points) {
        int[] data = new int[32];
        for (int i = 0; i < points.length; i++) {
            for (int axis = 0; axis < 3; axis++) {
                data[i * 8 + axis] = Float.floatToRawIntBits(points[i][axis]);
            }
        }
        return new BakedQuad(data, -1, Direction.UP, null, true);
    }
}
