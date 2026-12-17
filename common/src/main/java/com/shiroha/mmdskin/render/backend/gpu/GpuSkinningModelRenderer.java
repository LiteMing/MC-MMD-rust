package com.shiroha.mmdskin.render.backend.gpu;

import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import com.shiroha.mmdskin.api.SurfaceErosionApi;
import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import com.shiroha.mmdskin.render.shader.MorphCenterOverlay;
import com.shiroha.mmdskin.ui.selector.BodyInteractionScreen;
import com.shiroha.mmdskin.render.shader.EntityOutlineMask;
import com.shiroha.mmdskin.render.shader.SurfaceCutoutGuideOverlay;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper;
import com.shiroha.mmdskin.render.pipeline.LightingHelper;
import com.shiroha.mmdskin.render.pipeline.RenderPerformanceProfiler;
import com.shiroha.mmdskin.render.shader.ClothComputeShader;
import com.shiroha.mmdskin.render.shader.IrisEntityMaterial;
import com.shiroha.mmdskin.render.shader.IrisShadowCutouts;
import com.shiroha.mmdskin.render.shader.ShaderConstants;
import com.shiroha.mmdskin.render.shader.SurfaceRain;
import com.shiroha.mmdskin.render.shader.SurfaceCanvasClient;
import com.shiroha.mmdskin.render.shader.SurfaceCanvasBindings;
import com.shiroha.mmdskin.render.shader.ToonRenderHelper;
import com.shiroha.mmdskin.render.shader.EyesOverHair;
import com.shiroha.mmdskin.render.shader.ToonMultisampleTarget;
import com.shiroha.mmdskin.render.shader.ToonGlowBloom;
import com.shiroha.mmdskin.render.shader.ToonShaderCpu;
import com.shiroha.mmdskin.render.scene.RenderScene;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.world.entity.Entity;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;

/** 文件职责：执行 GPU skinning 模型实例的渲染流程。 */
final class GpuSkinningModelRenderer {
    private static final Logger logger = LogManager.getLogger();

    private GpuSkinningModelRenderer() {
    }

    static void render(GpuSkinningModelInstance target,
                       Entity entityIn,
                       float entityYaw,
                       float entityPitch,
                       PoseStack deliverStack,
                       int packedLight,
                       RenderScene scene,
                       org.joml.Quaternionfc glideRotation) {
        Minecraft minecraft = Minecraft.getInstance();
        LightingHelper.LightData light = LightingHelper.sampleLight(entityIn, minecraft, packedLight, scene != null && scene.isWorldScene());
        var workingQuat = target.workingQuaternion();
        var nativeBackend = target.nativeBackendPort();
        long modelHandle = target.nativeModelHandle();

        target.light0Direction.set(1.0f, 0.75f, 0.0f).normalize();
        target.light1Direction.set(-1.0f, 0.75f, 0.0f).normalize();
        float yawRad = entityYaw * ((float) Math.PI / 180F);
        target.light0Direction.rotate(workingQuat.identity().rotateY(yawRad));
        target.light1Direction.rotate(workingQuat.identity().rotateY(yawRad));

        boolean irisActive = IrisCompat.isIrisShaderActive();
        boolean hasCanvas = SurfaceCanvasClient.hasCanvas(SurfaceCanvasClient.owner(entityIn), target.surfaceModelId());
        boolean useToon = !irisActive && initializeToonShaderIfNeeded(hasCanvas || light.glowing()
                || com.shiroha.mmdskin.api.SurfaceWeatherMaskApi.hasWater(entityIn, target.surfaceModelId())
                || SurfaceErosionApi.has(entityIn, target.surfaceModelId())
                || SurfaceCutoutApi.hasCutouts(entityIn, target.surfaceModelId()));
        IrisEntityMaterial irisMaterial = irisActive && !IrisCompat.isRenderingShadows()
                ? IrisEntityMaterial.forShader(RenderSystem.getShader()) : null;
        updateGpuStateIfDirty(target, nativeBackend, modelHandle, entityIn, scene);
        if (scene != RenderScene.ITEM && !IrisCompat.isRenderingShadows() && hasCanvas) {
            int reference = target.surfaceRain.ensureReferenceBuffer(nativeBackend, modelHandle, target.vertexCount, 0);
            java.util.ArrayList<com.shiroha.mmdskin.render.material.SubMeshSpan> spans = new java.util.ArrayList<>();
            for (int i = 0; i < target.subMeshCount; i++) {
                int base = i * 20;
                spans.add(new com.shiroha.mmdskin.render.material.SubMeshSpan(target.subMeshDataBuf.getInt(base),
                        target.subMeshDataBuf.getInt(base + 4), target.subMeshDataBuf.getInt(base + 8)));
            }
            // One flush allocates and updates every material's canvas; it used to run once per material.
            SurfaceCanvasClient.flush(SurfaceCanvasClient.owner(entityIn), target.surfaceModelId(), reference, target.uv0BufferObject,
                    target.indexBufferObject, target.indexType, target.indexElementSize, spans, target.mats,
                    entityIn.level().getGameTime());
        }

        if (useToon || irisMaterial != null) {
            ToonRenderHelper.resolveNeckFaceBlend(target, nativeBackend, modelHandle, target.vertexCount,
                    target.mats, target.subMeshDataBuf, target.subMeshCount, target.surfaceRain);
        }

        BufferUploader.reset();
        GL46C.glBindVertexArray(target.vertexArrayObject);
        RenderSystem.enableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.blendEquation(GL46C.GL_FUNC_ADD);
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);

        prepareMatrices(target, deliverStack);

        GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, target.drawIndexBuffer(scene, target.indexBufferObject));
        if (light.glowing() && EntityOutlineMask.available(entityIn, scene)) {
            drawOutline(target, entityIn, scene);
        }
        MorphCenterOverlay.capture(modelHandle, scene, target.supportsPmxInteraction(), target.subMeshDataBuf,
                target.subMeshCount, target::effectiveMaterialAlpha, target.modelViewMatBuff, target.projMatBuff);
        if (ModelPartPicker.requested(modelHandle, scene)) {
            ModelPartPicker.draw(modelHandle, target.skinnedPositionsBuffer,
                    target.positionBufferObject,
                    target.skinnedUvBuffer > 0 ? target.skinnedUvBuffer : target.uv0BufferObject,
                    target.drawIndexBuffer(scene, target.indexBufferObject), target.indexElementSize, target.indexType,
                    target.mats, target.subMeshDataBuf, target.subMeshCount, target::effectiveMaterialAlpha,
                    target.modelViewMatBuff, target.projMatBuff);
        }
        if (SurfaceCutoutGuideOverlay.requested(entityIn, target.surfaceModelId(), scene)) {
            SurfaceCutoutGuideOverlay.capture(entityIn, target.surfaceModelId(), target.skinnedPositionsBuffer,
                    () -> target.positionBufferObject,
                    target.skinnedUvBuffer > 0 ? target.skinnedUvBuffer : target.uv0BufferObject,
                    target.drawIndexBuffer(scene, target.indexBufferObject), target.indexElementSize, target.indexType,
                    target.mats, target.subMeshDataBuf, target.subMeshCount, target::effectiveMaterialAlpha,
                    target.modelViewMatBuff, target.projMatBuff);
        }
        target.currentDeliverStack = deliverStack;

        SurfaceRain water = useToon || irisMaterial != null
                ? updateRain(target, entityIn, scene, entityPitch, glideRotation) : null;

        long drawTimer = RenderPerformanceProfiler.get().startTimer();
        try {
            if (useToon && GpuSkinningModelInstance.toonShaderCpu != null && GpuSkinningModelInstance.toonShaderCpu.isInitialized()) {
                renderToon(target, light, water, scene, entityIn);
            } else {
                renderNormal(target, minecraft, light, irisActive, irisMaterial, water, scene, entityIn);
            }
        } finally {
            SurfaceCanvasBindings.restore();
            RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_DRAW, drawTimer);
        }

        cleanupVertexAttributes(target);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, 0);
        GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, 0);
        GL46C.glBindVertexArray(0);
        RenderSystem.activeTexture(GL46C.GL_TEXTURE0);

        ShaderInstance currentShader = RenderSystem.getShader();
        if (currentShader != null) {
            currentShader.clear();
        }
        BufferUploader.reset();
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
    }

    static void renderOutline(GpuSkinningModelInstance target, Entity entity, PoseStack pose, RenderScene scene) {
        updateGpuStateIfDirty(target, target.nativeBackendPort(), target.nativeModelHandle(), entity, scene);
        prepareMatrices(target, pose);
        drawOutline(target, entity, scene);
    }

    private static void prepareMatrices(GpuSkinningModelInstance target, PoseStack pose) {
        target.modelViewMatBuff.clear();
        target.projMatBuff.clear();
        com.shiroha.mmdskin.player.render.InventoryRenderHelper.modelView(pose.last().pose()).get(target.modelViewMatBuff);
        RenderSystem.getProjectionMatrix().get(target.projMatBuff);
    }

    private static void drawOutline(GpuSkinningModelInstance target, Entity entity, RenderScene scene) {
        EntityOutlineMask.draw(entity, target.surfaceModelId(), target.skinnedPositionsBuffer, target.positionBufferObject,
                target.skinnedUvBuffer > 0 ? target.skinnedUvBuffer : target.uv0BufferObject,
                target.drawIndexBuffer(scene, target.indexBufferObject), target.indexElementSize, target.indexType,
                target.mats, target.subMeshDataBuf, target.subMeshCount, target::effectiveMaterialAlpha,
                target.modelViewMatBuff, target.projMatBuff);
    }

    private static SurfaceRain updateRain(GpuSkinningModelInstance target, Entity entity, RenderScene scene,
                                          float pitch, org.joml.Quaternionfc glideRotation) {
        if (scene == null || !scene.isWorldScene() || IrisCompat.isRenderingShadows()) return null;
        return target.surfaceRain.update(entity, target.surfaceModelId(), target.nativeBackendPort(), target.nativeModelHandle(),
                target.vertexCount, target.skinnedPositionsBuffer, target.skinnedNormalsBuffer,
                target.positionBufferObject, pitch, glideRotation, new SurfaceRain.OccluderMesh(
                        target.skinnedUvBuffer > 0 ? target.skinnedUvBuffer : target.uv0BufferObject,
                        target.indexBufferObject, target.indexElementSize, target.indexType, target.mats,
                        target.subMeshDataBuf, target.subMeshCount, target::effectiveMaterialAlpha,
                        () -> target.renderBounds(ShaderConstants.MAX_BONES,
                                target.cachedDispatchParams.morphCount())));
    }

    private static boolean initializeToonShaderIfNeeded(boolean required) {
        if (!required && !ConfigManager.isToonRenderingEnabled()) {
            return false;
        }
        if (GpuSkinningModelInstance.toonShaderCpu == null) {
            synchronized (GpuSkinningModelInstance.class) {
                if (GpuSkinningModelInstance.toonShaderCpu == null) {
                    ToonShaderCpu shader = new ToonShaderCpu();
                    if (!shader.init()) {
                        logger.warn("ToonShaderCpu initialization failed, falling back to standard shading");
                        return false;
                    }
                    GpuSkinningModelInstance.toonShaderCpu = shader;
                }
            }
        }
        return true;
    }

    private static boolean initializeClothShaderIfNeeded() {
        if (GpuSkinningModelInstance.clothComputeShader != null) {
            return GpuSkinningModelInstance.clothComputeShader.isInitialized();
        }
        if (GpuSkinningModelInstance.clothShaderInitAttempted) {
            return false;
        }
        synchronized (GpuSkinningModelInstance.class) {
            if (GpuSkinningModelInstance.clothComputeShader != null) {
                return GpuSkinningModelInstance.clothComputeShader.isInitialized();
            }
            if (GpuSkinningModelInstance.clothShaderInitAttempted) {
                return false;
            }
            GpuSkinningModelInstance.clothShaderInitAttempted = true;
            ClothComputeShader shader = new ClothComputeShader();
            if (!shader.init()) {
                logger.warn("ClothComputeShader initialization failed, falling back to standard anti-clipping");
                return false;
            }
            GpuSkinningModelInstance.clothComputeShader = shader;
            return true;
        }
    }

    private static void updateGpuStateIfDirty(GpuSkinningModelInstance target,
                                              NativeRenderBackendPort nativeBackend,
                                              long modelHandle,
                                              Entity entityIn,
                                              RenderScene scene) {
        long currentRevision = target.nativeUpdateRevisionValue();
        boolean pinchActive = com.shiroha.mmdskin.NativeFunc.GetInst().GetBodyPinchUniforms(modelHandle, target.pinchUniforms);
        boolean pinchChanged = pinchActive != target.lastPinchActive;
        if (pinchActive && !pinchChanged) {
            for (int i = 0; i < 16; i++) {
                if (Math.abs(target.pinchUniforms[i] - target.lastPinchUniforms[i]) > 1e-5f) {
                    pinchChanged = true;
                    break;
                }
            }
        }
        if (target.lastGpuUploadRevision == currentRevision && !pinchChanged) {
            return;
        }
        target.lastPinchActive = pinchActive;
        if (pinchActive) {
            System.arraycopy(target.pinchUniforms, 0, target.lastPinchUniforms, 0, 16);
        } else {
            java.util.Arrays.fill(target.lastPinchUniforms, 0f);
        }
        float[] activePinch = pinchActive ? target.pinchUniforms : null;

        long boneTimer = RenderPerformanceProfiler.get().startTimer();
        GpuSkinningModelUploader.uploadBoneMatrices(target);
        RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_BONE_UPLOAD, boneTimer);

        if (target.vertexMorphCount > 0 || target.uvMorphCount > 0) {
            long morphTimer = RenderPerformanceProfiler.get().startTimer();
            if (target.vertexMorphCount > 0) {
                GpuSkinningModelUploader.uploadMorphData(target);
            }
            if (target.uvMorphCount > 0) {
                GpuSkinningModelUploader.uploadUvMorphData(target);
            }
            RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_MORPH_UPLOAD, morphTimer);
        }

        if (target.materialMorphResultCountValue() > 0) {
            long materialMorphTimer = RenderPerformanceProfiler.get().startTimer();
            target.loadMaterialMorphResults();
            RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_MATERIAL_MORPH_FETCH, materialMorphTimer);
        }

        boolean meshClothRequested = target.meshClothThisFrame
                && !target.bodyPhysicsSuspended()
                && target.meshClothPreparedFrame == com.shiroha.mmdskin.render.policy.RenderPriorityService.get().currentFrameIndex()
                && scene != null && scene.isWorldScene() && !target.stagePhysicsSuspended()
                && entityIn == Minecraft.getInstance().player;
        boolean useMeshCloth = meshClothRequested && initializeClothShaderIfNeeded();

        int activeColliders = 0;
        if (!target.bodyPhysicsSuspended()) {
            activeColliders = useMeshCloth ? GpuSkinningModelUploader.uploadBodyCollidersOnly(target)
                    : GpuSkinningModelUploader.uploadAntiClippingColliders(target);
        }

        long computeTimer = RenderPerformanceProfiler.get().startTimer();
        GpuSkinningModelInstance.computeShader.dispatch(target.cachedDispatchParams, activeColliders, activePinch);
        if (useMeshCloth) {
            boolean solved = GpuSkinningModelInstance.clothComputeShader.dispatch(
                    target.clothState,
                    nativeBackend,
                    modelHandle,
                    target.skinnedPositionsBuffer,
                    target.skinnedNormalsBuffer,
                    target.colliderDataSSBO,
                    target.vertexColliderMasksSSBO,
                    activeColliders);
            if (!solved) {
                int fastColliders = GpuSkinningModelUploader.uploadAntiClippingColliders(target);
                GpuSkinningModelInstance.computeShader.dispatch(target.cachedDispatchParams, fastColliders, activePinch);
            }
        } else {
            target.clothState.markReset();
        }
        RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_COMPUTE_DISPATCH, computeTimer);

        long subMeshTimer = RenderPerformanceProfiler.get().startTimer();
        target.subMeshDataBuf.clear();
        nativeBackend.batchGetSubMeshData(modelHandle, target.subMeshDataBuf);
        RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_SUB_MESH_FETCH, subMeshTimer);

        target.lastGpuUploadRevision = currentRevision;
    }

    private static void cleanupVertexAttributes(GpuSkinningModelInstance target) {
        if (target.positionLocation != -1) GL46C.glDisableVertexAttribArray(target.positionLocation);
        if (target.normalLocation != -1) GL46C.glDisableVertexAttribArray(target.normalLocation);
        if (target.uv0Location != -1) GL46C.glDisableVertexAttribArray(target.uv0Location);
        if (target.uv1Location != -1) GL46C.glDisableVertexAttribArray(target.uv1Location);
        if (target.uv2Location != -1) GL46C.glDisableVertexAttribArray(target.uv2Location);
        if (target.colorLocation != -1) GL46C.glDisableVertexAttribArray(target.colorLocation);
        if (target.I_positionLocation != -1) GL46C.glDisableVertexAttribArray(target.I_positionLocation);
        if (target.I_normalLocation != -1) GL46C.glDisableVertexAttribArray(target.I_normalLocation);
        if (target.I_uv0Location != -1) GL46C.glDisableVertexAttribArray(target.I_uv0Location);
        if (target.I_uv2Location != -1) GL46C.glDisableVertexAttribArray(target.I_uv2Location);
        if (target.I_colorLocation != -1) GL46C.glDisableVertexAttribArray(target.I_colorLocation);
    }

    private static void renderNormal(GpuSkinningModelInstance target,
                                     Minecraft minecraft,
                                     LightingHelper.LightData light, boolean irisActive,
                                     IrisEntityMaterial irisMaterial, SurfaceRain water, RenderScene scene, Entity entity) {
        ShaderInstance shader = RenderSystem.getShader();
        if (shader == null) {
            logger.error("[GPU skinning] RenderSystem.getShader() returned null; skipping render");
            return;
        }
        target.shaderProgram = shader.getId();

        float colorFactor = irisActive ? 1.0f : light.intensity();
        float alpha = irisMaterial == null ? BodyInteractionScreen.localModelOpacity(entity, scene) : 1.0f;
        RenderSystem.setShaderColor(colorFactor, colorFactor, colorFactor, alpha);

        target.setUniforms(shader, target.currentDeliverStack);
        shader.apply();

        GL46C.glUseProgram(target.shaderProgram);
        target.updateLocation(target.shaderProgram);

        int blockBrightness = LightingHelper.computeBlockBrightness(irisMaterial == null ? light.fallbackBlockLight() : light.blockLight());
        int skyBrightness = LightingHelper.computeSkyBrightness(light.skyLight(), light.skyDarken(), irisActive);
        uploadLightBufferIfNeeded(target, blockBrightness, skyBrightness);

        if (target.uv2Location != -1) {
            GL46C.glEnableVertexAttribArray(target.uv2Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv2BufferObject);
            GL46C.glVertexAttribIPointer(target.uv2Location, 2, GL46C.GL_INT, 0, 0);
        }
        if (target.I_uv2Location != -1) {
            GL46C.glEnableVertexAttribArray(target.I_uv2Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv2BufferObject);
            GL46C.glVertexAttribIPointer(target.I_uv2Location, 2, GL46C.GL_INT, 0, 0);
        }
        if (target.colorLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.colorLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.colorBufferObject);
            GL46C.glVertexAttribPointer(target.colorLocation, 4, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.I_colorLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.I_colorLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.colorBufferObject);
            GL46C.glVertexAttribPointer(target.I_colorLocation, 4, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.positionLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.positionLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedPositionsBuffer);
            GL46C.glVertexAttribPointer(target.positionLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.normalLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.normalLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedNormalsBuffer);
            GL46C.glVertexAttribPointer(target.normalLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        int activeUvBuffer = target.skinnedUvBuffer > 0 ? target.skinnedUvBuffer : target.uv0BufferObject;
        if (target.uv0Location != -1) {
            GL46C.glEnableVertexAttribArray(target.uv0Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, activeUvBuffer);
            GL46C.glVertexAttribPointer(target.uv0Location, 2, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.uv1Location != -1) {
            GL46C.glEnableVertexAttribArray(target.uv1Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv1BufferObject);
            GL46C.glVertexAttribIPointer(target.uv1Location, 2, GL46C.GL_INT, 0, 0);
        }
        if (target.I_positionLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.I_positionLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedPositionsBuffer);
            GL46C.glVertexAttribPointer(target.I_positionLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.I_normalLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.I_normalLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedNormalsBuffer);
            GL46C.glVertexAttribPointer(target.I_normalLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.I_uv0Location != -1) {
            GL46C.glEnableVertexAttribArray(target.I_uv0Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, activeUvBuffer);
            GL46C.glVertexAttribPointer(target.I_uv0Location, 2, GL46C.GL_FLOAT, false, 0, 0);
        }

        IrisShadowCutouts shadowCutouts = IrisShadowCutouts.begin(
                shader, entity, target.surfaceModelId(), target.positionBufferObject);
        try {
            if (irisMaterial != null) {
                var cameraFade = ToonRenderHelper.cameraFadeParams(target, entity, scene, target.modelViewMatBuff,
                        ShaderConstants.MAX_BONES, Math.min(128, target.cachedDispatchParams.morphCount()));
                irisMaterial.selectSurfaceWeatherMasks(entity, target.surfaceModelId());
                irisMaterial.begin(target.modelViewMatBuff, target.projMatBuff, target.light0Direction,
                        target.positionBufferObject, water, cameraFade, target.nativeModelHandle(), target.nativeUpdateRevisionValue(), light.statusLight(), light.glowing());
            }
            drawAllSubMeshes(target, minecraft, irisMaterial, shadowCutouts, entity);
        } finally {
            if (irisMaterial != null) irisMaterial.end();
            if (shadowCutouts != null) shadowCutouts.end();
        }
    }

    private static void uploadLightBufferIfNeeded(GpuSkinningModelInstance target, int blockBrightness, int skyBrightness) {
        if (target.lastBlockBrightness == blockBrightness && target.lastSkyBrightness == skyBrightness) {
            return;
        }

        target.uv2Buffer.clear();
        long addr = MemoryUtil.memAddress(target.uv2Buffer);
        for (int i = 0; i < target.vertexCount; i++) {
            MemoryUtil.memPutInt(addr + (long) i * 8, blockBrightness);
            MemoryUtil.memPutInt(addr + (long) i * 8 + 4, skyBrightness);
        }
        target.uv2Buffer.position(target.vertexCount * 8);
        target.uv2Buffer.flip();
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv2BufferObject);
        GL46C.glBufferSubData(GL46C.GL_ARRAY_BUFFER, 0, target.uv2Buffer);
        target.lastBlockBrightness = blockBrightness;
        target.lastSkyBrightness = skyBrightness;
    }

    private static void renderToon(GpuSkinningModelInstance target, LightingHelper.LightData light, SurfaceRain water,
                                    RenderScene scene, Entity entity) {
        if (SurfaceCutoutApi.hasCutouts(entity, target.surfaceModelId()) || SurfaceErosionApi.has(entity, target.surfaceModelId())
                || SurfaceCanvasClient.hasCanvas(SurfaceCanvasClient.owner(entity), target.surfaceModelId()))
            target.surfaceRain.ensureReferenceBuffer(target.nativeBackendPort(), target.nativeModelHandle(),
                    target.vertexCount, target.positionBufferObject);
        GpuSkinningModelInstance.toonShaderCpu.selectSurfaceWeatherMasks(entity, target.surfaceModelId());
        boolean outline = !light.glowing() && ConfigManager.isToonRenderingEnabled()
                && GpuSkinningModelInstance.toonConfig.isOutlineEnabled();
        var mainTarget = Minecraft.getInstance().getMainRenderTarget();
        boolean multisampled = ToonMultisampleTarget.begin(mainTarget, outline, target, ShaderConstants.MAX_BONES,
                Math.min(128, target.cachedDispatchParams.morphCount()), target.mats,
                target.modelViewMatBuff, target.projMatBuff);
        var cameraFade = ToonRenderHelper.cameraFadeParams(target, entity, scene,
                target.modelViewMatBuff, ShaderConstants.MAX_BONES,
                Math.min(128, target.cachedDispatchParams.morphCount()));
        boolean drawn = false;
        boolean bloom = light.glowing() && ToonGlowBloom.begin(mainTarget, multisampled);
        try (var eyes = (target.hasEyesOverHair() || target.hasTranslucentBangs()) && !light.glowing()
                ? EyesOverHair.begin(scene, multisampled, target.nativeModelHandle(),
                    target.nativeUpdateRevisionValue(), target.modelViewMatBuff, target.hasTranslucentBangs()) : null) {
            renderToonMainPass(target, light, water, false, cameraFade, eyes, scene);
            if (outline) renderOutlinePass(target, cameraFade);
            renderToonMainPass(target, light, water, true, cameraFade, eyes, scene);
            drawn = true;
        } finally {
            try {
                if (bloom) ToonGlowBloom.finishMask(drawn);
            } finally {
                if (multisampled) ToonMultisampleTarget.end(mainTarget, drawn);
            }
            if (bloom && drawn) ToonGlowBloom.composite();
        }
        GL46C.glUseProgram(0);
    }

    private static void renderToonMainPass(GpuSkinningModelInstance target, LightingHelper.LightData light,
                                           SurfaceRain water, boolean translucent,
                                           ToonRenderHelper.CameraFadeParams cameraFade, EyesOverHair eyes, RenderScene scene) {
        GpuSkinningModelInstance.toonShaderCpu.useMain();
        int toonPosLoc = GpuSkinningModelInstance.toonShaderCpu.getPositionLocation();
        int toonNorLoc = GpuSkinningModelInstance.toonShaderCpu.getNormalLocation();
        int uvLoc = GpuSkinningModelInstance.toonShaderCpu.getUv0Location();

        if (toonPosLoc != -1) {
            GL46C.glEnableVertexAttribArray(toonPosLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedPositionsBuffer);
            GL46C.glVertexAttribPointer(toonPosLoc, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (toonNorLoc != -1) {
            GL46C.glEnableVertexAttribArray(toonNorLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedNormalsBuffer);
            GL46C.glVertexAttribPointer(toonNorLoc, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (uvLoc != -1) {
            GL46C.glEnableVertexAttribArray(uvLoc);
            int toonUvBuffer = target.skinnedUvBuffer > 0 ? target.skinnedUvBuffer : target.uv0BufferObject;
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, toonUvBuffer);
            GL46C.glVertexAttribPointer(uvLoc, 2, GL46C.GL_FLOAT, false, 0, 0);
        }

        GpuSkinningModelInstance.toonShaderCpu.setProjectionMatrix(target.projMatBuff);
        GpuSkinningModelInstance.toonShaderCpu.setModelViewMatrix(target.modelViewMatBuff);
        ToonRenderHelper.setupToonUniforms(GpuSkinningModelInstance.toonShaderCpu, light, target.light0Direction, scene);
        GpuSkinningModelInstance.toonShaderCpu.setEntityGlowing(light.glowing());
        ToonRenderHelper.setupFaceNormalMatrix(GpuSkinningModelInstance.toonShaderCpu, target.modelViewMatBuff, target.nativeModelHandle(), target.nativeUpdateRevisionValue());
        GpuSkinningModelInstance.toonShaderCpu.setCameraFadeParams(
                cameraFade.nearStart(), cameraFade.nearEnd(), cameraFade.entityAlpha());

        ToonRenderHelper.bindSphereUv(target.sphereUvBuffer);
        GpuSkinningModelInstance.toonShaderCpu.bindSurfaceRain(water);
        GpuSkinningModelInstance.toonShaderCpu.bindRainReference(target.surfaceRain.referenceBuffer());
        ToonRenderHelper.drawMaterials(GpuSkinningModelInstance.toonShaderCpu, target.mats, target.subMeshDataBuf,
                target.subMeshCount, target.indexElementSize, target.indexType, target::effectiveMaterialAlpha, translucent, eyes);
        GL46C.glDisableVertexAttribArray(3);
        GL46C.glDisableVertexAttribArray(5);
        GL46C.glDisableVertexAttribArray(4);

        if (toonPosLoc != -1) GL46C.glDisableVertexAttribArray(toonPosLoc);
        if (toonNorLoc != -1) GL46C.glDisableVertexAttribArray(toonNorLoc);
        if (uvLoc != -1) GL46C.glDisableVertexAttribArray(uvLoc);

    }

    private static void renderOutlinePass(GpuSkinningModelInstance target,
                                          ToonRenderHelper.CameraFadeParams cameraFade) {
        GpuSkinningModelInstance.toonShaderCpu.useOutline();

        int posLoc = GpuSkinningModelInstance.toonShaderCpu.getOutlinePositionLocation();
        int norLoc = GpuSkinningModelInstance.toonShaderCpu.getOutlineNormalLocation();
        int uvLoc = GpuSkinningModelInstance.toonShaderCpu.getOutlineUv0Location();
        int outlineUvBuffer = target.skinnedUvBuffer > 0 ? target.skinnedUvBuffer : target.uv0BufferObject;

        if (posLoc != -1) {
            GL46C.glEnableVertexAttribArray(posLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedPositionsBuffer);
            GL46C.glVertexAttribPointer(posLoc, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (norLoc != -1) {
            GL46C.glEnableVertexAttribArray(norLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedNormalsBuffer);
            GL46C.glVertexAttribPointer(norLoc, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (uvLoc != -1) {
            GL46C.glEnableVertexAttribArray(uvLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, outlineUvBuffer);
            GL46C.glVertexAttribPointer(uvLoc, 2, GL46C.GL_FLOAT, false, 0, 0);
        }

        GpuSkinningModelInstance.toonShaderCpu.setOutlineProjectionMatrix(target.projMatBuff);
        GpuSkinningModelInstance.toonShaderCpu.setOutlineModelViewMatrix(target.modelViewMatBuff);
        ToonRenderHelper.setupOutlineUniforms(GpuSkinningModelInstance.toonShaderCpu);
        GpuSkinningModelInstance.toonShaderCpu.bindOutlineRainReference(target.surfaceRain.referenceBuffer());
        GpuSkinningModelInstance.toonShaderCpu.setOutlineCameraFadeParams(
                cameraFade.nearStart(), cameraFade.nearEnd(), cameraFade.entityAlpha());
        RenderSystem.depthMask(false);
        GL46C.glCullFace(GL46C.GL_FRONT);
        RenderSystem.enableCull();
        try {
            ToonRenderHelper.drawOutlines(GpuSkinningModelInstance.toonShaderCpu, target.mats, target.subMeshDataBuf,
                    target.subMeshCount, target.indexElementSize, target.indexType, target::effectiveMaterialAlpha);
        } finally {
            GL46C.glDisableVertexAttribArray(5);
            GL46C.glCullFace(GL46C.GL_BACK);
            RenderSystem.depthMask(true);
        }


        if (posLoc != -1) GL46C.glDisableVertexAttribArray(posLoc);
        if (norLoc != -1) GL46C.glDisableVertexAttribArray(norLoc);
        if (uvLoc != -1) GL46C.glDisableVertexAttribArray(uvLoc);
    }

    private static void drawAllSubMeshes(GpuSkinningModelInstance target, Minecraft minecraft, IrisEntityMaterial irisMaterial,
                                      IrisShadowCutouts shadowCutouts, Entity entity) {
        int missingTextureId = minecraft.getTextureManager()
                .getTexture(TextureManager.INTENTIONAL_MISSING_TEXTURE)
                .getId();
        SubMeshDrawHelper.TextureResolver textures =
                id -> target.mats[id].tex == 0 ? missingTextureId : target.mats[id].tex;
        if (irisMaterial != null) {
            irisMaterial.drawOutline(target.mats, target.subMeshDataBuf, target.subMeshCount,
                    target.indexElementSize, target.indexType, textures, target::effectiveMaterialAlpha);
        }
        if (irisMaterial != null) {
            SubMeshDrawHelper.MaterialBinder binder = (id, alpha) -> {
                irisMaterial.bindMaterial(target.mats[id], alpha);
                SurfaceCanvasBindings.bind(SurfaceCanvasClient.owner(entity), target.surfaceModelId(), target.mats[id].name,
                        irisMaterial.canvasTextureUnit(), irisMaterial.canvasSamplerLocation(), irisMaterial.canvasFlagsLocation(),
                        irisMaterial.decalUniforms());
            };
            SubMeshDrawHelper.drawFaceLayers(target.mats, target.subMeshDataBuf, target.subMeshCount,
                    target.indexElementSize, target.indexType, textures, target::effectiveMaterialAlpha, binder, null, binder);
            return;
        }
        SubMeshDrawHelper.draw(
                target.subMeshDataBuf,
                target.subMeshCount,
                target.indexElementSize,
                target.indexType,
                textures,
                target::effectiveMaterialAlpha,
                shadowCutouts == null ? null : (id, alpha) -> shadowCutouts.bind(target.mats[id].name));
    }

}
