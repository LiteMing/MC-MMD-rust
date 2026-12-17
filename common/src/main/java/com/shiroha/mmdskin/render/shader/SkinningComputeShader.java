package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.util.AssetsUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL46C;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

import static com.shiroha.mmdskin.render.shader.ShaderConstants.MAX_BONES;

/**
 * GPU 蒙皮 Compute Shader。
 */
public class SkinningComputeShader {
    private static final Logger logger = LogManager.getLogger();

    private static final int LOCAL_SIZE_X = 256;

    private int program = 0;
    private boolean initialized = false;

    private int vertexCountLocation = -1;
    private int morphCountLocation = -1;
    private int maxBonesLocation = -1;
    private int uvMorphCountLocation = -1;
    private int colliderCountLocation = -1;
    private int pinchCenterStrengthLoc = -1;
    private int pinchNormalHalfGapLoc = -1;
    private int pinchAxisFingerRadiusLoc = -1;
    private int pinchParamsLoc = -1;

    private static final int BINDING_ORIG_POSITIONS = 0;
    private static final int BINDING_ORIG_NORMALS = 1;
    private static final int BINDING_BONE_INDICES = 2;
    private static final int BINDING_BONE_WEIGHTS = 3;
    private static final int BINDING_BONE_MATRICES = 4;
    private static final int BINDING_MORPH_OFFSETS = 5;
    private static final int BINDING_MORPH_WEIGHTS = 6;
    private static final int BINDING_SKINNED_POSITIONS = 7;
    private static final int BINDING_SKINNED_NORMALS = 8;
    private static final int BINDING_ORIG_UVS = 9;
    private static final int BINDING_UV_MORPH_OFFSETS = 10;
    private static final int BINDING_UV_MORPH_WEIGHTS = 11;
    private static final int BINDING_SKINNED_UVS = 12;
    private static final int BINDING_COLLIDER_DATA = 13;
    private static final int BINDING_VERTEX_COLLIDER_MASKS = 14;
    private static final int USED_SSBO_BINDING_COUNT = 15;
    public static final int MAX_COLLIDERS = 80;

    private static final String COMPUTE_SHADER_SOURCE =
            AssetsUtil.getAssetsAsString("shader/compute_skinning.comp.glsl");

    public record DispatchParams(

            int origPosBuffer, int origNorBuffer,
            int boneIdxBuffer, int boneWgtBuffer, int origUvBuffer,

            int outSkinnedPosBuffer, int outSkinnedNorBuffer, int outSkinnedUvBuffer,

            int boneMatrixSSBO,

            int morphOffsetsSSBO, int morphWeightsSSBO, int morphCount,

            int uvMorphOffsetsSSBO, int uvMorphWeightsSSBO, int uvMorphCount,

            int colliderDataSSBO, int vertexColliderMasksSSBO,

            int vertexCount
    ) {

        public static DispatchParams withoutUvMorph(
                int origPosBuffer, int origNorBuffer,
                int boneIdxBuffer, int boneWgtBuffer,
                int outSkinnedPosBuffer, int outSkinnedNorBuffer,
                int boneMatrixSSBO,
                int morphOffsetsSSBO, int morphWeightsSSBO,
                int vertexCount, int morphCount) {
            return new DispatchParams(
                    origPosBuffer, origNorBuffer,
                    boneIdxBuffer, boneWgtBuffer, 0,
                    outSkinnedPosBuffer, outSkinnedNorBuffer, 0,
                    boneMatrixSSBO,
                    morphOffsetsSSBO, morphWeightsSSBO, morphCount,
                    0, 0, -1,
                    0, 0,
                    vertexCount);
        }
    }

    public boolean init() {
        if (initialized) return true;

        try {
            program = ShaderCompiler.compileComputeProgram(COMPUTE_SHADER_SOURCE, "蒙皮 Compute Shader");
            if (program == 0) return false;

            vertexCountLocation = GL43C.glGetUniformLocation(program, "VertexCount");
            morphCountLocation = GL43C.glGetUniformLocation(program, "MorphCount");
            maxBonesLocation = GL43C.glGetUniformLocation(program, "MaxBones");
            uvMorphCountLocation = GL43C.glGetUniformLocation(program, "UvMorphCount");
            colliderCountLocation = GL43C.glGetUniformLocation(program, "ColliderCount");
            pinchCenterStrengthLoc = GL43C.glGetUniformLocation(program, "PinchCenterStrength");
            pinchNormalHalfGapLoc = GL43C.glGetUniformLocation(program, "PinchNormalHalfGap");
            pinchAxisFingerRadiusLoc = GL43C.glGetUniformLocation(program, "PinchAxisFingerRadius");
            pinchParamsLoc = GL43C.glGetUniformLocation(program, "PinchParams");

            initialized = true;
            return true;

        } catch (Exception e) {
            logger.error("蒙皮 Compute Shader 初始化异常", e);
            return false;
        }
    }

    public static int[] createOutputBuffers(int vertexCount) {
        long bufferSize = (long) vertexCount * 3 * 4;

        int posBuffer = GL46C.glGenBuffers();
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, posBuffer);
        GL46C.glBufferData(GL46C.GL_COPY_WRITE_BUFFER, bufferSize, GL46C.GL_DYNAMIC_COPY);

        int norBuffer = GL46C.glGenBuffers();
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, norBuffer);
        GL46C.glBufferData(GL46C.GL_COPY_WRITE_BUFFER, bufferSize, GL46C.GL_DYNAMIC_COPY);

        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
        return new int[]{posBuffer, norBuffer};
    }

    public void dispatch(DispatchParams p) {
        dispatch(p, 0, null);
    }

    public void dispatch(DispatchParams p, int activeColliderCount) {
        dispatch(p, activeColliderCount, null);
    }

    public void dispatch(DispatchParams p, int activeColliderCount, float[] pinchUniforms) {
        if (!initialized || program == 0) return;

        int savedProgram = GL46C.glGetInteger(GL46C.GL_CURRENT_PROGRAM);
        var savedSSBO = new SSBOBindings(USED_SSBO_BINDING_COUNT);

        GL43C.glUseProgram(program);

        int effectiveColliders = (activeColliderCount > 0
                && p.colliderDataSSBO() != 0
                && p.vertexColliderMasksSSBO() != 0)
                ? Math.min(activeColliderCount, MAX_COLLIDERS)
                : 0;

        if (vertexCountLocation >= 0) GL43C.glUniform1i(vertexCountLocation, p.vertexCount());
        if (morphCountLocation >= 0) GL43C.glUniform1i(morphCountLocation, p.morphCount());
        if (maxBonesLocation >= 0) GL43C.glUniform1i(maxBonesLocation, MAX_BONES);
        if (uvMorphCountLocation >= 0) GL43C.glUniform1i(uvMorphCountLocation, p.uvMorphCount());
        if (colliderCountLocation >= 0) GL43C.glUniform1i(colliderCountLocation, effectiveColliders);
        // Unconditionally write all 4 pinch uniforms on every dispatch to prevent cross-model leakage.
        if (pinchUniforms != null && pinchUniforms.length >= 16) {
            if (pinchCenterStrengthLoc >= 0) GL43C.glUniform4f(pinchCenterStrengthLoc, pinchUniforms[0], pinchUniforms[1], pinchUniforms[2], pinchUniforms[3]);
            if (pinchNormalHalfGapLoc >= 0) GL43C.glUniform4f(pinchNormalHalfGapLoc, pinchUniforms[4], pinchUniforms[5], pinchUniforms[6], pinchUniforms[7]);
            if (pinchAxisFingerRadiusLoc >= 0) GL43C.glUniform4f(pinchAxisFingerRadiusLoc, pinchUniforms[8], pinchUniforms[9], pinchUniforms[10], pinchUniforms[11]);
            if (pinchParamsLoc >= 0) GL43C.glUniform4f(pinchParamsLoc, pinchUniforms[12], pinchUniforms[13], pinchUniforms[14], pinchUniforms[15]);
        } else {
            if (pinchCenterStrengthLoc >= 0) GL43C.glUniform4f(pinchCenterStrengthLoc, 0f, 0f, 0f, 0f);
            if (pinchNormalHalfGapLoc >= 0) GL43C.glUniform4f(pinchNormalHalfGapLoc, 0f, 0f, 1f, 0f);
            if (pinchAxisFingerRadiusLoc >= 0) GL43C.glUniform4f(pinchAxisFingerRadiusLoc, 1f, 0f, 0f, 0.1f);
            if (pinchParamsLoc >= 0) GL43C.glUniform4f(pinchParamsLoc, 0f, 0f, 0f, 0f);
        }

        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_ORIG_POSITIONS, p.origPosBuffer());
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_ORIG_NORMALS, p.origNorBuffer());
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_BONE_INDICES, p.boneIdxBuffer());
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_BONE_WEIGHTS, p.boneWgtBuffer());
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_BONE_MATRICES, p.boneMatrixSSBO());
        if (p.morphCount() > 0 && p.morphOffsetsSSBO() != 0) {
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_MORPH_OFFSETS, p.morphOffsetsSSBO());
        }
        if (p.morphCount() > 0 && p.morphWeightsSSBO() != 0) {
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_MORPH_WEIGHTS, p.morphWeightsSSBO());
        }
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_SKINNED_POSITIONS, p.outSkinnedPosBuffer());
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_SKINNED_NORMALS, p.outSkinnedNorBuffer());

        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_ORIG_UVS, p.origUvBuffer());
        if (p.uvMorphCount() > 0 && p.uvMorphOffsetsSSBO() != 0) {
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_UV_MORPH_OFFSETS, p.uvMorphOffsetsSSBO());
        }
        if (p.uvMorphCount() > 0 && p.uvMorphWeightsSSBO() != 0) {
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_UV_MORPH_WEIGHTS, p.uvMorphWeightsSSBO());
        }
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_SKINNED_UVS, p.outSkinnedUvBuffer());
        if (effectiveColliders > 0) {
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_COLLIDER_DATA, p.colliderDataSSBO());
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, BINDING_VERTEX_COLLIDER_MASKS, p.vertexColliderMasksSSBO());
        }

        int groupCount = (p.vertexCount() + LOCAL_SIZE_X - 1) / LOCAL_SIZE_X;
        GL43C.glDispatchCompute(groupCount, 1, 1);

        GL43C.glMemoryBarrier(GL43C.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT | GL43C.GL_SHADER_STORAGE_BARRIER_BIT);

        savedSSBO.restore();
        GL43C.glUseProgram(savedProgram);
    }

    public void uploadBoneMatrices(int boneMatrixSSBO, FloatBuffer matrices, int boneCount) {
        if (!initialized || boneMatrixSSBO == 0) return;

        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, boneMatrixSSBO);
        int actualBones = Math.min(boneCount, ShaderConstants.MAX_BONES);
        int savedLimit = matrices.limit();
        matrices.limit(actualBones * 16);
        matrices.position(0);
        GL46C.glBufferSubData(GL46C.GL_COPY_WRITE_BUFFER, 0, matrices);
        matrices.limit(savedLimit);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
    }

    public void uploadMorphOffsets(int morphOffsetsSSBO, ByteBuffer data) {
        if (!initialized || morphOffsetsSSBO == 0) return;

        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, morphOffsetsSSBO);
        GL46C.glBufferData(GL46C.GL_COPY_WRITE_BUFFER, data, GL46C.GL_STATIC_DRAW);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
    }

    public void updateMorphWeights(int morphWeightsSSBO, FloatBuffer weights) {
        if (!initialized || morphWeightsSSBO == 0) return;

        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, morphWeightsSSBO);
        weights.position(0);
        GL46C.glBufferSubData(GL46C.GL_COPY_WRITE_BUFFER, 0, weights);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
    }

    public static int[] createMorphBuffers(int morphCount) {
        int offsetsSSBO = GL46C.glGenBuffers();
        int weightsSSBO = GL46C.glGenBuffers();
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, weightsSSBO);
        GL46C.glBufferData(GL46C.GL_COPY_WRITE_BUFFER, (long) morphCount * 4, GL46C.GL_DYNAMIC_DRAW);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
        return new int[]{offsetsSSBO, weightsSSBO};
    }

    public static int[] createUvMorphBuffers(int uvMorphCount) {
        int offsetsSSBO = GL46C.glGenBuffers();
        int weightsSSBO = GL46C.glGenBuffers();
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, weightsSSBO);
        GL46C.glBufferData(GL46C.GL_COPY_WRITE_BUFFER, (long) uvMorphCount * 4, GL46C.GL_DYNAMIC_DRAW);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
        return new int[]{offsetsSSBO, weightsSSBO};
    }

    public static int createSkinnedUvBuffer(int vertexCount) {
        int buffer = GL46C.glGenBuffers();
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, buffer);
        GL46C.glBufferData(GL46C.GL_COPY_WRITE_BUFFER, (long) vertexCount * 2 * 4, GL46C.GL_DYNAMIC_COPY);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
        return buffer;
    }

    public void uploadUvMorphOffsets(int uvMorphOffsetsSSBO, java.nio.ByteBuffer data) {
        if (!initialized || uvMorphOffsetsSSBO == 0) return;
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, uvMorphOffsetsSSBO);
        GL46C.glBufferData(GL46C.GL_COPY_WRITE_BUFFER, data, GL46C.GL_STATIC_DRAW);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
    }

    public void updateUvMorphWeights(int uvMorphWeightsSSBO, FloatBuffer weights) {
        if (!initialized || uvMorphWeightsSSBO == 0) return;
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, uvMorphWeightsSSBO);
        weights.position(0);
        GL46C.glBufferSubData(GL46C.GL_COPY_WRITE_BUFFER, 0, weights);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
    }

    public boolean isInitialized() {
        return initialized;
    }

    public static int createColliderDataBuffer() {
        int ssbo = GL46C.glGenBuffers();
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, ssbo);
        GL46C.glBufferData(GL46C.GL_COPY_WRITE_BUFFER, (long) MAX_COLLIDERS * 32, GL46C.GL_DYNAMIC_DRAW);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
        return ssbo;
    }

    public static int createVertexColliderMaskBuffer(ByteBuffer maskData) {
        int ssbo = GL46C.glGenBuffers();
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, ssbo);
        GL46C.glBufferData(GL46C.GL_COPY_WRITE_BUFFER, maskData, GL46C.GL_STATIC_DRAW);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
        return ssbo;
    }

    public void uploadColliderData(int colliderDataSSBO, ByteBuffer data, int colliderCount) {
        if (!initialized || colliderDataSSBO == 0 || colliderCount <= 0) return;
        int actual = Math.min(colliderCount, MAX_COLLIDERS);
        int savedLimit = data.limit();
        data.position(0);
        data.limit(actual * 32);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, colliderDataSSBO);
        GL46C.glBufferSubData(GL46C.GL_COPY_WRITE_BUFFER, 0, data);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
        data.limit(savedLimit);
    }

    public static int createBoneMatrixBuffer() {
        int ssbo = GL46C.glGenBuffers();
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, ssbo);
        GL46C.glBufferData(GL46C.GL_COPY_WRITE_BUFFER, (long) ShaderConstants.MAX_BONES * 64, GL46C.GL_DYNAMIC_DRAW);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
        return ssbo;
    }

    public void cleanup() {
        if (program > 0) {
            GL43C.glDeleteProgram(program);
            program = 0;
        }
        initialized = false;
    }
}
