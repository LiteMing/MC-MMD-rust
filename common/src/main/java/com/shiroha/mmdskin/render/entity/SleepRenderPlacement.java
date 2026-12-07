package com.shiroha.mmdskin.render.entity;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.compat.FurnitureSleepCompat;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.scene.MutableRenderPose;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/** Fits the reference pose to the bed once, in the same space used by rendered bones and surface hits. */
public final class SleepRenderPlacement {
    private static final float PILLOW_OFFSET = 0.16f;
    private static final float FOOT_INSET = 0.27f;
    // Estimate the back of the torso from the skeletal length, without treating hair or clothes as support.
    private static final float TORSO_DEPTH_RATIO = 0.065f;

    public record Reference(Vector3f head, Vector3f torso, Vector3f feet) {}

    private SleepRenderPlacement() {}

    public static void apply(LivingEntity entity, ManagedModel model, long animation, float tickDelta,
                             float outerScale, MutableRenderPose pose) {
        resolve(entity, model, animation, tickDelta, outerScale, pose);
        if (model.modelInstance() instanceof BaseModelInstance base) {
            base.setSleepPlacement(new Vector3f(pose.translation).mul(outerScale)
                    .rotateX(pose.bodyPitch * Mth.DEG_TO_RAD).rotateY(-pose.bodyYaw * Mth.DEG_TO_RAD), pose.bodyPitch);
        }
    }

    public static void resolve(LivingEntity entity, ManagedModel model, long animation, float tickDelta,
                               float outerScale, MutableRenderPose pose) {
        var properties = model.renderProperties();
        pose.bodyPitch = properties.sleepingPitch();
        pose.translation.set(properties.sleepingTranslation());
        var direction = entity.getBedOrientation();
        var furniture = direction == null ? FurnitureSleepCompat.slot(entity) : null;
        float headYaw = furniture != null ? furniture.headYaw()
                : direction != null ? direction.toYRot() : 90 - entity.getYRot();

        var reference = reference(model, animation);
        float scale = outerScale * model.modelInstance().modelSpaceScale();
        if (reference == null || !(scale > 0) || !Float.isFinite(scale)) {
            pose.bodyYaw = headYaw + model.animationLibrary().sleepYawOffsetDegrees();
            return;
        }
        var bodyAxis = new Vector3f(reference.head).sub(reference.feet);
        if (Math.hypot(bodyAxis.x, bodyAxis.z) < Math.abs(bodyAxis.y) * 0.5f && pose.bodyPitch == 0) {
            pose.bodyPitch = 90;
        }
        float pitch = pose.bodyPitch * Mth.DEG_TO_RAD;
        bodyAxis.rotateX(pitch);
        pose.bodyYaw = headYaw + (float)Math.atan2(bodyAxis.x, bodyAxis.z) * Mth.RAD_TO_DEG;
        var head = new Vector3f(reference.head).rotateX(pitch);
        var feet = new Vector3f(reference.feet).rotateX(pitch);
        var torso = new Vector3f(reference.torso).rotateX(pitch);
        Vec3 anchor = furniture != null ? furniture.position() : entity.position();
        var landmark = head;
        var bed = entity.getSleepingPos().orElse(null);
        if (direction != null && bed != null) {
            var state = entity.level().getBlockState(bed);
            if (state.getBlock() instanceof BedBlock) {
                if (state.getValue(BedBlock.PART) == BedPart.FOOT) bed = bed.relative(direction);
                var mattress = entity.level().getBlockState(bed);
                var surface = mattress.getCollisionShape(entity.level(), bed);
                if (mattress.getBlock() instanceof BedBlock && !surface.isEmpty()) {
                    float center = (PILLOW_OFFSET - 1 - FOOT_INSET) * 0.5f;
                    anchor = new Vec3(bed.getX() + .5 + center * direction.getStepX(), bed.getY() + surface.max(Direction.Axis.Y),
                            bed.getZ() + .5 + center * direction.getStepZ());
                    landmark = new Vector3f(head).lerp(feet, .5f);
                }
            }
        } else if (direction == null) {
            // Furniture places the marker a sixteenth above the authored support surface.
            anchor = anchor.add(0, -1.0 / 16.0, 0);
        }

        var origin = new Vec3(Mth.lerp(tickDelta, entity.xo, entity.getX()), Mth.lerp(tickDelta, entity.yo, entity.getY()),
                Mth.lerp(tickDelta, entity.zo, entity.getZ()));
        var delta = anchor.subtract(origin);
        var correction = new Vector3f((float)delta.x, (float)delta.y, (float)delta.z)
                .rotateY(pose.bodyYaw * Mth.DEG_TO_RAD);
        correction.x -= landmark.x * scale;
        correction.y -= (torso.y - bodyAxis.length() * TORSO_DEPTH_RATIO) * scale;
        correction.z -= landmark.z * scale;
        pose.translation.add(correction.rotateX(-pitch).div(outerScale));
    }

    private static Reference reference(ManagedModel model, long animation) {
        var state = model.entityState();
        if (state.sleepReferenceAnimation == animation) return state.sleepReference;
        state.sleepReferenceAnimation = animation;
        state.sleepReference = null;
        if (animation == 0 || !(model.modelInstance() instanceof BaseModelInstance base)) return null;
        String[] names = {"頭", "上半身2", "左足首", "右足首"};
        long handle = base.getModelHandle();
        var nativeFunc = NativeFunc.GetInst();
        float[] rest = new float[3];
        for (int i = 0; i < names.length; i++) {
            if (nativeFunc.GetBoneRestPosition(handle, names[i], rest)) continue;
            String alias = base.findHumanoidBoneAlias(names[i]);
            if (alias != null) names[i] = alias;
            else if (i == 1) {
                String spine = "上半身";
                String spineAlias = base.findHumanoidBoneAlias(spine);
                names[i] = nativeFunc.GetBoneRestPosition(handle, spine, rest) || spineAlias == null ? spine : spineAlias;
            }
        }
        float[] positions = new float[12];
        if (!nativeFunc.SampleSleepBones(handle, animation, names, positions)) return null;
        var head = new Vector3f(positions[0], positions[1], positions[2]);
        var torso = new Vector3f(positions[3], positions[4], positions[5]);
        var feet = new Vector3f(positions[6], positions[7], positions[8]);
        var right = new Vector3f(positions[9], positions[10], positions[11]);
        if (right.isFinite()) {
            if (feet.isFinite()) feet.lerp(right, .5f);
            else feet.set(right);
        }
        if (!head.isFinite() || !feet.isFinite() || head.distanceSquared(feet) < 1e-6f) return null;
        if (!torso.isFinite()) torso.set(head).lerp(feet, .26f);
        return state.sleepReference = new Reference(head, torso, feet);
    }
}
