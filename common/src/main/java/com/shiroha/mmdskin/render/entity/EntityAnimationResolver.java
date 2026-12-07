package com.shiroha.mmdskin.render.entity;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.api.SleepPoseTimeline;
import com.shiroha.mmdskin.stage.domain.model.StageOrigin;

import com.shiroha.mmdskin.stage.client.StageActorPlacement;

import com.shiroha.mmdskin.compat.cchat.NpcSpeechPresentationController;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ScriptedModelStateClient;
import com.shiroha.mmdskin.player.runtime.EntityAnimState;
import com.shiroha.mmdskin.render.pipeline.BodyMorphTransitionClient;
import com.shiroha.mmdskin.render.scene.MutableRenderPose;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.joml.Vector3f;

/**
 * 通用实体动画状态解析器。
 */
public final class EntityAnimationResolver {

    private EntityAnimationResolver() {
    }

    public static void resolve(Entity entity, ManagedModel model,
                                float entityYaw, float tickDelta, MutableRenderPose params) {

        if (entity instanceof LivingEntity living) {
            params.bodyYaw = Mth.rotLerp(tickDelta, living.yBodyRotO, living.yBodyRot);
        } else {
            params.bodyYaw = entityYaw;
        }
        params.bodyPitch = 0.0f;
        params.translation.zero();

        if (model.entityState().playStageAnim && entity.isAlive()) {
            clearSleepPhase(model);
            if (StageActorPlacement.origin(entity) != null) {
                params.bodyYaw = StageOrigin.YAW;
            }
            return;
        }

        if (entity instanceof LivingEntity living) {
            if (!living.isSleeping() || !living.isAlive()) clearSleepPhase(model);
            if (ScriptedModelStateClient.updateAnimation(living, model, !living.isSleeping())) {
                NpcSpeechPresentationController.update(living, model);
                return;
            }
            if (living.getHealth() <= 0.0f) {
                changeAnimOnce(model, EntityAnimState.State.Die, 0);
                NpcSpeechPresentationController.update(living, model);
                return;
            }
            if (living.isSleeping()) {
                var sleep = BodyMorphTransitionClient.sleep(living.getUUID());
                boolean phased = sleep != null && sleep.phased(model.modelName());
                var bedDir = living.getBedOrientation();
                if (bedDir != null) {
                    params.bodyYaw = bedDir.toYRot() + (phased ? 180 : model.animationLibrary().sleepYawOffsetDegrees());
                }
                params.bodyPitch = model.renderProperties().sleepingPitch();
                params.translation.set(model.renderProperties().sleepingTranslation());
                long animation = phased ? model.animationLibrary().bundledSleepAnimation() : model.animationLibrary().animation("sleep");
                var state = model.entityState();
                if (state.stateLayers[0] != EntityAnimState.State.Sleep || state.sleepAnimation != animation) {
                    state.stateLayers[0] = EntityAnimState.State.Sleep;
                    state.sleepAnimation = animation;
                    state.sleepDuration = animation == 0 ? 0 : NativeFunc.GetInst().GetAnimMaxFrame(animation);
                    model.modelInstance().setLayerLoop(0, true);
                    model.modelInstance().transitionAnim(animation, 0, 0.18f);
                }
                syncSleepPhase(living, model, sleep, phased, animation, tickDelta);
                NpcSpeechPresentationController.update(living, model);
                return;
            }
        }

        boolean hasMovement = entity.getX() - entity.xo != 0.0f
                           || entity.getZ() - entity.zo != 0.0f;

        if (entity.isVehicle() && hasMovement) {
            changeAnimOnce(model, EntityAnimState.State.Driven, 0);
        } else if (entity.isVehicle()) {
            changeAnimOnce(model, EntityAnimState.State.Ridden, 0);
        } else if (entity.isSwimming()) {
            changeAnimOnce(model, EntityAnimState.State.Swim, 0);
        } else if (hasMovement && entity.getVehicle() == null) {
            changeAnimOnce(model, EntityAnimState.State.Walk, 0);
        } else {
            changeAnimOnce(model, EntityAnimState.State.Idle, 0);
        }

        if (entity instanceof LivingEntity living) {
            NpcSpeechPresentationController.update(living, model);
        }
    }

    private static void syncSleepPhase(LivingEntity entity, ManagedModel model, BodyMorphTransitionClient.Sleep sleep,
                                       boolean phased, long animation, float partialTick) {
        if (sleep == null || animation == 0) {
            clearSleepPhase(model);
            return;
        }
        var nativeFunc = NativeFunc.GetInst();
        long now = entity.level().getGameTime();
        float frame = phased ? SleepPoseTimeline.frame(sleep.start(), now, partialTick)
                : SleepPoseTimeline.loopingFrame(sleep.start(), now, partialTick, model.entityState().sleepDuration);
        nativeFunc.SetBodySleepPhase(model.modelInstance().modelHandle(), frame, phased ? SleepPoseTimeline.armWeight(frame) : 1);
        model.entityState().phasedSleep = true;
    }

    private static void clearSleepPhase(ManagedModel model) {
        if (!model.entityState().phasedSleep) return;
        NativeFunc.GetInst().SetBodySleepPhase(model.modelInstance().modelHandle(), -1, 1);
        model.entityState().phasedSleep = false;
    }

    private static void changeAnimOnce(ManagedModel model,
                                        EntityAnimState.State targetState, int layer) {
        if (model.entityState().stateLayers[layer] != targetState) {
            model.entityState().stateLayers[layer] = targetState;
            String property = EntityAnimState.getPropertyName(targetState);
            model.modelInstance().setLayerLoop(layer, targetState != EntityAnimState.State.Die);
            model.modelInstance().transitionAnim(model.animationLibrary().animation(property), layer, 0.18f);
        }
    }
}
