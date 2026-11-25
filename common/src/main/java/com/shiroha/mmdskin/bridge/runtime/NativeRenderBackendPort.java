package com.shiroha.mmdskin.bridge.runtime;

import java.nio.ByteBuffer;

/** 文件职责：定义渲染后端读取模型数据与驱动 native 更新的能力边界。 */
public interface NativeRenderBackendPort extends NativeModelPort, NativeModelLoadPort, NativeModelQueryPort, NativeScenePort {

    void changeModelAnimation(long modelHandle, long animationHandle, long layer);

    void transitionLayerTo(long modelHandle, long layer, long animationHandle, float transitionTime);

    void setLayerLoop(long modelHandle, long layer, boolean loop);

    void resetModelPhysics(long modelHandle);

    void setPhysicsEnabled(long modelHandle, boolean enabled);

    void updateModel(long modelHandle, float deltaTime);

    void updateAnimationOnly(long modelHandle, float deltaTime);

    int getIndexElementSize(long modelHandle);

    long getIndexDataAddress(long modelHandle);

    long getPositionDataAddress(long modelHandle);

    long getNormalDataAddress(long modelHandle);

    long getUvDataAddress(long modelHandle);
    long getSphereUvDataAddress(long modelHandle);
    String getMaterialSphereTexturePath(long modelHandle, int materialIndex);
    String getMaterialToonTexturePath(long modelHandle, int materialIndex);
    int getMaterialSharedToon(long modelHandle, int materialIndex);
    int getMaterialSphereMode(long modelHandle, int materialIndex);
    boolean getPmxRenderMaterial(long modelHandle, int materialIndex, float[] values);
    boolean isLayerAnimationFinished(long modelHandle, long layer);
    float getLocomotionPhase(long modelHandle);
    void setLocomotion(long modelHandle, float phase, float speed);
    int getFootIkPositions(long modelHandle, float[] positions);
    boolean getRenderBounds(long modelHandle, int gpuBones, int gpuMorphs, float[] bounds);
    void setFootTerrain(long modelHandle, float[] offsets);
    void setWorldClothTerrain(long modelHandle, float[] boxes, int count, double x, double y, double z,
                              int originX, int originY, int originZ, float scale, org.joml.Quaternionfc rotation);
    boolean startPlayerRagdoll(long modelHandle, float yaw, float scale, float vx, float vy, float vz, float[] boxes, int count);
    void stopPlayerRagdoll(long modelHandle);

    void copyNativeDataToBuffer(ByteBuffer targetBuffer, long sourceAddress, int size);

    int copyOriginalPositionsToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount);

    int copyOriginalNormalsToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount);

    int copyBoneIndicesToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount);

    int copyBoneWeightsToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount);

    int copySkinningMatricesToBuffer(long modelHandle, ByteBuffer targetBuffer);

    void initGpuSkinningData(long modelHandle);

    boolean gpuMorphsFitBudget(long modelHandle);

    void initGpuMorphData(long modelHandle);

    void initGpuUvMorphData(long modelHandle);

    long copyGpuMorphOffsetsToBuffer(long modelHandle, ByteBuffer targetBuffer);

    int copyGpuMorphWeightsToBuffer(long modelHandle, ByteBuffer targetBuffer);

    long copyGpuUvMorphOffsetsToBuffer(long modelHandle, ByteBuffer targetBuffer);

    int copyGpuUvMorphWeightsToBuffer(long modelHandle, ByteBuffer targetBuffer);

    int getMaterialMorphResultCount(long modelHandle);

    int copyMaterialMorphResultsToBuffer(long modelHandle, ByteBuffer targetBuffer);

    int getSubMeshCount(long modelHandle);

    int batchGetSubMeshData(long modelHandle, ByteBuffer targetBuffer);
}
