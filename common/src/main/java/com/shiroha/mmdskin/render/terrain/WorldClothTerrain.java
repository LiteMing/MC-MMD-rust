package com.shiroha.mmdskin.render.terrain;

import com.shiroha.mmdskin.model.runtime.ModelInstance;
import com.shiroha.mmdskin.render.scene.MutableRenderPose;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Reuses the nearest world-space boxes between client ticks. Native code rebases them at each fixed physics step. */
public final class WorldClothTerrain {
    private static final int MAX_BOXES = 24;
    private static final int STRIDE = 10;
    private final float[] boxes = new float[MAX_BOXES * STRIDE];
    private final double[] distances = new double[MAX_BOXES];
    private final BlockPos.MutableBlockPos position = new BlockPos.MutableBlockPos();
    private final Quaternionf rotation = new Quaternionf();
    private final Vector3f translation = new Vector3f();
    private Level scanLevel;
    private int count;
    private int originX, originY, originZ;
    private double scanX, scanY, scanZ;
    private long scanTick = Long.MIN_VALUE;
    private long generation = Long.MIN_VALUE;
    private boolean sent;

    public void update(AbstractClientPlayer player, ModelInstance model, MutableRenderPose pose,
                       float outerScale, float tickDelta) {
        float scale = outerScale * model.modelSpaceScale();
        if (!player.isAlive() || player.isSpectator() || player.isFallFlying() || player.isSleeping()
                || !(scale > 0 && Float.isFinite(scale))) {
            clear(model);
            return;
        }

        double x = Mth.lerp(tickDelta, player.xo, player.getX());
        double y = Mth.lerp(tickDelta, player.yo, player.getY());
        double z = Mth.lerp(tickDelta, player.zo, player.getZ());
        long tick = player.level().getGameTime();
        boolean refresh = scanLevel != player.level() || generation != VisualTerrainCache.generation()
                || scanTick > tick || scanTick == Long.MIN_VALUE
                || (tick != scanTick && (tick - scanTick >= 3
                || Mth.lengthSquared(x - scanX, y - scanY, z - scanZ) > 0.05 * 0.05));
        if (refresh) scan(player, x, y, z, tick);
        if (count == 0) {
            clear(model);
            return;
        }

        rotation.rotationY(-pose.bodyYaw * Mth.DEG_TO_RAD);
        if (pose.rotation() == null) rotation.rotateX(pose.bodyPitch * Mth.DEG_TO_RAD);
        else rotation.mul(pose.rotation());
        translation.set(pose.translation);
        // The render backends rotate explicit body rotations about the torso pivot.
        if (pose.rotation() != null) {
            translation.y -= 0.86f;
            translation.rotate(rotation);
            translation.y += 0.86f;
        } else {
            translation.rotate(rotation);
        }
        x += translation.x * outerScale;
        y += translation.y * outerScale;
        z += translation.z * outerScale;
        model.setWorldClothTerrain(refresh || !sent ? boxes : null, count,
                x - originX, y - originY, z - originZ, originX, originY, originZ, scale, rotation);
        sent = true;
    }

    public void clear(ModelInstance model) {
        if (sent) {
            model.setWorldClothTerrain(null, 0, 0, 0, 0, 0, 0, 0, 1, rotation.identity());
            sent = false;
        }
    }

    private void scan(AbstractClientPlayer player, double x, double y, double z, long tick) {
        scanX = x;
        scanY = y;
        scanZ = z;
        scanTick = tick;
        scanLevel = player.level();
        generation = VisualTerrainCache.generation();
        originX = Mth.floor(x);
        originY = Mth.floor(y);
        originZ = Mth.floor(z);
        count = 0;

        var level = player.level();
        var context = CollisionContext.of(player);
        // Include the supporting block even if its top is exactly at the bottom of the scan.
        double bottom = y - 0.2, top = y + 1.9;
        int minX = Mth.floor(x - 0.9), maxX = Mth.floor(x + 0.9);
        int minZ = Mth.floor(z - 0.9), maxZ = Mth.floor(z + 0.9);
        int minY = Mth.floor(bottom) - 1, maxY = Mth.floor(top);
        for (int bx = minX; bx <= maxX; bx++) {
            for (int bz = minZ; bz <= maxZ; bz++) {
                for (int by = minY; by <= maxY; by++) {
                    position.set(bx, by, bz);
                    var state = level.getBlockState(position);
                    var shape = state.getCollisionShape(level, position, context);
                    var surface = VisualTerrainCache.surface(state, shape);
                    if (surface == null) continue;
                    for (var box : surface.proxies(shape, state.getOffset(level, position))) {
                        var bounds = box.bounds();
                        if (bx + bounds.maxX < x - 0.9 || bx + bounds.minX > x + 0.9
                                || by + bounds.maxY < bottom || by + bounds.minY > top
                                || bz + bounds.maxZ < z - 0.9 || bz + bounds.minZ > z + 0.9) continue;
                        double distance = Mth.lengthSquared(
                                x - Mth.clamp(x, bx + bounds.minX, bx + bounds.maxX),
                                y + 0.55 - Mth.clamp(y + 0.55, by + bounds.minY, by + bounds.maxY),
                                z - Mth.clamp(z, bz + bounds.minZ, bz + bounds.maxZ));
                        append(box, bx - originX, by - originY, bz - originZ, distance);
                    }
                }
            }
        }
    }

    private void append(VisualTerrainCache.Proxy box, int x, int y, int z, double distance) {
        int index = count;
        if (index == MAX_BOXES) {
            index = 0;
            for (int i = 1; i < count; i++) {
                if (distances[i] > distances[index]) index = i;
            }
            if (distance >= distances[index]) return;
        } else {
            count++;
        }
        distances[index] = distance;
        int i = index * STRIDE;
        boxes[i] = x + box.center().x;
        boxes[i + 1] = y + box.center().y;
        boxes[i + 2] = z + box.center().z;
        boxes[i + 3] = box.halfExtents().x;
        boxes[i + 4] = box.halfExtents().y;
        boxes[i + 5] = box.halfExtents().z;
        boxes[i + 6] = box.rotation().x;
        boxes[i + 7] = box.rotation().y;
        boxes[i + 8] = box.rotation().z;
        boxes[i + 9] = box.rotation().w;
    }
}
