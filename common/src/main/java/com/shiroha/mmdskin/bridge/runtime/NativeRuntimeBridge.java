/* 文件职责：集中封装渲染运行时需要的 native 调用。 */
package com.shiroha.mmdskin.bridge.runtime;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.PhysicsConfigSnapshot;
import java.nio.ByteBuffer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix3f;
import org.joml.Quaternionfc;

/** 文件职责：集中封装渲染运行时需要的 native 调用。 */
public final class NativeRuntimeBridge implements
        NativeRuntimePort,
        NativeModelPort,
        NativeModelLoadPort,
        NativeRenderBackendPort,
        NativeMatrixPort,
        NativeModelQueryPort,
        NativeMorphPort,
        NativeBoneOverridePort,
        NativeScenePort,
        PlatformCapabilityPort {
    private static final Logger logger = LogManager.getLogger();

    private NativeFunc nativeFunc() {
        return NativeFunc.GetInst();
    }

    @Override
    public void applyPhysicsConfig(PhysicsConfigSnapshot physicsConfig) {
        if (physicsConfig == null) {
            throw new IllegalArgumentException("physicsConfig cannot be null");
        }
        try {
            nativeFunc().SetPhysicsConfig(
                    physicsConfig.enabled(),
                    physicsConfig.gravityY(),
                    physicsConfig.physicsFps(),
                    physicsConfig.followFrameRate(),
                    physicsConfig.maxSubstepCount(),
                    physicsConfig.inertiaStrength(),
                    physicsConfig.maxLinearVelocity(),
                    physicsConfig.maxAngularVelocity(),
                    physicsConfig.jointsEnabled(),
                    physicsConfig.debugLog());
            nativeFunc().SetBreastAndAntiClippingConfig(
                    physicsConfig.breastPhysicsEnabled(),
                    physicsConfig.breastPhysicsMode(),
                    physicsConfig.breastPhysicsStrength(),
                    physicsConfig.breastPhysicsStiffness(),
                    physicsConfig.breastPhysicsDamping(),
                    physicsConfig.antiClippingEnabled());
        } catch (UnsatisfiedLinkError e) {
            logger.warn("物理配置 JNI 方法未找到，请重新编译 Rust 库");
        }
    }

    @Override
    public long createMatrix() {
        return nativeFunc().CreateMat();
    }

    @Override
    public void deleteMatrix(long matrixHandle) {
        nativeFunc().DeleteMat(matrixHandle);
    }

    @Override
    public boolean setLayerBoneMask(long modelHandle, int layer, String rootBoneName) {
        return nativeFunc().SetLayerBoneMask(modelHandle, layer, rootBoneName);
    }

    @Override
    public boolean setLayerBoneExclude(long modelHandle, int layer, String rootBoneName) {
        return nativeFunc().SetLayerBoneExclude(modelHandle, layer, rootBoneName);
    }

    @Override
    public long getModelMemoryUsage(long modelHandle) {
        return nativeFunc().GetModelMemoryUsage(modelHandle);
    }

    @Override
    public void changeModelAnimation(long modelHandle, long animationHandle, long layer) {
        nativeFunc().ChangeModelAnim(modelHandle, animationHandle, layer);
    }

    @Override
    public void transitionLayerTo(long modelHandle, long layer, long animationHandle, float transitionTime) {
        nativeFunc().TransitionLayerTo(modelHandle, layer, animationHandle, transitionTime);
    }

    @Override
    public void setLayerLoop(long modelHandle, long layer, boolean loop) {
        nativeFunc().SetLayerLoop(modelHandle, layer, loop);
    }

    @Override
    public void setLayerWeight(long modelHandle, long layer, float weight) {
        nativeFunc().SetLayerWeight(modelHandle, layer, weight);
    }

    @Override
    public void resetModelPhysics(long modelHandle) {
        nativeFunc().ResetModelPhysics(modelHandle);
    }

    @Override
    public void setPhysicsEnabled(long modelHandle, boolean enabled) {
        nativeFunc().SetPhysicsEnabled(modelHandle, enabled);
    }

    @Override
    public void updateModel(long modelHandle, float deltaTime) {
        nativeFunc().UpdateModel(modelHandle, deltaTime);
    }

    private volatile boolean batchUpdateSupported = true;
    private volatile boolean batchUpdateModelsSupported = true;
    private volatile boolean asyncBatchUpdateModelsSupported = true;

    @Override
    public void updateAnimationOnly(long modelHandle, float deltaTime) {
        nativeFunc().UpdateAnimationOnly(modelHandle, deltaTime);
    }

    @Override
    public void batchUpdateAnimationOnly(long[] modelHandles, float[] deltaTimes, float[] physicsFpsCaps, int count) {
        if (count <= 0) {
            return;
        }
        if (batchUpdateSupported) {
            try {
                nativeFunc().BatchUpdateAnimationOnly(modelHandles, deltaTimes, physicsFpsCaps, count);
                return;
            } catch (UnsatisfiedLinkError ignored) {
                batchUpdateSupported = false;
            }
        }
        for (int i = 0; i < count; i++) {
            nativeFunc().UpdateAnimationOnly(modelHandles[i], deltaTimes[i]);
        }
    }

    @Override
    public void batchUpdateModels(long[] modelHandles, float[] deltaTimes, float[] physicsFpsCaps, byte[] cpuSkinningFlags, int count) {
        if (count <= 0) {
            return;
        }
        if (batchUpdateModelsSupported) {
            try {
                nativeFunc().BatchUpdateModels(modelHandles, deltaTimes, physicsFpsCaps, cpuSkinningFlags, count);
                return;
            } catch (UnsatisfiedLinkError ignored) {
                batchUpdateModelsSupported = false;
            }
        }
        for (int i = 0; i < count; i++) {
            if (cpuSkinningFlags != null && cpuSkinningFlags[i] != 0) {
                nativeFunc().UpdateModel(modelHandles[i], deltaTimes[i]);
            } else {
                nativeFunc().UpdateAnimationOnly(modelHandles[i], deltaTimes[i]);
            }
        }
    }

    @Override
    public void beginBatchUpdateModels(long[] modelHandles, float[] deltaTimes, float[] physicsFpsCaps, byte[] cpuSkinningFlags, int count) {
        if (count <= 0) {
            return;
        }
        if (asyncBatchUpdateModelsSupported) {
            try {
                nativeFunc().BeginBatchUpdateModels(modelHandles, deltaTimes, physicsFpsCaps, cpuSkinningFlags, count);
                return;
            } catch (UnsatisfiedLinkError ignored) {
                asyncBatchUpdateModelsSupported = false;
            }
        }
        batchUpdateModels(modelHandles, deltaTimes, physicsFpsCaps, cpuSkinningFlags, count);
    }

    @Override
    public void awaitBatchUpdates() {
        if (!asyncBatchUpdateModelsSupported) {
            return;
        }
        try {
            nativeFunc().AwaitBatchUpdates();
        } catch (UnsatisfiedLinkError ignored) {
            asyncBatchUpdateModelsSupported = false;
        }
    }

    @Override
    public long loadPmxModel(String modelFilePath, String modelDir, long layerCount) {
        return nativeFunc().LoadModelPMX(modelFilePath, modelDir, layerCount);
    }

    @Override
    public long loadPmdModel(String modelFilePath, String modelDir, long layerCount) {
        return nativeFunc().LoadModelPMD(modelFilePath, modelDir, layerCount);
    }

    @Override
    public long loadVrmModel(String modelFilePath, String modelDir, long layerCount) {
        return nativeFunc().LoadModelVRM(modelFilePath, modelDir, layerCount);
    }

    @Override
    public void populateHandMatrix(long modelHandle, long handMatrixHandle, boolean mainHand) {
        if (mainHand) {
            nativeFunc().GetRightHandMat(modelHandle, handMatrixHandle);
        } else {
            nativeFunc().GetLeftHandMat(modelHandle, handMatrixHandle);
        }
    }

    @Override
    public boolean copyMatrixToBuffer(long matrixHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyMatToBuffer(matrixHandle, targetBuffer);
    }

    @Override
    public void setFirstPersonMode(long modelHandle, boolean enabled) {
        nativeFunc().SetFirstPersonMode(modelHandle, enabled);
    }

    @Override
    public void getEyeBonePosition(long modelHandle, float[] output) {
        nativeFunc().GetEyeBonePosition(modelHandle, output);
    }

    @Override
    public void getUnconstrainedEyeBonePosition(long modelHandle, float[] output) {
        nativeFunc().GetUnconstrainedEyeBonePosition(modelHandle, output);
    }

    @Override
    public boolean constrainFirstPersonEye(long modelHandle, boolean constrained, float x, float y, float z,
                                           boolean cpuSkinning) {
        return nativeFunc().ConstrainFirstPersonEye(modelHandle, constrained, x, y, z, cpuSkinning);
    }

    @Override
    public void applyVrTrackingInput(long modelHandle, float[] trackingData) {
        nativeFunc().ApplyVRTrackingInput(modelHandle, trackingData);
    }

    @Override
    public void setVrEnabled(long modelHandle, boolean enabled) {
        nativeFunc().SetVREnabled(modelHandle, enabled);
    }

    @Override
    public void setVrIkParams(long modelHandle, float armIkStrength) {
        nativeFunc().SetVRIKParams(modelHandle, armIkStrength);
    }

    @Override
    public boolean isAndroid() {
        return NativeFunc.isAndroid();
    }

    @Override
    public int getMaterialCount(long modelHandle) {
        return (int) nativeFunc().GetMaterialCount(modelHandle);
    }

    @Override
    public void setMaterialVisible(long modelHandle, int materialIndex, boolean visible) {
        nativeFunc().SetMaterialVisible(modelHandle, materialIndex, visible);
    }

    @Override
    public void setAllMaterialsVisible(long modelHandle, boolean visible) {
        nativeFunc().SetAllMaterialsVisible(modelHandle, visible);
    }

    @Override
    public void deleteModel(long modelHandle) {
        nativeFunc().DeleteModel(modelHandle);
    }

    @Override
    public int getBoneCount(long modelHandle) {
        return nativeFunc().GetBoneCount(modelHandle);
    }

    @Override
    public long getVertexCount(long modelHandle) {
        return nativeFunc().GetVertexCount(modelHandle);
    }

    @Override
    public long getIndexCount(long modelHandle) {
        return nativeFunc().GetIndexCount(modelHandle);
    }

    @Override
    public boolean getBoneTransform(long modelHandle, String boneName, float[] matrix) {
        return nativeFunc().GetBoneTransform(modelHandle, boneName, matrix);
    }

    @Override
    public String getBoneNames(long modelHandle) {
        return nativeFunc().GetBoneNames(modelHandle);
    }

    @Override
    public int copyFirstPersonIndices(long modelHandle, ByteBuffer buffer) {
        return nativeFunc().CopyFirstPersonIndices(modelHandle, buffer);
    }

    @Override
    public int getIndexElementSize(long modelHandle) {
        return (int) nativeFunc().GetIndexElementSize(modelHandle);
    }

    @Override
    public long getIndexDataAddress(long modelHandle) {
        return nativeFunc().GetIndices(modelHandle);
    }

    @Override
    public long getPositionDataAddress(long modelHandle) {
        return nativeFunc().GetPoss(modelHandle);
    }

    @Override
    public long getNormalDataAddress(long modelHandle) {
        return nativeFunc().GetNormals(modelHandle);
    }

    @Override
    public long getUvDataAddress(long modelHandle) {
        return nativeFunc().GetUVs(modelHandle);
    }

    @Override
    public long getSphereUvDataAddress(long modelHandle) {
        return nativeFunc().GetSphereUVs(modelHandle);
    }

    @Override
    public String getMaterialSphereTexturePath(long modelHandle, int materialIndex) {
        return nativeFunc().GetMaterialSpTex(modelHandle, materialIndex);
    }

    @Override
    public String getMaterialToonTexturePath(long modelHandle, int materialIndex) {
        return nativeFunc().GetMaterialToonTex(modelHandle, materialIndex);
    }

    @Override
    public int getMaterialSharedToon(long modelHandle, int materialIndex) {
        return nativeFunc().GetMaterialSharedToon(modelHandle, materialIndex);
    }

    @Override
    public int getMaterialSphereMode(long modelHandle, int materialIndex) {
        return nativeFunc().GetMaterialSpTextureMode(modelHandle, materialIndex);
    }

    @Override
    public boolean getPmxRenderMaterial(long modelHandle, int materialIndex, float[] values) {
        return nativeFunc().GetPmxRenderMaterial(modelHandle, materialIndex, values);
    }

    @Override
    public boolean isLayerAnimationFinished(long modelHandle, long layer) {
        return nativeFunc().IsLayerAnimationFinished(modelHandle, layer);
    }

    @Override
    public boolean hasAnimationTransition(long modelHandle) {
        return nativeFunc().HasAnimationTransition(modelHandle);
    }

    @Override
    public float getLocomotionPhase(long modelHandle) {
        return nativeFunc().GetLocomotionPhase(modelHandle);
    }

    @Override
    public void setLocomotion(long modelHandle, float phase, float speed) {
        nativeFunc().SetLocomotion(modelHandle, phase, speed);
    }

    @Override
    public int getFootIkPositions(long modelHandle, float[] positions) {
        return nativeFunc().GetFootIkPositions(modelHandle, positions);
    }

    @Override
    public boolean getRenderBounds(long modelHandle, int gpuBones, int gpuMorphs, float[] bounds) {
        return nativeFunc().GetRenderBounds(modelHandle, gpuBones, gpuMorphs, bounds);
    }

    @Override
    public void setFootTerrain(long modelHandle, float[] offsets) {
        nativeFunc().SetFootTerrain(modelHandle, offsets);
    }

    @Override
    public void setWorldClothTerrain(long modelHandle, float[] boxes, int count, double x, double y, double z,
                                    int originX, int originY, int originZ, float scale, Quaternionfc rotation) {
        nativeFunc().SetWorldClothTerrain(modelHandle, boxes, count, x, y, z, originX, originY, originZ,
                scale, rotation.x(), rotation.y(), rotation.z(), rotation.w());
    }

    @Override
    public boolean startPlayerRagdoll(long modelHandle, float yaw, float scale, float vx, float vy, float vz, float[] boxes, int count) {
        return nativeFunc().StartPlayerRagdoll(modelHandle, yaw, scale, vx, vy, vz, boxes, count);
    }

    @Override
    public void stopPlayerRagdoll(long modelHandle) {
        nativeFunc().StopPlayerRagdoll(modelHandle);
    }

    @Override
    public void copyNativeDataToBuffer(ByteBuffer targetBuffer, long sourceAddress, int size) {
        nativeFunc().CopyDataToByteBuffer(targetBuffer, sourceAddress, size);
    }

    @Override
    public int copyBonePositionsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyBonePositionsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public int copyOriginalPositionsToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount) {
        return nativeFunc().CopyOriginalPositionsToBuffer(modelHandle, targetBuffer, vertexCount);
    }

    @Override
    public int copyOriginalNormalsToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount) {
        return nativeFunc().CopyOriginalNormalsToBuffer(modelHandle, targetBuffer, vertexCount);
    }

    @Override
    public int copyBoneIndicesToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount) {
        return nativeFunc().CopyBoneIndicesToBuffer(modelHandle, targetBuffer, vertexCount);
    }

    @Override
    public int copyBoneWeightsToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount) {
        return nativeFunc().CopyBoneWeightsToBuffer(modelHandle, targetBuffer, vertexCount);
    }

    @Override
    public int copySkinningMatricesToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopySkinningMatricesToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public int copyRealtimeUvsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyRealtimeUVsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public int getVertexMorphCount(long modelHandle) {
        return nativeFunc().GetVertexMorphCount(modelHandle);
    }

    @Override
    public int getUvMorphCount(long modelHandle) {
        return nativeFunc().GetUvMorphCount(modelHandle);
    }

    @Override
    public long getGpuMorphOffsetsSize(long modelHandle) {
        return nativeFunc().GetGpuMorphOffsetsSize(modelHandle);
    }

    @Override
    public long copyGpuMorphOffsetsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyGpuMorphOffsetsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public int copyGpuMorphWeightsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyGpuMorphWeightsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public long getGpuUvMorphOffsetsSize(long modelHandle) {
        return nativeFunc().GetGpuUvMorphOffsetsSize(modelHandle);
    }

    @Override
    public long copyGpuUvMorphOffsetsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyGpuUvMorphOffsetsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public int copyGpuUvMorphWeightsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyGpuUvMorphWeightsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public void initGpuSkinningData(long modelHandle) {
        nativeFunc().InitGpuSkinningData(modelHandle);
    }

    @Override
    public boolean gpuMorphsFitBudget(long modelHandle) {
        return nativeFunc().GpuMorphsFitBudget(modelHandle);
    }

    @Override
    public void initGpuMorphData(long modelHandle) {
        nativeFunc().InitGpuMorphData(modelHandle);
    }

    @Override
    public void initGpuUvMorphData(long modelHandle) {
        nativeFunc().InitGpuUvMorphData(modelHandle);
    }

    @Override
    public int getMorphCount(long modelHandle) {
        return (int) nativeFunc().GetMorphCount(modelHandle);
    }

    @Override
    public String getMorphName(long modelHandle, int morphIndex) {
        return nativeFunc().GetMorphName(modelHandle, morphIndex);
    }

    @Override
    public String getMaterialName(long modelHandle, int materialIndex) {
        return nativeFunc().GetMaterialName(modelHandle, materialIndex);
    }

    @Override
    public String getMaterialTexturePath(long modelHandle, int materialIndex) {
        return nativeFunc().GetMaterialTex(modelHandle, materialIndex);
    }

    @Override
    public boolean isMaterialVisible(long modelHandle, int materialIndex) {
        return nativeFunc().IsMaterialVisible(modelHandle, materialIndex);
    }

    @Override
    public int getMaterialMorphResultCount(long modelHandle) {
        return nativeFunc().GetMaterialMorphResultCount(modelHandle);
    }

    @Override
    public int copyMaterialMorphResultsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyMaterialMorphResultsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public int getSubMeshCount(long modelHandle) {
        return (int) nativeFunc().GetSubMeshCount(modelHandle);
    }

    @Override
    public int batchGetSubMeshData(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().BatchGetSubMeshData(modelHandle, targetBuffer);
    }

    @Override
    public void resetAllMorphs(long modelHandle) {
        nativeFunc().ResetAllMorphs(modelHandle);
    }

    @Override
    public void setMorphWeight(long modelHandle, int morphIndex, float weight) {
        nativeFunc().SetMorphWeight(modelHandle, morphIndex, weight);
    }

    @Override
    public void setModelMorphPreview(long modelHandle, String[] names, float[] weights) {
        nativeFunc().SetModelMorphPreview(modelHandle, names, weights);
    }

    @Override
    public void syncGpuMorphWeights(long modelHandle) {
        nativeFunc().SyncGpuMorphWeights(modelHandle);
    }

    @Override
    public int applyVpdMorph(long modelHandle, String filePath) {
        return nativeFunc().ApplyVpdMorph(modelHandle, filePath);
    }

    @Override
    public boolean setBoneOverride(long modelHandle, int boneIndex,
                                   float tx, float ty, float tz,
                                   float qx, float qy, float qz, float qw) {
        return nativeFunc().SetBoneOverride(modelHandle, boneIndex, tx, ty, tz, qx, qy, qz, qw);
    }

    @Override
    public boolean setBoneOverrideByName(long modelHandle, String boneName,
                                         float tx, float ty, float tz,
                                         float qx, float qy, float qz, float qw) {
        return nativeFunc().SetBoneOverrideByName(modelHandle, boneName, tx, ty, tz, qx, qy, qz, qw);
    }

    @Override
    public void clearBoneOverrides(long modelHandle) {
        nativeFunc().ClearBoneOverrides(modelHandle);
    }

    @Override
    public int setBoneOverrideBatch(long modelHandle, int[] boneIndices, float[] transforms) {
        return nativeFunc().SetBoneOverrideBatch(modelHandle, boneIndices, transforms);
    }

    @Override
    public void setExternalIkOverride(long modelHandle, String ikName, boolean enabled) {
        nativeFunc().SetExternalIkOverride(modelHandle, ikName, enabled);
    }

    @Override
    public void clearExternalIkOverrides(long modelHandle) {
        nativeFunc().ClearExternalIkOverrides(modelHandle);
    }

    @Override
    public void setHeadAngle(long modelHandle, float x, float y, float z, boolean worldSpace) {
        nativeFunc().SetHeadAngle(modelHandle, x, y, z, worldSpace);
    }

    @Override
    public void setModelPositionAndYaw(long modelHandle, float x, float y, float z, float yawRadians) {
        nativeFunc().SetModelPositionAndYaw(modelHandle, x, y, z, yawRadians);
    }

    @Override
    public void setModelOrientation(long modelHandle, float x, float y, float z, Quaternionfc rotation) {
        Matrix3f basis = rotation.get(new Matrix3f());
        nativeFunc().SetModelTransform(modelHandle,
                basis.m00(), basis.m01(), basis.m02(), 0f,
                basis.m10(), basis.m11(), basis.m12(), 0f,
                basis.m20(), basis.m21(), basis.m22(), 0f,
                x, y, z, 1f);
    }

    @Override
    public void setModelGlideTransform(long modelHandle, float x, float y, float z, Quaternionfc rotation) {
        nativeFunc().SetModelGlideTransform(modelHandle, x, y, z,
                rotation.x(), rotation.y(), rotation.z(), rotation.w());
    }

    @Override
    public void setAutoBlinkEnabled(long modelHandle, boolean enabled) {
        nativeFunc().SetAutoBlinkEnabled(modelHandle, enabled);
    }

    @Override
    public void setEyeTrackingEnabled(long modelHandle, boolean enabled) {
        nativeFunc().SetEyeTrackingEnabled(modelHandle, enabled);
    }

    @Override
    public void setEyeMaxAngle(long modelHandle, float maxAngle) {
        nativeFunc().SetEyeMaxAngle(modelHandle, maxAngle);
    }

    @Override
    public void setEyeAngle(long modelHandle, float eyeX, float eyeY) {
        nativeFunc().SetEyeAngle(modelHandle, eyeX, eyeY);
    }

    @Override
    public int getAntiClippingColliderCount(long modelHandle) {
        try {
            return nativeFunc().GetAntiClippingColliderCount(modelHandle);
        } catch (UnsatisfiedLinkError e) {
            return 0;
        }
    }

    @Override
    public int copyAntiClippingVertexMasksToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount) {
        try {
            return nativeFunc().CopyAntiClippingVertexMasksToBuffer(modelHandle, targetBuffer, vertexCount);
        } catch (UnsatisfiedLinkError e) {
            return 0;
        }
    }

    @Override
    public int copyGpuCollidersToBuffer(long modelHandle, ByteBuffer targetBuffer, int maxColliders) {
        try {
            return nativeFunc().CopyGpuCollidersToBuffer(modelHandle, targetBuffer, maxColliders);
        } catch (UnsatisfiedLinkError e) {
            return 0;
        }
    }

    @Override
    public int getClothMeshHeader(long modelHandle, ByteBuffer outHeader) {
        try {
            return nativeFunc().GetClothMeshHeader(modelHandle, outHeader);
        } catch (UnsatisfiedLinkError e) {
            return 0;
        }
    }

    @Override
    public int copyClothMeshBuffer(long modelHandle, int bufferKind, ByteBuffer outBuf) {
        try {
            return nativeFunc().CopyClothMeshBuffer(modelHandle, bufferKind, outBuf);
        } catch (UnsatisfiedLinkError e) {
            return 0;
        }
    }

    @Override
    public boolean copyClothTerrainFrameUniforms(long modelHandle, ByteBuffer outUniforms, boolean consumeReset) {
        try {
            return nativeFunc().CopyClothTerrainFrameUniforms(modelHandle, outUniforms, consumeReset);
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    @Override
    public int copyClothTerrainSdf(long modelHandle, ByteBuffer outSdf) {
        try {
            return nativeFunc().CopyClothTerrainSdf(modelHandle, outSdf);
        } catch (UnsatisfiedLinkError e) {
            return 0;
        }
    }

    @Override
    public int copyClothTerrainSdfBoxes(long modelHandle, ByteBuffer outBoxes, int maxBoxes) {
        try {
            return nativeFunc().CopyClothTerrainSdfBoxes(modelHandle, outBoxes, maxBoxes);
        } catch (UnsatisfiedLinkError e) {
            return 0;
        }
    }

    @Override
    public int copyGpuBodyCollidersToBuffer(long modelHandle, ByteBuffer targetBuffer, int maxColliders) {
        try {
            return nativeFunc().CopyGpuBodyCollidersToBuffer(modelHandle, targetBuffer, maxColliders);
        } catch (UnsatisfiedLinkError e) {
            return 0;
        }
    }
}
