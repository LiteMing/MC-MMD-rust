/* 文件职责：声明 Java 调用 Rust 引擎的 JNI 边界。 */
package com.shiroha.mmdskin;

import java.nio.ByteBuffer;

public class NativeFunc {
    private static volatile NativeFunc inst;
    private static final Object lock = new Object();

    public static boolean isAndroid() { return NativeLibraryLoader.isAndroid(); }

    public static NativeFunc GetInst() {
        if (inst == null) {
            synchronized (lock) {
                if (inst == null) {
                    NativeFunc newInst = new NativeFunc();
                    NativeLibraryLoader.loadAndVerify(newInst);
                    inst = newInst;
                }
            }
        }
        return inst;
    }

    public native String GetVersion();

    public native byte ReadByte(long data, long pos);

    public native void CopyDataToByteBuffer(ByteBuffer buffer, long data, long pos);

    public native long LoadModelPMX(String filename, String dir, long layerCount);

    public native long LoadModelPMD(String filename, String dir, long layerCount);

    public native long LoadModelVRM(String filename, String dir, long layerCount);

    public native boolean IsVrmModel(long model);

    public native void DeleteModel(long model);

    public native void UpdateModel(long model, float deltaTime);

    public native long GetVertexCount(long model);

    public native long GetPoss(long model);

    public native long GetNormals(long model);

    public native long GetUVs(long model);

    public native int CopyOriginalUvsToBuffer(long model, ByteBuffer buffer);

    public native long GetSphereUVs(long model);

    public native boolean GetPmxRenderMaterial(long model, int index, float[] values);

    public native int GetFootIkPositions(long model, float[] positions);
    public native boolean GetRenderBounds(long model, int gpuBones, int gpuMorphs, float[] bounds);

    public native void SetFootTerrain(long model, float[] offsets);
    public native void SetWorldClothTerrain(long model, float[] boxes, int count, double x, double y, double z,
                                           int originX, int originY, int originZ, float scale,
                                           float qx, float qy, float qz, float qw);

    public native boolean StartPlayerRagdoll(long model, float yaw, float scale, float vx, float vy, float vz, float[] boxes, int count);

    public native void StopPlayerRagdoll(long model);

    public native long GetIndexElementSize(long model);

    public native long GetIndexCount(long model);

    public native long GetIndices(long model);

    public native int CopyFirstPersonIndices(long model, java.nio.ByteBuffer buffer);

    public native long GetMaterialCount(long model);

    public native String GetMaterialTex(long model, long pos);

    public native String GetMaterialSpTex(long model, long pos);

    public native String GetMaterialToonTex(long model, long pos);

    public native int GetMaterialSharedToon(long model, long pos);

    public native long GetMaterialAmbient(long model, long pos);

    public native long GetMaterialDiffuse(long model, long pos);

    public native long GetMaterialSpecular(long model, long pos);

    public native float GetMaterialSpecularPower(long model, long pos);

    public native float GetMaterialAlpha(long model, long pos);

    public native long GetMaterialTextureMulFactor(long model, long pos);

    public native long GetMaterialTextureAddFactor(long model, long pos);

    public native int GetMaterialSpTextureMode(long model, long pos);

    public native long GetMaterialSpTextureMulFactor(long model, long pos);

    public native long GetMaterialSpTextureAddFactor(long model, long pos);

    public native long GetMaterialToonTextureMulFactor(long model, long pos);

    public native long GetMaterialToonTextureAddFactor(long model, long pos);

    public native boolean GetMaterialBothFace(long model, long pos);

    public native long GetSubMeshCount(long model);

    public native int GetSubMeshMaterialID(long model, long pos);

    public native int GetSubMeshBeginIndex(long model, long pos);

    public native int GetSubMeshVertexCount(long model, long pos);

    public native void ChangeModelAnim(long model, long anim, long layer);

    public native void TransitionLayerTo(long model, long layer, long anim, float transitionTime);

    public native void SetLayerLoop(long model, long layer, boolean loop);
    public native boolean HasAnimationTransition(long model);

    public native void SetLayerWeight(long model, long layer, float weight);

    public native void SetLayerSpeed(long model, long layer, float speed);

    public native float GetLayerFrame(long model, long layer);

    public native boolean IsLayerAnimationFinished(long model, long layer);

    public native boolean SetLayerBoneMask(long model, long layer, String rootBoneName);

    public native boolean SetLayerBoneExclude(long model, long layer, String rootBoneName);

    public native void SeekLayer(long model, long layer, float frame);

    public native float GetLocomotionPhase(long model);

    public native void SetLocomotion(long model, float phase, float speed);

    public native void ResetModelPhysics(long model);

    public native long CreateMat();

    public native void DeleteMat(long mat);

    public native boolean CopyMatToBuffer(long mat, java.nio.ByteBuffer buffer);

    public native void GetRightHandMat(long model, long mat);

    public native void GetLeftHandMat(long model, long mat);

    public native long LoadTexture(String filename);
    public native byte[] EncodeRelayTexture(String filename, int maxDimension);

    public native void DeleteTexture(long tex);

    public native int GetTextureX(long tex);

    public native int GetTextureY(long tex);

    public native long GetTextureData(long tex);

    public native boolean TextureHasAlpha(long tex);

    public native long LoadAnimation(long model, String filename);

    public native void DeleteAnimation(long anim);

    public native boolean PreloadFbxFile(String path);

    public native String ListFbxStacks(String path);

    public native void ClearFbxCache();

    public native boolean HasCameraData(long anim);

    public native float GetAnimMaxFrame(long anim);

    public native boolean SampleSleepBones(long model, long anim, String[] names, float[] positions);

    public native void GetCameraTransform(long anim, float frame, ByteBuffer buffer);

    public native boolean HasBoneData(long anim);

    public native boolean HasMorphData(long anim);

    public native void MergeAnimation(long target, long source);
    public native void OverlayStageMorphs(long target, long source);

    public native void SetHeadAngle(long model, float x, float y, float z, boolean flag);

    public native void SetModelTransform(long model,
        float m00, float m01, float m02, float m03,
        float m10, float m11, float m12, float m13,
        float m20, float m21, float m22, float m23,
        float m30, float m31, float m32, float m33);

    public native void SetModelPositionAndYaw(long model, float posX, float posY, float posZ, float yaw);

    public native void SetModelGlideTransform(long model, float x, float y, float z,
                                             float qx, float qy, float qz, float qw);


    public native void SetEyeAngle(long model, float eyeX, float eyeY);

    public native void SetEyeMaxAngle(long model, float maxAngle);

    public native void SetEyeTrackingEnabled(long model, boolean enabled);

    public native boolean IsEyeTrackingEnabled(long model);

    public native void SetAutoBlinkEnabled(long model, boolean enabled);

    public native boolean IsAutoBlinkEnabled(long model);

    public native void SetBlinkParams(long model, float interval, float duration);

    public native boolean InitPhysics(long model);
    public native void SetGarmentRoots(long model, String sleeves);
    public native void SetSkirtRoots(long model, String roots);
    public native void SetMeshClothExcludedRoots(long model, String roots);

    public native void ApplyModelPhysicsSidecar(long model, int[] exclusions, float damping, float inertia);

    public native void ResetPhysics(long model);

    public native void SetBodyPhysicsSuspended(long model, boolean suspended);

    public native void SetPhysicsEnabled(long model, boolean enabled);

    public native boolean IsPhysicsEnabled(long model);

    public native boolean HasPhysics(long model);

    public native String GetPhysicsDebugInfo(long model);

    public native boolean IsMaterialVisible(long model, int index);

    public native void SetMaterialVisible(long model, int index, boolean visible);

    public native int SetMaterialVisibleByName(long model, String name, boolean visible);

    public native void SetAllMaterialsVisible(long model, boolean visible);

    public native String GetMaterialName(long model, int index);

    public native String GetMaterialNames(long model);

    public native int GetBoneCount(long model);

    public native long GetSkinningMatrices(long model);

    public native int CopySkinningMatricesToBuffer(long model, java.nio.ByteBuffer buffer);

    public native long GetBoneIndices(long model);

    public native int CopyBoneIndicesToBuffer(long model, java.nio.ByteBuffer buffer, int vertexCount);

    public native long GetBoneWeights(long model);

    public native int CopyBoneWeightsToBuffer(long model, java.nio.ByteBuffer buffer, int vertexCount);

    public native int CopySdefData(long model, java.nio.ByteBuffer buffer);

    public native long GetOriginalPositions(long model);

    public native int CopyOriginalPositionsToBuffer(long model, java.nio.ByteBuffer buffer, int vertexCount);

    public native long GetOriginalNormals(long model);

    public native int CopyOriginalNormalsToBuffer(long model, java.nio.ByteBuffer buffer, int vertexCount);

    public native String GetGpuSkinningDebugInfo(long model);

    public native void UpdateAnimationOnly(long model, float deltaTime);
    public native void BatchUpdateAnimationOnly(long[] models, float[] deltaTimes, float[] physicsFpsCaps, int count);
    public native void BatchUpdateModels(long[] models, float[] deltaTimes, float[] physicsFpsCaps, byte[] cpuSkinningFlags, int count);
    public native void BeginBatchUpdateModels(long[] models, float[] deltaTimes, float[] physicsFpsCaps, byte[] cpuSkinningFlags, int count);
    public native void AwaitBatchUpdates();

    public native void InitGpuSkinningData(long model);

    public native boolean GpuMorphsFitBudget(long model);
    public native void InitGpuMorphData(long model);

    public native int GetVertexMorphCount(long model);

    public native long GetGpuMorphOffsets(long model);

    public native long GetGpuMorphOffsetsSize(long model);

    public native long GetGpuMorphWeights(long model);

    public native void SyncGpuMorphWeights(long model);

    public native long CopyGpuMorphOffsetsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native int CopyGpuMorphWeightsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native boolean IsGpuMorphInitialized(long model);

    public native int ApplyVpdMorph(long model, String filename);

    public native boolean SetBoneOverride(long model, int boneIndex,
        float tx, float ty, float tz,
        float qx, float qy, float qz, float qw);

    public native boolean SetBoneOverrideByName(long model, String boneName,
        float tx, float ty, float tz,
        float qx, float qy, float qz, float qw);

    public native void ClearBoneOverrides(long model);

    public native int SetBoneOverrideBatch(long model, int[] boneIndices, float[] transforms);

    public native void SetExternalIkOverride(long model, String ikName, boolean enabled);

    public native void ClearExternalIkOverrides(long model);

    public native void ResetAllMorphs(long model);

    public native boolean SetMorphWeightByName(long model, String morphName, float weight);

    public native long GetMorphCount(long model);

    public native String GetMorphName(long model, int index);
    public native int[] GetMorphInputDependencies(long model, int index);

    public native float GetMorphWeight(long model, int index);

    public native int[] GetMorphTriangleMask(long model, int morph);
    public native float[] GetPosedMorphCenters(long model);
    /** Per geometric key: index, evaluated weight, posed model-space tangent XYZ, footprint size. */
    public native float[] GetTriangleMorphDragCandidates(long model, int firstIndex, int material,
                                                          float baryA, float baryB, float baryC);

    public native int[] GetTriangleMorphs(long model, int firstIndex, int material);
    public native int GetTriangleContactBone(long model, int firstIndex, float baryA, float baryB, float baryC);
    public native boolean GetBoneTransformByIndex(long model, int index, float[] matrix);

    public native void SetModelMorphOverride(long model, int index, float weight);
    public native float GetModelMorphOverride(long model, int index);
    public native void SetModelMorphPreview(long model, String[] names, float[] weights);
    public native void SetModelMorphDragPreview(long model, int index, float weight);
    public native boolean GetBodyPullRotation(long model, float[] rotation);
    public native void AddBodyArmTarget(long model, String upper, String elbow, String wrist,
                                        float x, float y, float z, float weight);
    public native void ClearBodyArmTargets(long model);
    public native void SetBodyInteractionGrab(long model, int slot, int bone, float dx, float dy, float dz,
                                              float hitModelX, float hitModelY, float hitModelZ,
                                              float hitLocalX, float hitLocalY, float hitLocalZ,
                                              float clothRadius);
    public native void ClearBodyInteractionGrab(long model, int slot, boolean smooth);
    public native float BeginBodyPinch(long model, int bone,
                                       float cx, float cy, float cz,
                                       float nx, float ny, float nz,
                                       float ax, float ay, float az,
                                       float maxSpanModel, float minFlatSpanModel);
    public native void UpdateBodyPinch(long model, float squeeze, float twistRad, float maxSpanModel);
    public native void EndBodyPinch(long model, boolean smooth);
    public native boolean GetBodyPinchUniforms(long model, float[] output);
    public native void SetBodySleepPhase(long model, float frame, float armWeight);

    public native void SetMorphWeight(long model, int index, float weight);

    public native void InitGpuUvMorphData(long model);

    public native int GetUvMorphCount(long model);

    public native long GetGpuUvMorphOffsetsSize(long model);

    public native long CopyGpuUvMorphOffsetsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native int CopyGpuUvMorphWeightsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native int GetMaterialMorphResultCount(long model);

    public native int CopyMaterialMorphResultsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native int BatchGetSubMeshData(long model, java.nio.ByteBuffer buffer);

    public native void SetPhysicsConfig(
        boolean enabled,
        float gravityY,
        float physicsFps,
        boolean followFrameRate,
        int maxSubstepCount,
        float inertiaStrength,
        float maxLinearVelocity,
        float maxAngularVelocity,
        boolean jointsEnabled,
        boolean debugLog
    );

    public native void SetBreastAndAntiClippingConfig(
        boolean breastPhysicsEnabled,
        int breastPhysicsMode,
        float breastPhysicsStrength,
        float breastPhysicsStiffness,
        float breastPhysicsDamping,
        boolean antiClippingEnabled
    );

    public native int GetAntiClippingColliderCount(long model);

    public native int CopyAntiClippingVertexMasksToBuffer(long model, java.nio.ByteBuffer buffer, int vertexCount);

    public native int CopyGpuCollidersToBuffer(long model, java.nio.ByteBuffer buffer, int maxColliders);

    // GPU 网格级 XPBD 布料解算与 3D 方块 SDF
    public native int GetClothMeshHeader(long model, java.nio.ByteBuffer outHeader);

    public native int CopyClothMeshBuffer(long model, int bufferKind, java.nio.ByteBuffer outBuf);

    public native boolean CopyClothTerrainFrameUniforms(long model, java.nio.ByteBuffer outUniforms, boolean consumeReset);

    public native int CopyClothTerrainSdf(long model, java.nio.ByteBuffer outSdf);

    public native int CopyClothTerrainSdfBoxes(long model, java.nio.ByteBuffer outBoxes, int maxBoxes);

    public native int CopyGpuBodyCollidersToBuffer(long model, java.nio.ByteBuffer buffer, int maxColliders);

    public native void SetFirstPersonMode(long model, boolean enabled);

    public native boolean IsFirstPersonMode(long model);

    public native float GetHeadBonePositionY(long model);

    public native void GetEyeBonePosition(long model, float[] out);
    public native void GetUnconstrainedEyeBonePosition(long model, float[] out);
    public native boolean ConstrainFirstPersonEye(long model, boolean constrained, float x, float y, float z,
                                                  boolean cpuSkinning);

    public native String GetBoneNames(long model);

    public native int RaycastModelSurface(long model, float[] ray, boolean hideHead, float[] output);

    public native int RaycastRenderedModelSurface(long model, float[] ray, boolean hideHead, float[] output,
                                                  ByteBuffer positions);

    public native int RaycastModelGrab(long model, float[] ray, boolean hideHead, float[] output);
    public native void SetModelTouch(long model, int bone, float[] contact, float[] probe, float radius);
    public native void SetExternalCapsule(long model, long owner, float ax, float ay, float az,
                                          float bx, float by, float bz, float radius);
    public native String GetBoneName(long model, int bone);
    public native void SetModelArrangements(long model, String[] bones, float[] values, int[] flags);
    public native void SetModelArrangementPreview(long model, int bone, float x, float y, float z, int flags,
                                                  float patchRadius, float sphereRadius, float hitX, float hitY, float hitZ);
    public native boolean ReleaseModelArrangement(long model, float[] releasedAnchor);
    public native boolean GetModelArrangementAnchor(long model, String bone, float[] anchor);
    public native boolean GetClothTouchProbe(long model, float[] output);

    public native boolean GetBoneTransform(long model, String boneName, float[] matrix);
    public native boolean GetBoneRestPosition(long model, String boneName, float[] position);
    public native boolean GetItemGripTransform(long model, boolean left, float[] matrix);

    public native int CopyBonePositionsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native int CopyRealtimeUVsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native long GetModelMemoryUsage(long model);

    public native void SetVRTrackingData(long model, float[] trackingData);

    public native void ApplyVRTrackingInput(long model, float[] trackingData);

    public native void SetVREnabled(long model, boolean enabled);

    public native void SetVRIKParams(long model, float armIKStrength);

    public native void SetVRHandMode(long model, int mode);
}
