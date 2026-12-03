package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.util.AssetsUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/**
 * GPU 网格级 XPBD 布料解算 Compute Shader 管线（精确解析方块盒并集 SDF + 水密 64^3 3D SDF）。
 */
public class ClothComputeShader {
    private static final Logger logger = LogManager.getLogger();

    private static final int LOCAL_SIZE_X = 128;
    private static final int USED_SSBO_BINDINGS = 15;
    private static final int SOLVE_ITERATIONS_PER_SUBSTEP = 16; // 偶数次保证输出回到 posA
    private static final int TELEMETRY_UINT_COUNT = 16;
    private static final int TELEMETRY_BYTES = TELEMETRY_UINT_COUNT * Integer.BYTES;
    private static final long TELEMETRY_READBACK_INTERVAL_MS = 500L;
    private static final long TELEMETRY_LOG_INTERVAL_MS = 2000L;

    private record TelemetryFrame(int boxes, int substeps, long timestampMs, boolean log) {}

    /** 布料解算定量遥测快照（供 Debug HUD 与日志诊断读取）。 */
    public record TelemetrySnapshot(
            String status,
            int particleCount,
            int sdfBoxCount,
            int substeps,
            int solveIters,
            float dispatchMs,
            int contactParticles,
            int deformedParticles,
            int penetratingVerts,
            int cornerClipEdges,
            float maxVertPenMm,
            float maxEdgePenMm,
            float maxStretchPct,
            float maxDispCm,
            long timestampMs
    ) {
        public boolean isActive() {
            return "ACTIVE".equals(status);
        }
    }

    private static volatile TelemetrySnapshot latestTelemetry = new TelemetrySnapshot(
            "IDLE", 0, 0, 0, SOLVE_ITERATIONS_PER_SUBSTEP, 0.0f,
            0, 0, 0, 0, 0.0f, 0.0f, 0.0f, 0.0f, 0L);

    public static TelemetrySnapshot latestTelemetry() {
        return latestTelemetry;
    }

    public static void publishStatus(String status) {
        latestTelemetry = new TelemetrySnapshot(
                status, 0, 0, 0, SOLVE_ITERATIONS_PER_SUBSTEP, 0.0f,
                0, 0, 0, 0, 0.0f, 0.0f, 0.0f, 0.0f, System.currentTimeMillis());
    }
    public static final int SDF_DIM = 64;
    public static final int MAX_GPU_SDF_BOXES = 64;
    private static final int SDF_BOX_BYTES = 3 * 4 * Float.BYTES; // center, half extents, local-to-world quaternion
    private static final int SDF_BOXES_BUFFER_BYTES = MAX_GPU_SDF_BOXES * SDF_BOX_BYTES;
    private static final int SDF_VOXEL_COUNT = SDF_DIM * SDF_DIM * SDF_DIM;
    private static final int SDF_BYTE_SIZE = SDF_VOXEL_COUNT * Float.BYTES;
    private static final int FRAME_UNIFORM_BYTES = 176;
    private static final int HEADER_BYTES = 16;

    private static final String TERRAIN_SOURCE = AssetsUtil.getAssetsAsString("shader/cloth_terrain.glsl");

    private static String terrainShader(String file) {
        return AssetsUtil.getAssetsAsString("shader/" + file)
                .replace("#include \"cloth_terrain.glsl\"", TERRAIN_SOURCE);
    }

    private static final String PREDICT_SOURCE =
            terrainShader("cloth_predict.comp.glsl");
    private static final String SOLVE_SOURCE =
            terrainShader("cloth_solve.comp.glsl");
    private static final String WRITEBACK_SOURCE =
            AssetsUtil.getAssetsAsString("shader/cloth_writeback.comp.glsl");

    private int predictProgram = 0;
    private int solveProgram = 0;
    private int supportProgram = 0;
    private int writebackProgram = 0;
    private int telemetryProgram = 0;
    private boolean initialized = false;

    // cloth_predict uniforms
    private int pParticleCountLoc = -1;
    private int pColliderCountLoc = -1;
    private int pSdfBoxCountLoc = -1;
    private int pSubstepLoc = -1;
    private int pSubstepCountLoc = -1;
    private int pSubstepDtLoc = -1;
    private int pResetLoc = -1;
    private int pHasSdfLoc = -1;
    private int pHasOverflowBoxesLoc = -1;
    private int pPmxPerMeterLoc = -1;
    private int pModelGravityLoc = -1;
    private int pWorldToModelQuatLoc = -1;
    private int pModelToSdfUvwLoc = -1;
    private int pPrevToCurrModelLoc = -1;
    private int pStepRotationLoc = -1;
    private int pContactStepRotationLoc = -1;
    private int pHistoryScaleLoc = -1;
    private int pSeparationPlaneLoc;
    private static final int MAX_SUBSTEPS = 9;
    // One XYZ workgroup count per substep. Prediction activates X on GPU.
    private static final int[] EMPTY_SOLVE_COMMANDS = new int[3 * MAX_SUBSTEPS];
    static {
        for (int i = 0; i < MAX_SUBSTEPS; i++) {
            EMPTY_SOLVE_COMMANDS[i * 3 + 1] = EMPTY_SOLVE_COMMANDS[i * 3 + 2] = 1;
        }
    }

    // cloth_solve uniforms
    private int sParticleCountLoc = -1;
    private int sColliderCountLoc = -1;
    private int sSdfBoxCountLoc = -1;
    private int sSubstepDtLoc = -1;
    private int sRelaxStretchLoc = -1;
    private int sFinishLayersLoc = -1;
    private int sSeparationPlaneLoc;
    private int sHasSdfLoc = -1;
    private int sHasOverflowBoxesLoc = -1;
    private int sPmxPerMeterLoc = -1;
    private int pTouchSphereLoc;
    private int pTouchAnchorLoc;
    private int sTouchSphereLoc;
    private int sTouchAnchorLoc;
    private int sTouchDirectionLoc;
    private final float[] touchProbe = new float[12];
    private int sWorldToModelQuatLoc = -1;
    private int sModelToSdfUvwLoc = -1;

    // cloth_writeback uniforms
    private int wClothVertexCountLoc = -1;

    // final-state telemetry uniforms
    private int tParticleCountLoc = -1;
    private int tDescribeEdgeLoc = -1;
    private int tSdfBoxCountLoc = -1;
    private int tHasSdfLoc = -1;
    private int tHasOverflowBoxesLoc = -1;
    private int tPmxPerMeterLoc = -1;
    private int tWorldToModelQuatLoc = -1;
    private int tModelToSdfUvwLoc = -1;

    /** 每个 GPU 模型实例独立的布料网格与 3D SDF 显存状态。 */
    public static final class ModelState {
        boolean queried = false;
        boolean hasCloth = false;
        boolean hasSteppedOnce = false;
        boolean forceNextReset = true;
        int particleCount = 0;
        int clothVertexCount = 0;
        int constraintEntryCount = 0;
        int vertTriCount = 0;

        // 静态拓扑 SSBO
        int particleRepVertexSsbo = 0;
        int particleParamsSsbo = 0;
        int parentLinksSsbo = 0;
        int constraintOffsetsSsbo = 0;
        int constraintEntriesSsbo = 0;
        int clothVertInfoSsbo = 0;
        int vertTriOffsetsSsbo = 0;
        int vertTriParticlesSsbo = 0;
        int particleRepClothSlotSsbo = 0;
        int upperVertexSsbo = 0;

        // 动态模拟 ping-pong SSBO
        int posASsbo = 0;
        int supportSsbo = 0;
        int solveCommands = 0;
        final org.joml.Vector4f separationPlane = new org.joml.Vector4f();
        final ClothContactRegion contactRegion = new ClothContactRegion();
        int posBSsbo = 0;
        int stepMotionSsbo = 0;
        int targetPosSsbo = 0;
        int prevTargetPosSsbo = 0;
        int contactGuideSsbo = 0;

        // 64^3 3D 方块 SDF 纹理 + 精确 3D 合并方块盒 SSBO
        int terrainSdfTexture = 0;
        int terrainSdfBoxesSsbo = 0;
        int telemetrySsbo = 0;
        int uploadedSdfRevision = -1;
        int uploadedVolumeRevision = 0;
        int uploadedSdfBoxCount = 0;

        // 复用原生缓冲
        ByteBuffer frameUniformsBuf;
        FloatBuffer modelToSdfView;
        FloatBuffer prevToCurrView;
        final Matrix4f relativeFrame = new Matrix4f();
        final Quaternionf relativeRotation = new Quaternionf();
        final Quaternionf stepRotation = new Quaternionf();
        float lastSubstepDt;
        ByteBuffer sdfUploadBuf;
        ByteBuffer sdfBoxesUploadBuf;
        ByteBuffer telemetryZeroBuf;
        ByteBuffer telemetryReadBuf;

        long lastStepNanos = 0L;
        long lastTelemetrySubmitMs = 0L;
        long telemetryFence;
        int telemetryStartQuery;
        int telemetryEndQuery;
        TelemetryFrame telemetryFrame;
        private final ClothFrameBudget frameBudget = new ClothFrameBudget();
        private long previousFrameNanos;
        private int budgetStartQuery;
        private int budgetEndQuery;
        private boolean budgetPending;
        private boolean budgetSampleValid;
        private boolean budgetWasFast;
        private double frameX, frameY, frameZ;
        private double budgetX, budgetY, budgetZ;

        public boolean prepareFrame(double x, double y, double z, boolean terrainChanged) {
            long now = System.nanoTime();
            long frameTime = previousFrameNanos == 0L ? 0L : now - previousFrameNanos;
            previousFrameNanos = now;
            long meshTime = readBudgetSample();
            frameX = x;
            frameY = y;
            frameZ = z;
            boolean useMesh = frameBudget.useMesh(now, frameTime, meshTime, x, y, z,
                    budgetX, budgetY, budgetZ, terrainChanged);
            if (budgetWasFast == useMesh) {
                budgetWasFast = !useMesh;
                markReset();
                if (ConfigManager.isPhysicsDebugLog()) {
                    logger.info("Automatic cloth mode: {} (frame {} ms, mesh {} ms)",
                            useMesh ? "MESH_CLOTH" : "FAST", frameTime * 1e-6, meshTime * 1e-6);
                }
            }
            if (!useMesh && !"AUTO_FAST".equals(latestTelemetry.status())) publishStatus("AUTO_FAST");
            return useMesh;
        }

        public void suspendFrame() {
            previousFrameNanos = 0L;
            budgetSampleValid = false;
            markReset();
        }

        private long readBudgetSample() {
            if (!budgetPending || GL46C.glGetQueryObjecti(budgetEndQuery, GL46C.GL_QUERY_RESULT_AVAILABLE) == 0) return 0L;
            budgetPending = false;
            if (!budgetSampleValid) return 0L;
            long begin = GL46C.glGetQueryObjectui64(budgetStartQuery, GL46C.GL_QUERY_RESULT);
            long end = GL46C.glGetQueryObjectui64(budgetEndQuery, GL46C.GL_QUERY_RESULT);
            return end - begin;
        }

        private boolean startBudgetSample() {
            if (budgetPending) return false;
            if (budgetStartQuery == 0) {
                budgetStartQuery = GL46C.glGenQueries();
                budgetEndQuery = GL46C.glGenQueries();
            }
            GL46C.glQueryCounter(budgetStartQuery, GL46C.GL_TIMESTAMP);
            return true;
        }

        private void endBudgetSample() {
            GL46C.glQueryCounter(budgetEndQuery, GL46C.GL_TIMESTAMP);
            budgetX = frameX;
            budgetY = frameY;
            budgetZ = frameZ;
            budgetPending = true;
            budgetSampleValid = true;
        }
        long lastTelemetryLogMs = 0L;
        long vramBytes = 0L;

        public void markReset() {
            forceNextReset = true;
            lastStepNanos = 0L;
        }

        public long getVramBytes() {
            return vramBytes;
        }

        public void dispose() {
            deleteBuffer(particleRepVertexSsbo);
            deleteBuffer(particleParamsSsbo);
            deleteBuffer(parentLinksSsbo);
            deleteBuffer(constraintOffsetsSsbo);
            deleteBuffer(constraintEntriesSsbo);
            deleteBuffer(clothVertInfoSsbo);
            deleteBuffer(vertTriOffsetsSsbo);
            deleteBuffer(vertTriParticlesSsbo);
            deleteBuffer(particleRepClothSlotSsbo);
            deleteBuffer(upperVertexSsbo);
            deleteBuffer(posASsbo);
            deleteBuffer(supportSsbo);
            deleteBuffer(solveCommands);
            solveCommands = 0;
            supportSsbo = 0;
            deleteBuffer(posBSsbo);
            deleteBuffer(stepMotionSsbo);
            deleteBuffer(targetPosSsbo);
            deleteBuffer(prevTargetPosSsbo);
            deleteBuffer(contactGuideSsbo);
            contactGuideSsbo = 0;
            deleteBuffer(terrainSdfBoxesSsbo);
            deleteBuffer(telemetrySsbo);
            if (telemetryFence != 0L) GL46C.glDeleteSync(telemetryFence);
            if (telemetryStartQuery != 0) GL46C.glDeleteQueries(telemetryStartQuery);
            if (telemetryEndQuery != 0) GL46C.glDeleteQueries(telemetryEndQuery);
            telemetryFence = 0L;
            telemetryStartQuery = telemetryEndQuery = 0;
            telemetryFrame = null;
            if (budgetStartQuery != 0) GL46C.glDeleteQueries(budgetStartQuery);
            if (budgetEndQuery != 0) GL46C.glDeleteQueries(budgetEndQuery);
            budgetStartQuery = budgetEndQuery = 0;
            budgetPending = false;
            suspendFrame();

            particleRepVertexSsbo = particleParamsSsbo = parentLinksSsbo = 0;
            constraintOffsetsSsbo = constraintEntriesSsbo = 0;
            clothVertInfoSsbo = vertTriOffsetsSsbo = vertTriParticlesSsbo = 0;
            particleRepClothSlotSsbo = 0;
            upperVertexSsbo = 0;
            posASsbo = posBSsbo = stepMotionSsbo = targetPosSsbo = prevTargetPosSsbo = 0;
            terrainSdfBoxesSsbo = 0;
            telemetrySsbo = 0;

            if (terrainSdfTexture > 0) {
                GL46C.glDeleteTextures(terrainSdfTexture);
                terrainSdfTexture = 0;
            }
            if (frameUniformsBuf != null) {
                MemoryUtil.memFree(frameUniformsBuf);
                frameUniformsBuf = null;
                modelToSdfView = null;
                prevToCurrView = null;
            }
            if (sdfUploadBuf != null) {
                MemoryUtil.memFree(sdfUploadBuf);
                sdfUploadBuf = null;
            }
            if (sdfBoxesUploadBuf != null) {
                MemoryUtil.memFree(sdfBoxesUploadBuf);
                sdfBoxesUploadBuf = null;
            }
            if (telemetryZeroBuf != null) {
                MemoryUtil.memFree(telemetryZeroBuf);
                telemetryZeroBuf = null;
            }
            if (telemetryReadBuf != null) {
                MemoryUtil.memFree(telemetryReadBuf);
                telemetryReadBuf = null;
            }
            hasCloth = false;
            queried = false;
            hasSteppedOnce = false;
            forceNextReset = true;
            uploadedSdfRevision = -1;
            uploadedVolumeRevision = 0;
            uploadedSdfBoxCount = 0;
            lastStepNanos = 0L;
            lastTelemetrySubmitMs = 0L;
            lastTelemetryLogMs = 0L;
            vramBytes = 0L;
        }

        private static void deleteBuffer(int handle) {
            if (handle > 0) {
                GL46C.glDeleteBuffers(handle);
            }
        }
    }

    public boolean init() {
        if (initialized) return true;
        try {
            predictProgram = ShaderCompiler.compileComputeProgram(PREDICT_SOURCE, "布料预测 Compute Shader");
            if (predictProgram == 0) {
                publishStatus("SHADER_ERROR(predict)");
                cleanup();
                return false;
            }
            solveProgram = ShaderCompiler.compileComputeProgram(SOLVE_SOURCE, "布料约束 Compute Shader");
            if (solveProgram == 0) {
                publishStatus("SHADER_ERROR(solve)");
                cleanup();
                return false;
            }
            writebackProgram = ShaderCompiler.compileComputeProgram(WRITEBACK_SOURCE, "布料回写 Compute Shader");
            if (writebackProgram == 0) {
                publishStatus("SHADER_ERROR(writeback)");
                cleanup();
                return false;
            }
            supportProgram = ShaderCompiler.compileComputeProgram(
                    AssetsUtil.getAssetsAsString("shader/cloth_support.comp.glsl"), "Cloth support");
            if (supportProgram == 0) {
                cleanup();
                return false;
            }
            telemetryProgram = ShaderCompiler.compileComputeProgram(
                    terrainShader("cloth_telemetry.comp.glsl"),
                    "布料最终状态遥测 Compute Shader");
            if (telemetryProgram == 0) {
                publishStatus("SHADER_ERROR(telemetry)");
                cleanup();
                return false;
            }

            pParticleCountLoc = GL43C.glGetUniformLocation(predictProgram, "ParticleCount");
            pColliderCountLoc = GL43C.glGetUniformLocation(predictProgram, "ColliderCount");
            pSdfBoxCountLoc = GL43C.glGetUniformLocation(predictProgram, "SdfBoxCount");
            pSubstepLoc = GL43C.glGetUniformLocation(predictProgram, "Substep");
            pSubstepCountLoc = GL43C.glGetUniformLocation(predictProgram, "SubstepCount");
            pSubstepDtLoc = GL43C.glGetUniformLocation(predictProgram, "SubstepDt");
            pResetLoc = GL43C.glGetUniformLocation(predictProgram, "Reset");
            pHasSdfLoc = GL43C.glGetUniformLocation(predictProgram, "HasSdf");
            pHasOverflowBoxesLoc = GL43C.glGetUniformLocation(predictProgram, "HasOverflowBoxes");
            pPmxPerMeterLoc = GL43C.glGetUniformLocation(predictProgram, "PmxPerMeter");
            pModelGravityLoc = GL43C.glGetUniformLocation(predictProgram, "ModelGravity");
            pWorldToModelQuatLoc = GL43C.glGetUniformLocation(predictProgram, "WorldToModelQuat");
            pModelToSdfUvwLoc = GL43C.glGetUniformLocation(predictProgram, "ModelToSdfUvw");
            pPrevToCurrModelLoc = GL43C.glGetUniformLocation(predictProgram, "PrevToCurrModel");
            pStepRotationLoc = GL43C.glGetUniformLocation(predictProgram, "StepRotation");
            pContactStepRotationLoc = GL43C.glGetUniformLocation(predictProgram, "ContactStepRotation");
            pHistoryScaleLoc = GL43C.glGetUniformLocation(predictProgram, "HistoryScale");
            pSeparationPlaneLoc = GL43C.glGetUniformLocation(predictProgram, "SeparationPlane");

            sParticleCountLoc = GL43C.glGetUniformLocation(solveProgram, "ParticleCount");
            sColliderCountLoc = GL43C.glGetUniformLocation(solveProgram, "ColliderCount");
            sSdfBoxCountLoc = GL43C.glGetUniformLocation(solveProgram, "SdfBoxCount");
            sSubstepDtLoc = GL43C.glGetUniformLocation(solveProgram, "SubstepDt");
            sRelaxStretchLoc = GL43C.glGetUniformLocation(solveProgram, "RelaxStretch");
            sFinishLayersLoc = GL43C.glGetUniformLocation(solveProgram, "FinishLayers");
            sSeparationPlaneLoc = GL43C.glGetUniformLocation(solveProgram, "SeparationPlane");
            sHasSdfLoc = GL43C.glGetUniformLocation(solveProgram, "HasSdf");
            sHasOverflowBoxesLoc = GL43C.glGetUniformLocation(solveProgram, "HasOverflowBoxes");
            sPmxPerMeterLoc = GL43C.glGetUniformLocation(solveProgram, "PmxPerMeter");
            pTouchSphereLoc = GL43C.glGetUniformLocation(predictProgram, "TouchSphere");
            pTouchAnchorLoc = GL43C.glGetUniformLocation(predictProgram, "TouchAnchor");
            sTouchSphereLoc = GL43C.glGetUniformLocation(solveProgram, "TouchSphere");
            sTouchAnchorLoc = GL43C.glGetUniformLocation(solveProgram, "TouchAnchor");
            sTouchDirectionLoc = GL43C.glGetUniformLocation(solveProgram, "TouchDirection");
            sWorldToModelQuatLoc = GL43C.glGetUniformLocation(solveProgram, "WorldToModelQuat");
            sModelToSdfUvwLoc = GL43C.glGetUniformLocation(solveProgram, "ModelToSdfUvw");

            wClothVertexCountLoc = GL43C.glGetUniformLocation(writebackProgram, "ClothVertexCount");

            tParticleCountLoc = GL43C.glGetUniformLocation(telemetryProgram, "ParticleCount");
            tDescribeEdgeLoc = GL43C.glGetUniformLocation(telemetryProgram, "DescribeWorstEdge");
            tSdfBoxCountLoc = GL43C.glGetUniformLocation(telemetryProgram, "SdfBoxCount");
            tHasSdfLoc = GL43C.glGetUniformLocation(telemetryProgram, "HasSdf");
            tHasOverflowBoxesLoc = GL43C.glGetUniformLocation(telemetryProgram, "HasOverflowBoxes");
            tPmxPerMeterLoc = GL43C.glGetUniformLocation(telemetryProgram, "PmxPerMeter");
            tWorldToModelQuatLoc = GL43C.glGetUniformLocation(telemetryProgram, "WorldToModelQuat");
            tModelToSdfUvwLoc = GL43C.glGetUniformLocation(telemetryProgram, "ModelToSdfUvw");

            initialized = true;
            publishStatus("READY");
            logger.info("GPU 网格布料 XPBD Compute Shader 初始化成功");
            return true;
        } catch (Exception e) {
            publishStatus("SHADER_ERROR(exception)");
            logger.error("GPU 网格布料 Compute Shader 初始化异常", e);
            cleanup();
            return false;
        }
    }

    public boolean isInitialized() {
        return initialized;
    }

    public boolean dispatch(ModelState state,
                            NativeRenderBackendPort backend,
                            long modelHandle,
                            int skinnedPositionsSsbo,
                            int skinnedNormalsSsbo,
                            int colliderDataSsbo,
                            int vertexColliderMasksSsbo,
                            int bodyColliderCount) {
        if (!initialized || state == null) {
            return false;
        }
        if (!ensureModelInitialized(state, backend, modelHandle)) {
            publishStatus("NO_CLOTH_MESH");
            return false;
        }

        state.frameUniformsBuf.clear();
        if (!backend.copyClothTerrainFrameUniforms(modelHandle, state.frameUniformsBuf, true)) {
            state.forceNextReset = true;
            publishStatus("NO_TERRAIN_FRAME");
            return false;
        }

        ByteBuffer uf = state.frameUniformsBuf;
        float gx = uf.getFloat(128);
        float gy = uf.getFloat(132);
        float gz = uf.getFloat(136);
        float pmxPerMeter = uf.getFloat(140);
        float qx = uf.getFloat(144);
        float qy = uf.getFloat(148);
        float qz = uf.getFloat(152);
        float qw = uf.getFloat(156);
        int flags = uf.getInt(160);
        int sdfRevision = uf.getInt(164);

        boolean hasSdf = (flags & 1) != 0;
        boolean rustReset = (flags & 2) != 0;
        boolean hasOverflowBoxes = (flags & 4) != 0;

        long now = System.nanoTime();
        double rawDt = (state.lastStepNanos == 0L) ? (1.0 / 60.0) : (now - state.lastStepNanos) * 1.0e-9;
        state.lastStepNanos = now;

        boolean reset = !state.hasSteppedOnce || state.forceNextReset || rustReset || rawDt > 0.25;
        state.forceNextReset = false;

        float frameDt = (float) Math.max(1.0 / 240.0, Math.min(1.0 / 20.0, rawDt));
        state.relativeFrame.set(0, state.prevToCurrView);
        state.relativeFrame.getUnnormalizedRotation(state.relativeRotation).normalize();
        double turn = 2.0 * Math.acos(Math.min(1.0, Math.abs(state.relativeRotation.w)));
        int substepCount = substepsForTurn(frameDt, reset || !hasSdf ? 0.0 : turn);
        float substepDt = frameDt / substepCount;

        int effectiveColliders = (colliderDataSsbo > 0 && vertexColliderMasksSsbo > 0)
                ? Math.max(0, bodyColliderCount) : 0;
        int safeColliderSsbo = effectiveColliders > 0 ? colliderDataSsbo : state.particleRepVertexSsbo;
        int safeMaskSsbo = effectiveColliders > 0 ? vertexColliderMasksSsbo : state.particleRepVertexSsbo;

        int savedProgram = GL43C.glGetInteger(GL43C.GL_CURRENT_PROGRAM);
        int savedIndirect = GL43C.glGetInteger(GL43C.GL_DISPATCH_INDIRECT_BUFFER_BINDING);
        int savedActiveTexture = GL43C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
        int savedTex3D = GL43C.glGetInteger(GL12C.GL_TEXTURE_BINDING_3D);
        SSBOBindings savedSsbo = new SSBOBindings(USED_SSBO_BINDINGS);

        try {
            GL11C.glBindTexture(GL12C.GL_TEXTURE_3D, state.terrainSdfTexture);
            if (hasSdf && sdfRevision != state.uploadedSdfRevision) {
                int volumeRevision = uf.getInt(172);
                if (volumeRevision == 0 || volumeRevision != state.uploadedVolumeRevision) {
                    state.sdfUploadBuf.clear();
                    if (backend.copyClothTerrainSdf(modelHandle, state.sdfUploadBuf) != SDF_DIM) {
                        state.markReset();
                        return false;
                    }
                    uploadSdfTexture3D(state.sdfUploadBuf);
                    state.uploadedVolumeRevision = volumeRevision;
                }

                state.sdfBoxesUploadBuf.clear();
                int boxCount = backend.copyClothTerrainSdfBoxes(modelHandle, state.sdfBoxesUploadBuf, MAX_GPU_SDF_BOXES);
                if (boxCount > 0) {
                    state.sdfBoxesUploadBuf.position(0);
                    state.sdfBoxesUploadBuf.limit(boxCount * SDF_BOX_BYTES);
                    GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, state.terrainSdfBoxesSsbo);
                    GL46C.glBufferSubData(GL46C.GL_COPY_WRITE_BUFFER, 0, state.sdfBoxesUploadBuf);
                    GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
                }
                state.uploadedSdfBoxCount = Math.max(0, Math.min(boxCount, MAX_GPU_SDF_BOXES));
                state.contactRegion.update(state.sdfBoxesUploadBuf, state.uploadedSdfBoxCount);
                state.uploadedSdfRevision = sdfRevision;
            }
            int activeSdfBoxes = hasSdf ? state.uploadedSdfBoxCount : 0;

            state.modelToSdfView.clear();
            state.prevToCurrView.clear();

            int particleGroups = (state.particleCount + LOCAL_SIZE_X - 1) / LOCAL_SIZE_X;
            int writebackGroups = (state.clothVertexCount + LOCAL_SIZE_X - 1) / LOCAL_SIZE_X;
            boolean sampleBudget = state.startBudgetSample();

            long nowMs = System.currentTimeMillis();
            boolean wantTelemetry = ConfigManager.isDebugHudEnabled() || ConfigManager.isPhysicsDebugLog();
            if (state.telemetryFence != 0L) readTelemetryIfReady(state, wantTelemetry);
            boolean collectNow = wantTelemetry && state.telemetryFence == 0L
                    && nowMs - state.lastTelemetrySubmitMs >= TELEMETRY_READBACK_INTERVAL_MS;
            if (collectNow) {
                state.telemetryZeroBuf.clear();
                GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, state.telemetrySsbo);
                GL46C.glBufferSubData(GL46C.GL_COPY_WRITE_BUFFER, 0, state.telemetryZeroBuf);
                GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
                GL43C.glMemoryBarrier(GL43C.GL_BUFFER_UPDATE_BARRIER_BIT | GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
            }
            if (collectNow) {
                if (state.telemetryStartQuery == 0) {
                    state.telemetryStartQuery = GL46C.glGenQueries();
                    state.telemetryEndQuery = GL46C.glGenQueries();
                }
                GL46C.glQueryCounter(state.telemetryStartQuery, GL46C.GL_TIMESTAMP);
            }
            long dispatchStartNanos = System.nanoTime();
            float originX = uf.getFloat(48) * 4f, originY = uf.getFloat(52) * 4f, originZ = uf.getFloat(56) * 4f;
            boolean regionSupport = !hasOverflowBoxes && activeSdfBoxes > 1 && state.contactRegion.select(originX, originY, originZ);
            var plane = state.separationPlane.zero();
            if (!regionSupport && !hasOverflowBoxes && activeSdfBoxes > 0) {
                state.contactRegion.separationPlane(originX, originY + .8f, originZ, plane);
                // Convert dot(n, 4 * ModelToSdfUvw * p) + d to model space.
                plane.w *= .25f;
                plane.mulTranspose(state.relativeFrame.set(0, state.modelToSdfView));
            }
            GL43C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, state.solveCommands);
            GL43C.glBufferData(GL43C.GL_DISPATCH_INDIRECT_BUFFER, EMPTY_SOLVE_COMMANDS, GL43C.GL_STREAM_DRAW);

            if (!com.shiroha.mmdskin.NativeFunc.GetInst().GetClothTouchProbe(modelHandle, touchProbe)) {
                touchProbe[3] = 0f;
            }
            GL43C.glUseProgram(predictProgram);
            GL43C.glUniform4f(pTouchSphereLoc, touchProbe[0], touchProbe[1], touchProbe[2], touchProbe[3]);
            GL43C.glUniform3f(pTouchAnchorLoc, touchProbe[4], touchProbe[5], touchProbe[6]);
            GL43C.glUniform4f(pSeparationPlaneLoc, plane.x, plane.y, plane.z, plane.w);
            if (pParticleCountLoc >= 0) GL43C.glUniform1i(pParticleCountLoc, state.particleCount);
            if (pColliderCountLoc >= 0) GL43C.glUniform1i(pColliderCountLoc, effectiveColliders);
            if (pSdfBoxCountLoc >= 0) GL43C.glUniform1i(pSdfBoxCountLoc, activeSdfBoxes);
            if (pSubstepCountLoc >= 0) GL43C.glUniform1i(pSubstepCountLoc, substepCount);
            if (pSubstepDtLoc >= 0) GL43C.glUniform1f(pSubstepDtLoc, substepDt);
            if (pResetLoc >= 0) GL43C.glUniform1i(pResetLoc, reset ? 1 : 0);
            if (pHasSdfLoc >= 0) GL43C.glUniform1i(pHasSdfLoc, hasSdf ? 1 : 0);
            if (pHasOverflowBoxesLoc >= 0) GL43C.glUniform1i(pHasOverflowBoxesLoc, hasOverflowBoxes ? 1 : 0);
            if (pPmxPerMeterLoc >= 0) GL43C.glUniform1f(pPmxPerMeterLoc, pmxPerMeter);
            if (pModelGravityLoc >= 0) GL43C.glUniform3f(pModelGravityLoc, gx, gy, gz);
            if (pWorldToModelQuatLoc >= 0) GL43C.glUniform4f(pWorldToModelQuatLoc, qx, qy, qz, qw);
            if (pModelToSdfUvwLoc >= 0) GL43C.glUniformMatrix4fv(pModelToSdfUvwLoc, false, state.modelToSdfView);
            if (pPrevToCurrModelLoc >= 0) GL43C.glUniformMatrix4fv(pPrevToCurrModelLoc, false, state.prevToCurrView);
            double angularSpeed = turn / frameDt;
            float follow = reset ? 0.0f : (float) Math.max(0, Math.min(1,
                    (angularSpeed - Math.toRadians(90)) / Math.toRadians(270)));
            Quaternionf stepTransport = state.stepRotation.identity()
                    .slerp(state.relativeRotation, follow / substepCount).conjugate();
            GL43C.glUniform4f(pContactStepRotationLoc, stepTransport.x, stepTransport.y,
                    stepTransport.z, stepTransport.w);
            GL43C.glUniform1f(pHistoryScaleLoc, reset || state.lastSubstepDt <= 0.0f ? 1.0f
                    : Math.min(2.0f, substepDt / state.lastSubstepDt));

            GL43C.glUseProgram(solveProgram);
            GL43C.glUniform4f(sSeparationPlaneLoc, plane.x, plane.y, plane.z, plane.w);
            if (sParticleCountLoc >= 0) GL43C.glUniform1i(sParticleCountLoc, state.particleCount);
            if (sColliderCountLoc >= 0) GL43C.glUniform1i(sColliderCountLoc, effectiveColliders);
            if (sSdfBoxCountLoc >= 0) GL43C.glUniform1i(sSdfBoxCountLoc, activeSdfBoxes);
            if (sSubstepDtLoc >= 0) GL43C.glUniform1f(sSubstepDtLoc, substepDt);
            if (sHasSdfLoc >= 0) GL43C.glUniform1i(sHasSdfLoc, hasSdf ? 1 : 0);
            if (sHasOverflowBoxesLoc >= 0) GL43C.glUniform1i(sHasOverflowBoxesLoc, hasOverflowBoxes ? 1 : 0);
            if (sPmxPerMeterLoc >= 0) GL43C.glUniform1f(sPmxPerMeterLoc, pmxPerMeter);
            GL43C.glUniform4f(sTouchSphereLoc, touchProbe[0], touchProbe[1], touchProbe[2], touchProbe[3]);
            GL43C.glUniform3f(sTouchAnchorLoc, touchProbe[4], touchProbe[5], touchProbe[6]);
            GL43C.glUniform3f(sTouchDirectionLoc, touchProbe[8], touchProbe[9], touchProbe[10]);
            if (sWorldToModelQuatLoc >= 0) GL43C.glUniform4f(sWorldToModelQuatLoc, qx, qy, qz, qw);
            if (sModelToSdfUvwLoc >= 0) GL43C.glUniformMatrix4fv(sModelToSdfUvwLoc, false, state.modelToSdfView);

            for (int step = 0; step < substepCount; step++) {
                GL43C.glUseProgram(predictProgram);
                if (pSubstepLoc >= 0) GL43C.glUniform1i(pSubstepLoc, step);
                float remaining = reset ? 0.0f : 1.0f - (step + 1.0f) / substepCount;
                Quaternionf q = state.stepRotation.identity().slerp(state.relativeRotation, remaining);
                GL43C.glUniform4f(pStepRotationLoc, q.x, q.y, q.z, q.w);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 0, skinnedPositionsSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 1, state.particleRepVertexSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 2, state.particleParamsSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 3, state.posASsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 4, state.stepMotionSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 5, state.targetPosSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 6, state.prevTargetPosSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 7, safeColliderSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 8, safeMaskSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 9, state.terrainSdfBoxesSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 10, state.contactGuideSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 11, state.upperVertexSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 12, state.solveCommands);
                GL43C.glDispatchCompute(particleGroups, 1, 1);
                GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL43C.GL_COMMAND_BARRIER_BIT);

                bindSolve(state, safeColliderSsbo, safeMaskSsbo);

                // Restore inter-layer separation after terrain support has picked
                // a common exit side. Both passes operate on the integrated state.
                int finalLayerPasses = step + 1 == substepCount ? 6 : 0;
                long solveCommandOffset = (long) step * 3 * Integer.BYTES;
                for (int iter = 0; iter < SOLVE_ITERATIONS_PER_SUBSTEP + finalLayerPasses; iter++) {
                    if (iter == SOLVE_ITERATIONS_PER_SUBSTEP && regionSupport) {
                        projectContactRegion(state, solveCommandOffset, pmxPerMeter, qx, qy, qz, qw);
                        bindSolve(state, safeColliderSsbo, safeMaskSsbo);
                    }
                    GL43C.glUniform1i(sFinishLayersLoc, iter >= SOLVE_ITERATIONS_PER_SUBSTEP ? 1 : 0);
                    // Finish with contact/strain projection, without reapplying animation
                    // attachment and capsule drives on top of the corrected seam each pass.
                    GL43C.glUniform1i(sRelaxStretchLoc, iter >= SOLVE_ITERATIONS_PER_SUBSTEP - 4 ? 1 : 0);
                    boolean even = (iter & 1) == 0;
                    GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 0, even ? state.posASsbo : state.posBSsbo);
                    GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 1, even ? state.posBSsbo : state.posASsbo);
                    GL43C.glDispatchComputeIndirect(solveCommandOffset);
                    GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
                }
            }

            GL43C.glUseProgram(writebackProgram);
            if (wClothVertexCountLoc >= 0) GL43C.glUniform1i(wClothVertexCountLoc, state.clothVertexCount);
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 0, state.posASsbo);
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 1, state.clothVertInfoSsbo);
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 2, state.vertTriOffsetsSsbo);
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 3, state.vertTriParticlesSsbo);
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 4, skinnedPositionsSsbo);
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 5, skinnedNormalsSsbo);
            GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 6, state.targetPosSsbo);
            GL43C.glDispatchCompute(writebackGroups, 1, 1);
            GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL43C.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT);

            if (sampleBudget) state.endBudgetSample();
            if (collectNow) {
                GL46C.glQueryCounter(state.telemetryEndQuery, GL46C.GL_TIMESTAMP);
                GL43C.glUseProgram(telemetryProgram);
                GL43C.glUniform1i(tDescribeEdgeLoc, 0);
                if (tParticleCountLoc >= 0) GL43C.glUniform1i(tParticleCountLoc, state.particleCount);
                if (tSdfBoxCountLoc >= 0) GL43C.glUniform1i(tSdfBoxCountLoc, activeSdfBoxes);
                if (tHasSdfLoc >= 0) GL43C.glUniform1i(tHasSdfLoc, hasSdf ? 1 : 0);
                if (tHasOverflowBoxesLoc >= 0) GL43C.glUniform1i(tHasOverflowBoxesLoc, hasOverflowBoxes ? 1 : 0);
                if (tPmxPerMeterLoc >= 0) GL43C.glUniform1f(tPmxPerMeterLoc, pmxPerMeter);
                if (tWorldToModelQuatLoc >= 0) GL43C.glUniform4f(tWorldToModelQuatLoc, qx, qy, qz, qw);
                if (tModelToSdfUvwLoc >= 0) GL43C.glUniformMatrix4fv(tModelToSdfUvwLoc, false, state.modelToSdfView);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 0, state.posASsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 1, state.particleParamsSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 2, state.constraintOffsetsSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 3, state.constraintEntriesSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 4, state.targetPosSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 5, state.terrainSdfBoxesSsbo);
                GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 6, state.telemetrySsbo);
                GL43C.glDispatchCompute(particleGroups, 1, 1);
                boolean logSample = ConfigManager.isPhysicsDebugLog();
                if (logSample) {
                    GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
                    GL43C.glUniform1i(tDescribeEdgeLoc, 1);
                    GL43C.glDispatchCompute(1, 1, 1);
                }
                GL43C.glMemoryBarrier(GL43C.GL_BUFFER_UPDATE_BARRIER_BIT | GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
                state.telemetryFrame = new TelemetryFrame(activeSdfBoxes, substepCount, nowMs, logSample);
                state.lastTelemetrySubmitMs = nowMs;
                state.telemetryFence = GL46C.glFenceSync(GL46C.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            } else if (!latestTelemetry.isActive()) {
                float dispatchMs = (System.nanoTime() - dispatchStartNanos) * 1.0e-6f;
                latestTelemetry = new TelemetrySnapshot(
                        "ACTIVE", state.particleCount, activeSdfBoxes,
                        substepCount, SOLVE_ITERATIONS_PER_SUBSTEP, dispatchMs,
                        0, 0, 0, 0, 0.0f, 0.0f, 0.0f, 0.0f, nowMs);
            }

            state.hasSteppedOnce = true;
            state.lastSubstepDt = substepDt;
            return true;
        } finally {
            GL43C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, savedIndirect);
            savedSsbo.restore();
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
            GL11C.glBindTexture(GL12C.GL_TEXTURE_3D, savedTex3D);
            GL13C.glActiveTexture(savedActiveTexture);
            GL43C.glUseProgram(savedProgram);
        }
    }

    private static void readTelemetryIfReady(ModelState state, boolean wantTelemetry) {
        // The debug HUD must never wait for the current frame to finish on the GPU.
        int status = GL46C.glClientWaitSync(state.telemetryFence, 0, 0L);
        if (status == GL46C.GL_TIMEOUT_EXPIRED) return;
        GL46C.glDeleteSync(state.telemetryFence);
        state.telemetryFence = 0L;
        TelemetryFrame frame = state.telemetryFrame;
        state.telemetryFrame = null;
        if (!wantTelemetry || status == GL46C.GL_WAIT_FAILED) return;

        state.telemetryReadBuf.clear();
        int savedReadBuffer = GL46C.glGetInteger(GL46C.GL_COPY_READ_BUFFER_BINDING);
        GL46C.glBindBuffer(GL46C.GL_COPY_READ_BUFFER, state.telemetrySsbo);
        GL46C.glGetBufferSubData(GL46C.GL_COPY_READ_BUFFER, 0, state.telemetryReadBuf);
        GL46C.glBindBuffer(GL46C.GL_COPY_READ_BUFFER, savedReadBuffer);
        long begin = GL46C.glGetQueryObjectui64(state.telemetryStartQuery, GL46C.GL_QUERY_RESULT);
        long end = GL46C.glGetQueryObjectui64(state.telemetryEndQuery, GL46C.GL_QUERY_RESULT);
        float dispatchMs = (end - begin) * 1.0e-6f;
        int contactParticles = state.telemetryReadBuf.getInt(0);
        int penetratingVerts = state.telemetryReadBuf.getInt(4);
        int cornerClipEdges = state.telemetryReadBuf.getInt(8);
        int maxVertPenUm = state.telemetryReadBuf.getInt(12);
        int maxStretchPermille = state.telemetryReadBuf.getInt(16);
        int maxDispUm = state.telemetryReadBuf.getInt(20);
        int deformedParticles = state.telemetryReadBuf.getInt(24);
        int maxEdgePenUm = state.telemetryReadBuf.getInt(28);
        boolean logSample = frame.log() && (frame.timestampMs() - state.lastTelemetryLogMs
                >= TELEMETRY_LOG_INTERVAL_MS || maxStretchPermille >= 3000);

        TelemetrySnapshot snap = new TelemetrySnapshot(
                "ACTIVE",
                state.particleCount,
                frame.boxes(),
                frame.substeps(),
                SOLVE_ITERATIONS_PER_SUBSTEP,
                dispatchMs,
                contactParticles,
                deformedParticles,
                penetratingVerts,
                cornerClipEdges,
                maxVertPenUm * 0.001f,
                maxEdgePenUm * 0.001f,
                maxStretchPermille * 0.1f,
                maxDispUm * 0.0001f,
                frame.timestampMs()
        );
        latestTelemetry = snap;

        if (logSample) {
            state.lastTelemetryLogMs = frame.timestampMs();
            logger.info("[ClothTelemetry] status={} particles={} boxes={} steps={}x{} gpuMs={} contact={} deformed={} penVerts={}({}mm) clipEdges={}({}mm) maxStretch={}% maxDisp={}cm layerCrossed={}/{}({}mm)",
                    snap.status(), snap.particleCount(), snap.sdfBoxCount(),
                    snap.substeps(), snap.solveIters(),
                    String.format("%.2f", snap.dispatchMs()),
                    snap.contactParticles(), snap.deformedParticles(),
                    snap.penetratingVerts(), String.format("%.2f", snap.maxVertPenMm()),
                    snap.cornerClipEdges(), String.format("%.2f", snap.maxEdgePenMm()),
                    String.format("%.1f", snap.maxStretchPct()),
                    String.format("%.2f", snap.maxDispCm()), state.telemetryReadBuf.getInt(56),
                    state.telemetryReadBuf.getInt(52), state.telemetryReadBuf.getInt(60) * 0.001f);
            if (snap.maxStretchPct() >= 100.0f) {
                logger.info("[ClothStretch] p={} q={} animatedMm={} solvedMm={} bindMm={}",
                        (state.telemetryReadBuf.getInt(32) >>> 5) & 32767, state.telemetryReadBuf.getInt(36),
                        state.telemetryReadBuf.getInt(44) * 0.001f, state.telemetryReadBuf.getInt(40) * 0.001f,
                        state.telemetryReadBuf.getInt(48) * 0.001f);
            }
        }
    }

    private void bindSolve(ModelState state, int safeColliderSsbo, int safeMaskSsbo) {
        GL43C.glUseProgram(solveProgram);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 2, state.particleParamsSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 3, state.constraintOffsetsSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 4, state.constraintEntriesSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 5, state.parentLinksSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 6, safeColliderSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 7, safeMaskSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 8, state.particleRepVertexSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 9, state.terrainSdfBoxesSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 10, state.targetPosSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 11, state.contactGuideSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 12, state.vertTriOffsetsSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 13, state.vertTriParticlesSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, 14, state.particleRepClothSlotSsbo);
    }

    private void projectContactRegion(ModelState s, long solveCommandOffset, float pmxPerMeter,
                                      float qx, float qy, float qz, float qw) {
        ClothContactRegion region = s.contactRegion;
        GL43C.glUseProgram(supportProgram);
        GL43C.glUniform1i(1, s.particleCount);
        GL43C.glUniform2ui(2, (int)region.members, (int)(region.members >>> 32));
        GL43C.glUniform2ui(3, (int)region.floors, (int)(region.floors >>> 32));
        GL43C.glUniform3f(4, region.center.x, region.center.y, region.center.z);
        GL43C.glUniform4f(5, region.direction.x, region.direction.y, region.direction.z, region.spread);
        GL43C.glUniform4f(6, qx,qy,qz,qw);
        GL43C.glUniform1f(7, pmxPerMeter);
        GL43C.glUniformMatrix4fv(8, false, s.modelToSdfView);
        GL43C.glUniform1f(12,region.influence);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER,0,s.targetPosSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER,3,s.terrainSdfBoxesSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER,4,s.particleRepClothSlotSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER,5,s.vertTriOffsetsSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER,6,s.vertTriParticlesSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER,7,s.constraintOffsetsSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER,8,s.constraintEntriesSsbo);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER,9,s.particleParamsSsbo);
        supportPass(0, s.posASsbo, s.posBSsbo, solveCommandOffset);
        supportPass(1, s.posBSsbo, s.supportSsbo, solveCommandOffset);
        for (int i=0;i<2;i++) {
            supportPass(2, s.supportSsbo, s.posBSsbo, solveCommandOffset);
            supportPass(2, s.posBSsbo, s.supportSsbo, solveCommandOffset);
        }
        supportPass(3, s.supportSsbo, s.posASsbo, solveCommandOffset);
    }

    private static void supportPass(int stage, int source, int destination, long solveCommandOffset) {
        GL43C.glUniform1i(0,stage);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER,1,source);
        GL43C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER,2,destination);
        GL43C.glDispatchComputeIndirect(solveCommandOffset);
        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
    }

    static int substepsForTurn(float frameDt, double angleRadians) {
        int timeSteps = Math.max(3, Math.min(5, (int) Math.ceil(frameDt * 180.0f)));
        int turnSteps = (int) Math.ceil(angleRadians / Math.toRadians(15.0));
        return Math.min(MAX_SUBSTEPS, Math.max(timeSteps, turnSteps));
    }

    private static boolean ensureModelInitialized(ModelState state,
                                                  NativeRenderBackendPort backend,
                                                  long modelHandle) {
        if (state.queried) {
            return state.hasCloth;
        }
        state.queried = true;

        ByteBuffer headerBuf = MemoryUtil.memAlloc(HEADER_BYTES);
        headerBuf.order(ByteOrder.LITTLE_ENDIAN);
        try {
            int pCount = backend.getClothMeshHeader(modelHandle, headerBuf);
            if (pCount <= 0) {
                state.hasCloth = false;
                return false;
            }
            state.particleCount = headerBuf.getInt(0);
            state.clothVertexCount = headerBuf.getInt(4);
            state.constraintEntryCount = headerBuf.getInt(8);
            state.vertTriCount = headerBuf.getInt(12);
        } finally {
            MemoryUtil.memFree(headerBuf);
        }

        if (state.particleCount <= 0 || state.clothVertexCount <= 0) {
            state.hasCloth = false;
            return false;
        }

        try {
            long totalVram = 0L;
            int pBytes4 = state.particleCount * 4;
            int pBytes8 = state.particleCount * 8;
            int pBytes16 = state.particleCount * 16;
            int offBytes = (state.particleCount + 1) * 4;
            int entryBytes = Math.max(1, state.constraintEntryCount) * 16;
            int cvBytes = state.clothVertexCount * 8;
            int vtOffBytes = (state.clothVertexCount + 1) * 4;
            int vtPartBytes = Math.max(1, state.vertTriCount) * 12;

            state.particleRepVertexSsbo = uploadStaticClothBuffer(backend, modelHandle, 0, pBytes4);
            state.particleParamsSsbo = uploadStaticClothBuffer(backend, modelHandle, 1, pBytes16);
            state.parentLinksSsbo = uploadStaticClothBuffer(backend, modelHandle, 2, pBytes8);
            state.constraintOffsetsSsbo = uploadStaticClothBuffer(backend, modelHandle, 3, offBytes);
            state.constraintEntriesSsbo = uploadStaticClothBuffer(backend, modelHandle, 4, entryBytes);
            state.clothVertInfoSsbo = uploadStaticClothBuffer(backend, modelHandle, 5, cvBytes);
            state.vertTriOffsetsSsbo = uploadStaticClothBuffer(backend, modelHandle, 6, vtOffBytes);
            state.vertTriParticlesSsbo = uploadStaticClothBuffer(backend, modelHandle, 7, vtPartBytes);
            state.particleRepClothSlotSsbo = uploadStaticClothBuffer(backend, modelHandle, 8, pBytes4);
            state.upperVertexSsbo = uploadStaticClothBuffer(backend, modelHandle, 9, pBytes4);

            totalVram += pBytes4 + pBytes16 + pBytes8 + offBytes + entryBytes + cvBytes
                    + vtOffBytes + vtPartBytes + 2L * pBytes4;

            state.posASsbo = createDynamicBuffer(pBytes16);
            state.supportSsbo = createDynamicBuffer(pBytes16);
            state.solveCommands = GL43C.glGenBuffers();
            totalVram += EMPTY_SOLVE_COMMANDS.length * Integer.BYTES;
            state.posBSsbo = createDynamicBuffer(pBytes16);
            state.stepMotionSsbo = createDynamicBuffer(pBytes16);
            state.targetPosSsbo = createDynamicBuffer(pBytes16);
            state.prevTargetPosSsbo = createDynamicBuffer(pBytes16);
            state.contactGuideSsbo = createDynamicBuffer(pBytes16);
            state.terrainSdfBoxesSsbo = createDynamicBuffer(SDF_BOXES_BUFFER_BYTES);
            state.telemetrySsbo = createDynamicBuffer(TELEMETRY_BYTES);
            totalVram += (long) pBytes16 * 7L + SDF_BOXES_BUFFER_BYTES + TELEMETRY_BYTES;

            state.terrainSdfTexture = createSdfTexture3D();
            totalVram += (long) SDF_VOXEL_COUNT * 2L;

            state.frameUniformsBuf = MemoryUtil.memAlloc(FRAME_UNIFORM_BYTES);
            state.frameUniformsBuf.order(ByteOrder.LITTLE_ENDIAN);
            state.frameUniformsBuf.position(0).limit(64);
            state.modelToSdfView = state.frameUniformsBuf.slice().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
            state.frameUniformsBuf.position(64).limit(128);
            state.prevToCurrView = state.frameUniformsBuf.slice().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
            state.frameUniformsBuf.clear();

            state.sdfUploadBuf = MemoryUtil.memAlloc(SDF_BYTE_SIZE);
            state.sdfUploadBuf.order(ByteOrder.LITTLE_ENDIAN);

            state.sdfBoxesUploadBuf = MemoryUtil.memAlloc(SDF_BOXES_BUFFER_BYTES);
            state.sdfBoxesUploadBuf.order(ByteOrder.LITTLE_ENDIAN);

            state.telemetryZeroBuf = MemoryUtil.memCalloc(1, TELEMETRY_BYTES);
            state.telemetryZeroBuf.order(ByteOrder.LITTLE_ENDIAN);

            state.telemetryReadBuf = MemoryUtil.memAlloc(TELEMETRY_BYTES);
            state.telemetryReadBuf.order(ByteOrder.LITTLE_ENDIAN);

            state.vramBytes = totalVram;
            state.hasCloth = true;
            state.forceNextReset = true;
            logger.info("GPU 布料网格已加载: particles={}, clothVerts={}, constraints={}, tris={}, vram={}KB",
                    state.particleCount, state.clothVertexCount, state.constraintEntryCount,
                    state.vertTriCount, totalVram / 1024L);
            return true;
        } catch (Exception e) {
            logger.error("初始化 GPU 布料网格缓冲失败", e);
            state.dispose();
            state.queried = true;
            state.hasCloth = false;
            return false;
        }
    }

    private static int uploadStaticClothBuffer(NativeRenderBackendPort backend,
                                               long modelHandle,
                                               int bufferKind,
                                               int byteSize) {
        int ssbo = GL46C.glGenBuffers();
        ByteBuffer tmp = MemoryUtil.memCalloc(1, byteSize);
        tmp.order(ByteOrder.LITTLE_ENDIAN);
        try {
            backend.copyClothMeshBuffer(modelHandle, bufferKind, tmp);
            tmp.position(0);
            tmp.limit(byteSize);
            GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, ssbo);
            GL46C.glBufferData(GL46C.GL_COPY_WRITE_BUFFER, tmp, GL46C.GL_STATIC_DRAW);
            GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
        } finally {
            MemoryUtil.memFree(tmp);
        }
        return ssbo;
    }

    private static int createDynamicBuffer(int byteSize) {
        int ssbo = GL46C.glGenBuffers();
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, ssbo);
        GL46C.glBufferData(GL46C.GL_COPY_WRITE_BUFFER, byteSize, GL46C.GL_DYNAMIC_COPY);
        GL46C.glBindBuffer(GL46C.GL_COPY_WRITE_BUFFER, 0);
        return ssbo;
    }

    private static int createSdfTexture3D() {
        int savedActive = GL43C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
        int savedTex = GL43C.glGetInteger(GL12C.GL_TEXTURE_BINDING_3D);
        int tex = GL46C.glGenTextures();
        try {
            GL11C.glBindTexture(GL12C.GL_TEXTURE_3D, tex);
            GL11C.glTexParameteri(GL12C.GL_TEXTURE_3D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
            GL11C.glTexParameteri(GL12C.GL_TEXTURE_3D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
            GL11C.glTexParameteri(GL12C.GL_TEXTURE_3D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
            GL11C.glTexParameteri(GL12C.GL_TEXTURE_3D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
            GL11C.glTexParameteri(GL12C.GL_TEXTURE_3D, GL12C.GL_TEXTURE_WRAP_R, GL12C.GL_CLAMP_TO_EDGE);
            GL12C.glTexImage3D(
                    GL12C.GL_TEXTURE_3D, 0, GL30C.GL_R16F,
                    SDF_DIM, SDF_DIM, SDF_DIM, 0,
                    GL11C.GL_RED, GL11C.GL_FLOAT, (ByteBuffer) null);
        } finally {
            GL11C.glBindTexture(GL12C.GL_TEXTURE_3D, savedTex);
            GL13C.glActiveTexture(savedActive);
        }
        return tex;
    }

    private static void uploadSdfTexture3D(ByteBuffer sdfFloats) {
        int prevRowLen = GL11C.glGetInteger(GL11C.GL_UNPACK_ROW_LENGTH);
        int prevImgHeight = GL11C.glGetInteger(GL12C.GL_UNPACK_IMAGE_HEIGHT);
        int prevSkipPixels = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_PIXELS);
        int prevSkipRows = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_ROWS);
        int prevSkipImages = GL11C.glGetInteger(GL12C.GL_UNPACK_SKIP_IMAGES);
        int prevAlign = GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT);
        try {
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, 0);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_IMAGE_HEIGHT, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, 0);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_IMAGES, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 4);
            sdfFloats.position(0);
            sdfFloats.limit(SDF_BYTE_SIZE);
            GL12C.glTexSubImage3D(
                    GL12C.GL_TEXTURE_3D, 0,
                    0, 0, 0,
                    SDF_DIM, SDF_DIM, SDF_DIM,
                    GL11C.GL_RED, GL11C.GL_FLOAT, sdfFloats);
        } finally {
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, prevRowLen);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_IMAGE_HEIGHT, prevImgHeight);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, prevSkipPixels);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, prevSkipRows);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_IMAGES, prevSkipImages);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, prevAlign);
        }
    }

    public void cleanup() {
        if (supportProgram > 0) {
            GL43C.glDeleteProgram(supportProgram);
            supportProgram = 0;
        }
        if (predictProgram > 0) {
            GL43C.glDeleteProgram(predictProgram);
            predictProgram = 0;
        }
        if (solveProgram > 0) {
            GL43C.glDeleteProgram(solveProgram);
            solveProgram = 0;
        }
        if (writebackProgram > 0) {
            GL43C.glDeleteProgram(writebackProgram);
            writebackProgram = 0;
        }
        if (telemetryProgram > 0) {
            GL43C.glDeleteProgram(telemetryProgram);
            telemetryProgram = 0;
        }
        initialized = false;
    }
}
