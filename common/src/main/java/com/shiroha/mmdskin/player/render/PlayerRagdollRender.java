package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelInstance;
import com.shiroha.mmdskin.render.scene.MutableRenderPose;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Client visual only. A corpse samples nearby block shapes once, in world axes. */
final class PlayerRagdollRender {
    private static final int MAX_ACTIVE = 4;
    private static final int MAX_BOXES = 64;
    private static final long LIFETIME_NANOS = 1_500_000_000L;
    private static final Map<ModelInstance, Fall> ACTIVE = new IdentityHashMap<>();

    private PlayerRagdollRender() {}

    static void apply(AbstractClientPlayer player, ManagedModel managed, MutableRenderPose pose,
                      float worldScale, float tickDelta, boolean allow) {
        var model = managed.modelInstance();
        long now = System.nanoTime();
        if (!ACTIVE.isEmpty()) {
            var iterator = ACTIVE.entrySet().iterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                if (now >= entry.getValue().expires || entry.getKey().getModelHandle() == 0) {
                    entry.getKey().stopPlayerRagdoll();
                    iterator.remove();
                }
            }
        }

        var data = managed.entityState();
        if (player.isAlive()) data.ragdollAttempted = false;
        if (player.isAlive() || !allow || !ConfigManager.isPlayerRagdollEnabled()) {
            if (ACTIVE.remove(model) != null) model.stopPlayerRagdoll();
            return;
        }

        Fall fall = ACTIVE.get(model);
        var camera = Minecraft.getInstance().getCameraEntity();
        if (fall == null && !data.ragdollAttempted && player.deathTime < 8
                && player.getVehicle() == null && camera != null && player.distanceToSqr(camera) <= 144
                && ACTIVE.size() < MAX_ACTIVE && !data.playStageAnim) {
            data.ragdollAttempted = true;
            var origin = interpolatedPosition(player, tickDelta);
            float scale = worldScale * model.modelSpaceScale();
            var boxes = new float[MAX_BOXES * 6];
            int count = collisionBoxes(player, origin, boxes);
            Vec3 velocity = player.getDeltaMovement();
            // Remote interpolation can carry the death impulse even when the entity's velocity is zero.
            if (velocity.lengthSqr() < 1e-6) {
                Vec3 displacement = new Vec3(player.getX() - player.xo, player.getY() - player.yo, player.getZ() - player.zo);
                if (displacement.lengthSqr() < 9) velocity = displacement;
            }
            velocity = velocity.scale(20);
            if (model.startPlayerRagdoll(pose.bodyYaw, scale, (float) velocity.x, (float) velocity.y,
                    (float) velocity.z, boxes, count)) {
                fall = new Fall(origin, pose.bodyYaw, now + LIFETIME_NANOS);
                ACTIVE.put(model, fall);
            }
        }
        if (fall != null) {
            Vec3 delta = fall.origin.subtract(interpolatedPosition(player, tickDelta));
            Vec3 offset = delta.yRot(fall.yaw * Mth.DEG_TO_RAD).scale(1 / worldScale);
            pose.bodyYaw = fall.yaw;
            pose.bodyPitch = 0;
            pose.glideRotation = null;
            pose.bodyRotation = null;
            pose.translation.set((float) offset.x, (float) offset.y, (float) offset.z);
        }
    }

    private static int collisionBoxes(AbstractClientPlayer player, Vec3 origin, float[] out) {
        var area = new AABB(origin.x - 2.0, origin.y - 2.0, origin.z - 2.0,
                origin.x + 2.0, origin.y + 2.3, origin.z + 2.0);
        int count = 0;
        for (var shape : player.level().getBlockCollisions(player, area)) {
            for (var box : shape.toAabbs()) {
                int i = count * 6;
                out[i] = (float) (box.minX - origin.x);
                out[i + 1] = (float) (box.minY - origin.y);
                out[i + 2] = (float) (box.minZ - origin.z);
                out[i + 3] = (float) (box.maxX - origin.x);
                out[i + 4] = (float) (box.maxY - origin.y);
                out[i + 5] = (float) (box.maxZ - origin.z);
                if (++count == MAX_BOXES) return count;
            }
        }
        return count;
    }

    private static Vec3 interpolatedPosition(AbstractClientPlayer player, float delta) {
        return new Vec3(Mth.lerp(delta, player.xo, player.getX()),
                Mth.lerp(delta, player.yo, player.getY()), Mth.lerp(delta, player.zo, player.getZ()));
    }

    private record Fall(Vec3 origin, float yaw, long expires) {}
}
