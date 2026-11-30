package com.shiroha.mmdskin.model.runtime;

import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.render.scene.RenderScene;
import net.minecraft.world.entity.Entity;
import org.joml.Vector3f;
import org.joml.Quaternionfc;

/** 文件职责：定义 MMD 运行时模型实例的统一能力边界。 */
public interface ModelInstance {

    void render(
            Entity entity,
            float entityYaw,
            float entityPitch,
            Vector3f entityTranslation,
            float tickDelta,
            PoseStack poseStack,
            int packedLight,
            RenderScene scene);

    void changeAnim(long animHandle, long layer);

    default void render(Entity entity, float yaw, float pitch, Vector3f translation, float tickDelta,
                        PoseStack stack, int light, RenderScene scene, Quaternionfc glideRotation) {
        render(entity, yaw, pitch, translation, tickDelta, stack, light, scene);
    }

    void transitionAnim(long animHandle, long layer, float transitionTime);

    default void setLayerLoop(long layer, boolean loop) {
    }

    default void setLayerWeight(long layer, float weight) {
    }

    default boolean isLayerAnimationFinished(long layer) {
        return true;
    }

    default float locomotionPhase() { return 0f; }

    default void setLocomotion(float phase, float speed) { }

    default int getFootIkPositions(float[] positions) { return 0; }

    default void setFootTerrain(float[] offsets) { }
    default boolean prepareWorldMeshCloth(double x, double y, double z, boolean terrainChanged) { return false; }
    default void suspendWorldMeshCloth() { }
    default void setWorldClothTerrain(float[] boxes, int count, double x, double y, double z,
                                      int originX, int originY, int originZ, float scale, org.joml.Quaternionfc rotation) { }

    default boolean startPlayerRagdoll(float yaw, float scale, float vx, float vy, float vz, float[] boxes, int count) {
        return false;
    }

    default void stopPlayerRagdoll() { }

    default void applySidecar(com.shiroha.mmdskin.asset.catalog.ModelSidecar sidecar) { }
    default float modelSpaceScale() { return 1.0f; }

    void resetPhysics();

    default void suspendPhysicsForStage() { }
    default void suspendPhysicsForStageExit() { }

    long getModelHandle();

    String getModelDir();

    default String getModelName() {
        String dir = getModelDir();
        if (dir == null || dir.isEmpty()) {
            return "";
        }
        String normalized = dir.replace('\\', '/');
        if (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        int slash = normalized.lastIndexOf('/');
        return slash >= 0 ? normalized.substring(slash + 1) : normalized;
    }

    boolean setLayerBoneMask(int layer, String rootBoneName);

    boolean setLayerBoneExclude(int layer, String rootBoneName);

    void dispose();

    default long getVramUsage() {
        return 0L;
    }

    long getRamUsage();

    default long modelHandle() {
        return getModelHandle();
    }

    default String modelDir() {
        return getModelDir();
    }

    default String modelName() {
        return getModelName();
    }

    default long vramUsage() {
        return getVramUsage();
    }

    default long ramUsage() {
        return getRamUsage();
    }
}
