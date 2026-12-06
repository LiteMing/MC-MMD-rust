package com.shiroha.mmdskin.player.runtime;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

final class FirstPersonCameraCollision {
    private static final double CLEARANCE = 0.15;
    private static final double WALL_GAP = 0.001;
    private static final double MAX_CAMERA_OFFSET = 8;

    private FirstPersonCameraCollision() {}

    static Vec3 safeAnchor(Level level, Entity entity, Vec3 interpolated, Vec3 current) {
        if (isClear(level, entity, interpolated)) return interpolated;
        if (isClear(level, entity, current)) return current;
        // A non-suffocating shape can still contain the vanilla eye, for example after teleporting.
        for (double distance = 0.25; distance <= 1; distance += 0.25) {
            for (Direction direction : Direction.values()) {
                Vec3 candidate = current.relative(direction, distance);
                if (isClear(level, entity, candidate)) return candidate;
            }
        }
        return current;
    }

    private static boolean isClear(Level level, Entity entity, Vec3 eye) {
        return !level.getBlockCollisions(entity, AABB.ofSize(eye, WALL_GAP, WALL_GAP, WALL_GAP)).iterator().hasNext();
    }

    static Vec3 limit(Level level, Entity entity, Vec3 anchor, Vec3 goal) {
        Vec3 delta = goal.subtract(anchor);
        double length = delta.length();
        if (!Double.isFinite(length)) return anchor;
        if (length > MAX_CAMERA_OFFSET) {
            goal = anchor.add(delta.scale(MAX_CAMERA_OFFSET / length));
        }
        var sweep = new AABB(anchor, goal).inflate(CLEARANCE + WALL_GAP);
        return limit(anchor, goal, level.getBlockCollisions(entity, sweep));
    }

    static Vec3 limit(Vec3 anchor, Vec3 goal, Iterable<VoxelShape> blockers) {
        double distance = anchor.distanceTo(goal);
        if (distance == 0) return goal;
        double allowed = distance;
        for (VoxelShape shape : blockers) {
            for (AABB box : shape.toAabbs()) {
                double outside = Math.max(Math.max(box.minX - anchor.x, anchor.x - box.maxX),
                        Math.max(Math.max(box.minY - anchor.y, anchor.y - box.maxY),
                                Math.max(box.minZ - anchor.z, anchor.z - box.maxZ)));
                if (outside < 0) return anchor;
                // A nearby vanilla eye defines the clearance it can already fit without blocking retreat.
                AABB barrier = box.inflate(Math.min(CLEARANCE, Math.max(0, outside - WALL_GAP)));
                var hit = barrier.clip(anchor, goal);
                if (hit.isPresent()) allowed = Math.min(allowed, anchor.distanceTo(hit.get()) - WALL_GAP);
            }
        }
        return allowed >= distance ? goal : anchor.lerp(goal, Math.max(0, allowed) / distance);
    }
}
