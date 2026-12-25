package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.stage.domain.model.StageOrigin;

import com.shiroha.mmdskin.stage.client.StageActorPlacement;

import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.compat.BarrelRollCompat;
import com.shiroha.mmdskin.compat.GlidePoseCompat;
import com.shiroha.mmdskin.model.runtime.ModelRenderProperties;
import com.shiroha.mmdskin.player.animation.AnimationStateManager;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.player.runtime.EntityAnimState;
import com.shiroha.mmdskin.render.scene.MutableRenderPose;
import com.shiroha.mmdskin.render.entity.SleepRenderPlacement;
import com.shiroha.mmdskin.render.terrain.VisualTerrainCache;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.joml.Quaternionf;

/** 文件职责：集中计算玩家模型渲染姿态与模型属性读取。 */
public final class PlayerRenderHelper {

    private PlayerRenderHelper() {}

    /** The VMD pose already lowers the pelvis while keeping its soles planted. */
    public static double crouchOriginCorrection(net.minecraft.world.entity.player.Player player) {
        return player.isCrouching() ? 0.125 : 0.0;
    }

    public static MutableRenderPose calculateMutableRenderPose(AbstractClientPlayer player, ManagedModel modelData, float tickDelta) {
        return calculateMutableRenderPose(player, modelData, tickDelta, true);
    }

    static MutableRenderPose calculateMutableRenderPose(AbstractClientPlayer player, ManagedModel modelData,
                                                        float tickDelta, boolean thirdPerson) {
        MutableRenderPose params = new MutableRenderPose();
        if (modelData.entityState().playStageAnim && StageActorPlacement.origin(player) != null) {
            params.bodyYaw = StageOrigin.YAW;
            modelData.entityState().flightLean.reset();
            return params;
        }
        ModelRenderProperties renderProperties = modelData.renderProperties();
        float vrBodyYaw = FirstPersonManager.vrRuntime().getBodyYawDegrees(player, tickDelta);
        params.bodyYaw = Float.isFinite(vrBodyYaw) ? vrBodyYaw : Mth.rotLerp(tickDelta, player.yBodyRotO, player.yBodyRot);
        params.bodyPitch = 0.0f;
        params.translation.zero();

        var flightLean = modelData.entityState().flightLean;
        boolean swimmingPose = AnimationStateManager.isSwimmingPose(player);
        boolean thirdPersonFlight = thirdPerson && !modelData.entityState().playStageAnim;
        boolean leanAllowed = thirdPersonFlight && player.isAlive()
                && !player.isPassenger() && !player.isSleeping() && !swimmingPose && !player.isVisuallyCrawling();
        if (!leanAllowed || player.isFallFlying()) flightLean.reset();

        if (!player.isAlive()) {
            return params;
        }

        if (player.isFallFlying()) {
            float duration = player.getFallFlyingTicks() + tickDelta;
            float blend = Mth.clamp(duration * duration / 100f, 0f, 1f);
            float pitch = player.isAutoSpinAttack() ? 0f : blend * (90f + Mth.lerp(tickDelta, player.xRotO, player.getXRot()));
            params.bodyPitch = pitch + renderProperties.flyingPitch();
            params.translation.set(renderProperties.flyingTranslation());
            if (thirdPersonFlight) {
                params.glideRotation = GlidePoseCompat.rotation(player, params.bodyYaw, renderProperties.flyingPitch());
                if (params.glideRotation != null) return params;
            }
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
            params.glideRotation = new Quaternionf().rotationX(params.bodyPitch * Mth.DEG_TO_RAD)
                    .rotateY(bank * Mth.DEG_TO_RAD);
        } else if (player.isSleeping()) {
            SleepRenderPlacement.apply(player, modelData, modelData.animationLibrary().animation("sleep"),
                    tickDelta, renderProperties.modelScale(), params);
        } else if (player.isPassenger()) {
            // 骑乘时保持直立姿态，与动画状态机优先级一致
        } else if (swimmingPose) {
            float xRot = Mth.lerp(tickDelta, player.xRotO, player.getXRot());
            if (!Float.isFinite(vrBodyYaw)) {
                params.bodyYaw = Mth.rotLerp(tickDelta, player.yRotO, player.getYRot());
            }
            if (modelData.animationLibrary().isSwimAnimationUpright()) {
                float swimAmount = player.getSwimAmount(tickDelta);
                float blend = swimAmount > 0.0f ? swimAmount : 1.0f;
                params.bodyPitch = blend * (90.0f + xRot) + renderProperties.swimmingPitch();
                params.glideRotation = new Quaternionf().rotationX(params.bodyPitch * Mth.DEG_TO_RAD);
            } else {
                params.bodyPitch = xRot + renderProperties.swimmingPitch();
            }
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
        var state = data.stateLayers[0];
        boolean grounded = switch (state == null ? EntityAnimState.State.Air : state) {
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
        if (mask == 0) {
            clearFootTerrain(managed);
            return;
        }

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
        var context = CollisionContext.of(player);
        var pos = new BlockPos.MutableBlockPos();
        java.util.Arrays.fill(offsets, 0f);
        boolean plantedCrouch = state == EntityAnimState.State.Sneak;
        offsets[13] = plantedCrouch ? 1f : 0f;
        offsets[12] = (plantedCrouch || (feet[2] <= 0.12f && feet[5] <= 0.12f)) && mask == 3 && state != EntityAnimState.State.Sprint
                && state != EntityAnimState.State.Land
                && Math.hypot(player.getX() - player.xo, player.getZ() - player.zo) < 0.13
                ? 1f : 0f;
        for (int side = 0; side < 2; side++) {
            if ((mask & (1 << side)) == 0) continue;
            int index = side * 3;
            double footX = x + scale * (cos * feet[index] - sin * feet[index + 1]);
            double footZ = z + scale * (sin * feet[index] + cos * feet[index + 1]);
            double dx = 0, dz = 0;
            if (walking && feet[index + 2] <= 0.045f) {
                if (!data.footInContact[side] || Math.abs(Mth.wrapDegrees(yaw - data.footAnchorYaw[side])) > 30f) {
                    data.footInContact[side] = true;
                    data.footAnchorX[side] = footX;
                    data.footAnchorZ[side] = footZ;
                    data.footAnchorYaw[side] = yaw;
                }
                dx = data.footAnchorX[side] - footX;
                dz = data.footAnchorZ[side] - footZ;
                // Give back the correction when the stride exceeds the leg's useful reach.
                double influence = 1.0 - Mth.clamp((Math.hypot(dx, dz) - 0.11) / 0.17, 0.0, 1.0);
                dx *= influence;
                dz *= influence;
            } else {
                data.footInContact[side] = false;
            }

            var hit = data.footGroundHit;
            groundOffset(player, footX + dx, y, footZ + dz, context, pos, hit);
            if (!Double.isFinite(hit.y) && (dx != 0 || dz != 0)) {
                data.footInContact[side] = false;
                dx = dz = 0;
                groundOffset(player, footX, y, footZ, context, pos, hit);
            }
            if (!Double.isFinite(hit.y)) {
                data.footInContact[side] = false;
                offsets[12] = 0;
                continue;
            }
            int terrain = side * 6;
            offsets[terrain] = (float) ((cos * dx + sin * dz) / scale);
            offsets[terrain + 1] = (float) ((hit.y - y) / scale);
            offsets[terrain + 2] = (float) ((cos * dz - sin * dx) / scale);
            offsets[terrain + 3] = (float) (cos * hit.nx + sin * hit.nz);
            offsets[terrain + 4] = hit.ny;
            offsets[terrain + 5] = (float) (cos * hit.nz - sin * hit.nx);
        }
        model.setFootTerrain(offsets);
    }

    static void clearFootTerrain(ManagedModel managed) {
        var data = managed.entityState();
        data.footInContact[0] = false;
        data.footInContact[1] = false;
        managed.modelInstance().setFootTerrain(null);
    }

    private static void groundOffset(AbstractClientPlayer player, double x, double y, double z,
                                     CollisionContext context, BlockPos.MutableBlockPos pos, VisualTerrainCache.GroundHit hit) {
        hit.reset();
        var level = player.level();
        double bottom = y - 0.60, top = y + 0.45;
        // Tall collision shapes (fences) and baked models can extend above their own cell.
        int minY = Mth.floor(bottom) - 1;
        int maxY = Mth.floor(top);
        int minX = Mth.floor(x - 0.25), maxX = Mth.floor(x + 0.25);
        int minZ = Mth.floor(z - 0.25), maxZ = Mth.floor(z + 0.25);
        for (int bx = minX; bx <= maxX; bx++) {
            for (int bz = minZ; bz <= maxZ; bz++) {
                for (int by = minY; by <= maxY; by++) {
                    pos.set(bx, by, bz);
                    var state = level.getBlockState(pos);
                    var shape = state.getCollisionShape(level, pos, context);
                    var surface = VisualTerrainCache.surface(state, shape);
                    if (surface != null) {
                        var offset = state.getOffset(level, pos);
                        surface.sample(shape, x - bx, z - bz, by,
                                offset, bottom, top, hit);
                    }
                }
            }
        }
    }
}
