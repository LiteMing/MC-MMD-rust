package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.compat.BarrelRollCompat;
import com.shiroha.mmdskin.model.runtime.ModelRenderProperties;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.player.runtime.EntityAnimState;
import com.shiroha.mmdskin.render.scene.MutableRenderPose;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.joml.Quaternionf;

/** 文件职责：集中计算玩家模型渲染姿态与模型属性读取。 */
public final class PlayerRenderHelper {

    private PlayerRenderHelper() {}

    public static MutableRenderPose calculateMutableRenderPose(AbstractClientPlayer player, ManagedModel modelData, float tickDelta) {
        return calculateMutableRenderPose(player, modelData, tickDelta, true);
    }

    static MutableRenderPose calculateMutableRenderPose(AbstractClientPlayer player, ManagedModel modelData,
                                                        float tickDelta, boolean allowFlightLean) {
        MutableRenderPose params = new MutableRenderPose();
        ModelRenderProperties renderProperties = modelData.renderProperties();
        float vrBodyYaw = FirstPersonManager.vrRuntime().getBodyYawDegrees(player, tickDelta);
        params.bodyYaw = Float.isFinite(vrBodyYaw) ? vrBodyYaw : player.yBodyRot;
        params.bodyPitch = 0.0f;
        params.translation.zero();

        var flightLean = modelData.entityState().flightLean;
        boolean leanAllowed = allowFlightLean && player.isAlive() && !modelData.entityState().playStageAnim
                && !player.isPassenger() && !player.isSleeping() && !player.isSwimming() && !player.isVisuallyCrawling();
        if (!leanAllowed || player.isFallFlying()) flightLean.reset();

        if (player.isFallFlying()) {
            float duration = player.getFallFlyingTicks() + tickDelta;
            float blend = Mth.clamp(duration * duration / 100f, 0f, 1f);
            float pitch = player.isAutoSpinAttack() ? 0f : blend * (90f + Mth.lerp(tickDelta, player.xRotO, player.getXRot()));
            float bank = BarrelRollCompat.roll(player, tickDelta);
            if (!Float.isFinite(bank)) {
                var look = player.getViewVector(tickDelta);
                var velocity = player.getDeltaMovementLerped(tickDelta);
                bank = (float) (Math.atan2(velocity.x * look.z - velocity.z * look.x,
                        velocity.x * look.x + velocity.z * look.z) * Mth.RAD_TO_DEG);
                if (velocity.horizontalDistanceSqr() < 1e-7 || look.horizontalDistanceSqr() < 1e-7) bank = 0f;
            } else {
                params.bodyYaw = Mth.rotLerp(tickDelta, player.yRotO, player.getYRot());
            }
            params.bodyPitch = pitch + renderProperties.flyingPitch();
            params.glideRotation = new Quaternionf().rotationX(params.bodyPitch * Mth.DEG_TO_RAD)
                    .rotateY(bank * Mth.DEG_TO_RAD);
            params.translation.set(renderProperties.flyingTranslation());
        } else if (player.isSleeping()) {
            params.bodyYaw = player.getBedOrientation().toYRot() + 180.0f;
            params.bodyPitch = renderProperties.sleepingPitch();
            params.translation.set(renderProperties.sleepingTranslation());
        } else if (player.isSwimming()) {
            params.bodyPitch = player.getXRot() + renderProperties.swimmingPitch();
            params.translation.set(renderProperties.swimmingTranslation());
        } else if (player.isVisuallyCrawling()) {
            params.bodyPitch = renderProperties.crawlingPitch();
            params.translation.set(renderProperties.crawlingTranslation());
        } else if (leanAllowed) {
            flightLean.apply(params, player.getAbilities().flying, player.tickCount, tickDelta,
                    player.getX() - player.xo, player.getZ() - player.zo);
        }

        return params;
    }

    public static float[] getModelSize(ManagedModel modelData) {
        return new float[] {
                modelData.renderProperties().modelScale(),
                modelData.renderProperties().inventoryScale()
        };
    }

    static void updateFootTerrain(AbstractClientPlayer player, ManagedModel managed, float size, float yaw, float tickDelta) {
        var model = managed.modelInstance();
        var data = managed.entityState();
        boolean grounded = switch (data.stateLayers[0] == null ? EntityAnimState.State.Air : data.stateLayers[0]) {
            case Idle, Walk, Sprint, Sneak, SneakWalk, Land -> true;
            default -> false;
        };
        float scale = size * model.modelSpaceScale();
        if (!grounded || data.playCustomAnim || !player.onGround() || !(scale > 0.0f)) {
            clearFootTerrain(managed);
            return;
        }
        float[] feet = data.footIkPositions;
        int mask = model.getFootIkPositions(feet);
        if (mask == 0) return;

        double angle = Math.toRadians(yaw);
        double sin = Math.sin(angle);
        double cos = Math.cos(angle);
        double x = Mth.lerp(tickDelta, player.xo, player.getX());
        double y = Mth.lerp(tickDelta, player.yo, player.getY());
        double z = Mth.lerp(tickDelta, player.zo, player.getZ());
        boolean walking = switch (data.stateLayers[0]) {
            case Walk, Sprint, SneakWalk -> true;
            default -> false;
        };
        float[] offsets = data.footTerrainOffsets;
        java.util.Arrays.fill(offsets, 0f);
        for (int side = 0; side < 2; side++) {
            if ((mask & (1 << side)) == 0) continue;
            int index = side * 3;
            double footX = x + scale * (cos * feet[index] - sin * feet[index + 1]);
            double footZ = z + scale * (sin * feet[index] + cos * feet[index + 1]);
            offsets[index + 1] = groundOffset(player, footX, y, footZ, scale);

            if (!walking || feet[index + 2] > 0.045f) {
                data.footInContact[side] = false;
                continue;
            }
            if (!data.footInContact[side]) {
                data.footInContact[side] = true;
                data.footAnchorX[side] = footX;
                data.footAnchorZ[side] = footZ;
            }
            double dx = data.footAnchorX[side] - footX;
            double dz = data.footAnchorZ[side] - footZ;
            double distance = Math.hypot(dx, dz);
            // Give back the correction when the stride exceeds the leg's useful reach.
            double influence = 1.0 - Mth.clamp((distance - 0.11) / 0.17, 0.0, 1.0);
            offsets[index] = (float) ((cos * dx + sin * dz) * influence / scale);
            offsets[index + 2] = (float) ((cos * dz - sin * dx) * influence / scale);
        }
        model.setFootTerrain(offsets);
    }

    static void clearFootTerrain(ManagedModel managed) {
        var data = managed.entityState();
        data.footInContact[0] = false;
        data.footInContact[1] = false;
        managed.modelInstance().setFootTerrain(null);
    }

    private static float groundOffset(AbstractClientPlayer player, double x, double y, double z, float scale) {
        int columnX = Mth.floor(x);
        int columnZ = Mth.floor(z);
        double localX = x - columnX;
        double localZ = z - columnZ;
        double highest = Double.NEGATIVE_INFINITY;
        var level = player.level();
        var context = CollisionContext.of(player);
        for (int height = Mth.floor(y - 0.6); height <= Mth.floor(y + 0.35); height++) {
            BlockPos pos = new BlockPos(columnX, height, columnZ);
            for (var box : level.getBlockState(pos).getCollisionShape(level, pos, context).toAabbs()) {
                double surface = height + box.maxY;
                if (surface >= y - 0.6 && surface <= y + 0.35
                        && localX >= box.minX && localX <= box.maxX && localZ >= box.minZ && localZ <= box.maxZ) {
                    highest = Math.max(highest, surface);
                }
            }
        }
        return Double.isFinite(highest) ? (float) ((highest - y) / scale) : 0.0f;
    }
}
