package com.shiroha.mmdskin.compat;

import java.lang.reflect.Method;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.LogManager;
import org.joml.Vector3fc;

/** Reads the active, world-oriented sleep slot published by Immersive Furniture. */
public final class FurnitureSleepCompat {
    public record Slot(Vec3 position, float headYaw) {}

    private static final Access ACCESS = connect();

    private FurnitureSleepCompat() {}

    public static Slot slot(LivingEntity entity) {
        if (ACCESS == null) return null;
        return ACCESS.read(entity);
    }

    private static Access connect() {
        try {
            var type = Class.forName("net.conczin.immersive_furniture.InteractionManager");
            var interaction = type.getMethod("getInteraction", LivingEntity.class);
            var pos = interaction.getReturnType().getMethod("pos");
            var offset = interaction.getReturnType().getMethod("offset");
            var marker = offset.getReturnType();
            return new Access(type.getField("INSTANCE").get(null), interaction, pos, offset,
                    marker.getMethod("offset"), marker.getMethod("rotation"), marker.getMethod("pose"));
        } catch (ClassNotFoundException absent) {
            return null;
        } catch (ReflectiveOperationException | LinkageError error) {
            LogManager.getLogger().warn("Could not bind Immersive Furniture sleep slots", error);
            return null;
        }
    }

    private record Access(Object manager, Method interaction, Method position, Method marker,
                          Method offset, Method rotation, Method pose) {
        Slot read(LivingEntity entity) {
            try {
                var state = interaction.invoke(manager, entity);
                if (state == null) return null;
                var value = marker.invoke(state);
                if (pose.invoke(value) != Pose.SLEEPING) return null;
                var block = (BlockPos) position.invoke(state);
                if (entity.getSleepingPos().filter(block::equals).isEmpty()) return null;
                var delta = (Vector3fc) offset.invoke(value);
                float angle = (float) rotation.invoke(value);
                if (!delta.isFinite() || !Float.isFinite(angle)) return null;
                return new Slot(new Vec3(block.getX() + (double)delta.x(), block.getY() + (double)delta.y(),
                        block.getZ() + (double)delta.z()), 180 + angle);
            } catch (ReflectiveOperationException error) {
                return null;
            }
        }
    }
}
