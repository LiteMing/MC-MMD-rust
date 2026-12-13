package com.shiroha.mmdskin.render.backend.opengl;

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
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.shader.IrisEntityMaterial;
import com.shiroha.mmdskin.render.shader.IrisShadowCutouts;
import com.shiroha.mmdskin.render.shader.ToonShaderCpu;
import com.shiroha.mmdskin.render.shader.SurfaceRain;
import com.shiroha.mmdskin.render.shader.SurfaceCanvasClient;
import com.shiroha.mmdskin.render.shader.SurfaceCanvasBindings;
import com.shiroha.mmdskin.render.shader.ToonRenderHelper;
import com.shiroha.mmdskin.render.shader.EyesOverHair;
import com.shiroha.mmdskin.render.shader.ToonMultisampleTarget;
import com.shiroha.mmdskin.render.shader.ToonGlowBloom;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.render.pipeline.LightingHelper;
import com.shiroha.mmdskin.render.pipeline.RenderPerformanceProfiler;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.world.entity.Entity;
import java.nio.ByteBuffer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;

final class OpenGlModelRenderer {
    private static final Logger logger = LogManager.getLogger();

    private OpenGlModelRenderer() {
    }

    static void render(OpenGlModelInstance target, Entity entityIn, float entityYaw, float entityPitch,
                       PoseStack deliverStack, int packedLight, RenderScene scene, org.joml.Quaternionfc glideRotation) {
        Minecraft minecraft = Minecraft.getInstance();
        LightingHelper.LightData light = LightingHelper.sampleLight(entityIn, minecraft, packedLight, scene != null && scene.isWorldScene());
        var workingQuat = target.workingQuaternion();

        target.light0Direction.set(1.0f, 0.75f, 0.0f).normalize();
        target.light1Direction.set(-1.0f, 0.75f, 0.0f).normalize();
        float yawRad = entityYaw * ((float) Math.PI / 180F);
        target.light0Direction.rotate(workingQuat.identity().rotateY(yawRad));
        target.light1Direction.rotate(workingQuat.identity().rotateY(yawRad));

        prepareMaterials(target);

        boolean hasCanvas = SurfaceCanvasClient.hasCanvas(SurfaceCanvasClient.owner(entityIn), target.surfaceModelId());
        if (scene != RenderScene.ITEM && !IrisCompat.isRenderingShadows() && hasCanvas) {
            int reference = target.surfaceRain.ensureReferenceBuffer(target.nativeBackendPort(), target.nativeModelHandle(), target.vertexCount, 0);
            java.util.ArrayList<com.shiroha.mmdskin.render.material.SubMeshSpan> spans = new java.util.ArrayList<>();
            for (int i = 0; i < target.subMeshCount; i++) {
                int base = i * 20;
                spans.add(new com.shiroha.mmdskin.render.material.SubMeshSpan(target.subMeshDataBuf.getInt(base),
                        target.subMeshDataBuf.getInt(base + 4), target.subMeshDataBuf.getInt(base + 8)));
            }
            // One flush allocates and updates every material's canvas; it used to run once per material.
            SurfaceCanvasClient.flush(SurfaceCanvasClient.owner(entityIn), target.surfaceModelId(), reference, target.texcoordBufferObject,
                    target.indexBufferObject, target.indexType, target.indexElementSize, spans, target.mats,
                    entityIn.level().getGameTime());
        }
        boolean useToon = !IrisCompat.isIrisShaderActive() && initializeToonShaderIfNeeded(hasCanvas || light.glowing()
                || com.shiroha.mmdskin.api.SurfaceWeatherMaskApi.hasWater(entityIn, target.surfaceModelId())
                || SurfaceErosionApi.has(entityIn, target.surfaceModelId())
                || SurfaceCutoutApi.hasCutouts(entityIn, target.surfaceModelId()));
        if (useToon) {
            long drawTimer = RenderPerformanceProfiler.get().startTimer();
            try {
                renderToon(target, light, deliverStack, scene, entityIn, entityPitch, glideRotation);
            } finally {
                SurfaceCanvasBindings.restore();
                RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_DRAW, drawTimer);
            }
            return;
        }

        long drawTimer = RenderPerformanceProfiler.get().startTimer();
        try {
            renderStandard(target, minecraft, light, deliverStack, entityIn, scene, entityPitch, glideRotation);
        } finally {
            SurfaceCanvasBindings.restore();
            RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_DRAW, drawTimer);
        }
    }

    static void renderOutline(OpenGlModelInstance target, Entity entity, PoseStack pose, RenderScene scene) {
        prepareMaterials(target);
        int previousBuffer = GL46C.glGetInteger(GL46C.GL_ARRAY_BUFFER_BINDING);
        try {
            uploadGeometryIfNeeded(target, false);
        } finally {
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, previousBuffer);
        }
        prepareMatrices(target, pose);
        drawOutline(target, scene, entity);
    }

    private static void prepareMaterials(OpenGlModelInstance target) {
        long materialMorphTimer = RenderPerformanceProfiler.get().startTimer();
        target.loadMaterialMorphResults();
        RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_MATERIAL_MORPH_FETCH, materialMorphTimer);

        long subMeshTimer = RenderPerformanceProfiler.get().startTimer();
        target.subMeshDataBuf.clear();
        target.nativeBackendPort().batchGetSubMeshData(target.nativeModelHandle(), target.subMeshDataBuf);
        RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_SUB_MESH_FETCH, subMeshTimer);
    }

    private static void drawOutline(OpenGlModelInstance target, RenderScene scene, Entity entity) {
        int reference = !SurfaceCutoutApi.hasCutouts(entity, target.surfaceModelId()) && !SurfaceErosionApi.has(entity, target.surfaceModelId()) ? 0
                : target.surfaceRain.ensureReferenceBuffer(
                        target.nativeBackendPort(), target.nativeModelHandle(), target.vertexCount, 0);
        EntityOutlineMask.draw(entity, target.surfaceModelId(), target.vertexBufferObject, reference, target.texcoordBufferObject,
                target.drawIndexBuffer(scene, target.indexBufferObject), target.indexElementSize, target.indexType,
                target.mats, target.subMeshDataBuf, target.subMeshCount, target::effectiveMaterialAlpha,
                target.modelViewMatBuff, target.projMatBuff);
    }

    private static void drawWorldMasks(OpenGlModelInstance target, RenderScene scene, Entity entity, boolean glowing) {
        MorphCenterOverlay.capture(target.nativeModelHandle(), scene, target.supportsPmxInteraction(),
                target.subMeshDataBuf, target.subMeshCount, target::effectiveMaterialAlpha, target.modelViewMatBuff, target.projMatBuff);
        if (glowing && EntityOutlineMask.available(entity, scene)) {
            drawOutline(target, scene, entity);
        }
        if (ModelPartPicker.requested(target.nativeModelHandle(), scene)) {
            ModelPartPicker.draw(target.nativeModelHandle(), target.vertexBufferObject,
                    target.surfaceRain.ensureReferenceBuffer(target.nativeBackendPort(), target.nativeModelHandle(), target.vertexCount, 0), target.texcoordBufferObject,
                    target.drawIndexBuffer(scene, target.indexBufferObject), target.indexElementSize, target.indexType,
                    target.mats, target.subMeshDataBuf, target.subMeshCount, target::effectiveMaterialAlpha,
                    target.modelViewMatBuff, target.projMatBuff);
        }
        if (SurfaceCutoutGuideOverlay.requested(entity, target.surfaceModelId(), scene)) {
            SurfaceCutoutGuideOverlay.capture(entity, target.surfaceModelId(), target.vertexBufferObject,
                    () -> target.surfaceRain.ensureReferenceBuffer(target.nativeBackendPort(), target.nativeModelHandle(), target.vertexCount, 0),
                    target.texcoordBufferObject, target.drawIndexBuffer(scene, target.indexBufferObject),
                    target.indexElementSize, target.indexType, target.mats, target.subMeshDataBuf, target.subMeshCount,
                    target::effectiveMaterialAlpha, target.modelViewMatBuff, target.projMatBuff);
        }
    }

    private static boolean initializeToonShaderIfNeeded(boolean required) {
        if (!required && !ConfigManager.isToonRenderingEnabled()) {
            return false;
        }

        if (OpenGlModelInstance.toonShaderCpu == null) {
            synchronized (OpenGlModelInstance.class) {
                if (OpenGlModelInstance.toonShaderCpu == null) {
                    ToonShaderCpu shader = new ToonShaderCpu();
                    if (!shader.init()) {
                        logger.warn("ToonShaderCpu 初始化失败");
                        return false;
                    }
                    OpenGlModelInstance.toonShaderCpu = shader;
                }
            }
        }

        return OpenGlModelInstance.toonShaderCpu.isInitialized();
    }

    private static void renderStandard(OpenGlModelInstance target, Minecraft minecraft,
                                       LightingHelper.LightData light, PoseStack deliverStack, Entity entity,
                                       RenderScene scene, float pitch, org.joml.Quaternionfc glideRotation) {
        boolean irisActive = IrisCompat.isIrisShaderActive();
        float colorFactor = irisActive ? 1.0f : light.intensity();
        ShaderInstance shader = RenderSystem.getShader();
        IrisEntityMaterial irisMaterial = irisActive && !IrisCompat.isRenderingShadows() && shader != null
                && ClientRenderRuntime.get().renderBackendRegistry().shaderPipelineMode() == 0
                ? IrisEntityMaterial.forShader(shader) : null;
        float alpha = irisMaterial == null ? BodyInteractionScreen.localModelOpacity(entity, scene) : 1.0f;
        RenderSystem.setShaderColor(colorFactor, colorFactor, colorFactor, alpha);

        if (!bindActiveShader(target, deliverStack)) {
            RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
            return;
        }

        target.updateLocation(target.shaderProgram);

        BufferUploader.reset();
        GL46C.glBindVertexArray(target.vertexArrayObject);
        RenderSystem.enableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.blendEquation(GL46C.GL_FUNC_ADD);
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);

        int blockLight = irisMaterial == null ? light.fallbackBlockLight() : light.blockLight();
        uploadDynamicBuffers(target, blockLight, light.skyLight(), light.skyDarken(), irisActive);
        uploadMatrixUniforms(target, deliverStack);
        bindStandardAttributes(target, scene);
        drawWorldMasks(target, scene, entity, light.glowing());
        bindCustomShaderAttributes(target);
        bindIrisAttributes(target);
        IrisShadowCutouts shadowCutouts = null;
        if (irisActive && IrisCompat.isRenderingShadows() && shader != null && target.shaderProgram == shader.getId()
                && (SurfaceCutoutApi.hasCutouts(entity, target.surfaceModelId()) || SurfaceErosionApi.has(entity, target.surfaceModelId()))) {
            int reference = target.surfaceRain.ensureReferenceBuffer(
                    target.nativeBackendPort(), target.nativeModelHandle(), target.vertexCount, 0);
            shadowCutouts = IrisShadowCutouts.begin(shader, entity, target.surfaceModelId(), reference);
        }
        try {
            if (irisMaterial != null) {
                ToonRenderHelper.resolveNeckFaceBlend(target, target.nativeBackendPort(), target.nativeModelHandle(),
                        target.vertexCount, target.mats, target.subMeshDataBuf, target.subMeshCount, target.surfaceRain);
                SurfaceRain water = updateRain(target, entity, scene, pitch, glideRotation);
                var cameraFade = ToonRenderHelper.cameraFadeParams(target, entity, scene, target.modelViewMatBuff, 0, 0);
                if (SurfaceCutoutApi.hasCutouts(entity, target.surfaceModelId()) || SurfaceErosionApi.has(entity, target.surfaceModelId())
                || SurfaceCanvasClient.hasCanvas(SurfaceCanvasClient.owner(entity), target.surfaceModelId()))
                    target.surfaceRain.ensureReferenceBuffer(target.nativeBackendPort(), target.nativeModelHandle(), target.vertexCount, 0);
                irisMaterial.selectSurfaceWeatherMasks(entity, target.surfaceModelId());
                irisMaterial.begin(target.modelViewMatBuff, target.projMatBuff, target.light0Direction,
                        target.surfaceRain.referenceBuffer(), water, cameraFade, target.nativeModelHandle(), target.getNativeUpdateRevision(), light.statusLight(), light.glowing());
            }
            drawSubMeshes(target, minecraft, irisMaterial, shadowCutouts, entity);
        } finally {
            if (irisMaterial != null) irisMaterial.end();
            if (shadowCutouts != null) shadowCutouts.end();
            clearStandardRenderState(target);
        }
    }

    private static boolean bindActiveShader(OpenGlModelInstance target, PoseStack deliverStack) {
        int shaderPipelineMode = ClientRenderRuntime.get().renderBackendRegistry().shaderPipelineMode();
        if (shaderPipelineMode == 0) {
            ShaderInstance mcShader = RenderSystem.getShader();
            if (mcShader == null) {
                return false;
            }
            target.shaderProgram = mcShader.getId();
            target.setUniforms(mcShader, deliverStack);
            mcShader.apply();
            return true;
        }

        if (shaderPipelineMode == 1) {
            target.shaderProgram = OpenGlModelInstance.MMDShaderProgram;
            GlStateManager._glUseProgram(target.shaderProgram);
            return true;
        }

        return false;
    }

    private static void uploadDynamicBuffers(OpenGlModelInstance target, int blockLight, int skyLight,
                                             float skyDarken, boolean irisActive) {
        uploadGeometryIfNeeded(target, true);
        int blockBrightness = LightingHelper.computeBlockBrightness(blockLight);
        int skyBrightness = LightingHelper.computeSkyBrightness(skyLight, skyDarken, irisActive);
        uploadLightBufferIfNeeded(target, blockBrightness, skyBrightness);
    }

    private static void uploadGeometryIfNeeded(OpenGlModelInstance target, boolean orphan) {
        long currentRevision = target.nativeUpdateRevisionValue();
        if (target.lastPositionRevision != currentRevision) {
            var nativeBackend = target.nativeBackendPort();
            long modelHandle = target.nativeModelHandle();
            int posAndNorSize = target.vertexCount * 12;

            long posData = nativeBackend.getPositionDataAddress(modelHandle);
            nativeBackend.copyNativeDataToBuffer(target.posBuffer, posData, posAndNorSize);
            uploadGeometryBuffer(target.vertexBufferObject, target.posBuffer, posAndNorSize, orphan);

            long normalData = nativeBackend.getNormalDataAddress(modelHandle);
            nativeBackend.copyNativeDataToBuffer(target.norBuffer, normalData, posAndNorSize);
            uploadGeometryBuffer(target.normalBufferObject, target.norBuffer, posAndNorSize, orphan);

            if (target.hasUvMorph) {
                int uv0Size = target.vertexCount * 8;
                long uv0Data = nativeBackend.getUvDataAddress(modelHandle);
                nativeBackend.copyNativeDataToBuffer(target.uv0Buffer, uv0Data, uv0Size);
                uploadGeometryBuffer(target.texcoordBufferObject, target.uv0Buffer, uv0Size, orphan);
            }

            target.lastPositionRevision = currentRevision;
        }

    }

    private static void uploadGeometryBuffer(int buffer, ByteBuffer data, int bytes, boolean orphan) {
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, buffer);
        // Orphan the old store when requested to avoid stalls on previous-frame draws.
        if (orphan) GL46C.glBufferData(GL46C.GL_ARRAY_BUFFER, (long) bytes, GL46C.GL_STREAM_DRAW);
        GL46C.glBufferSubData(GL46C.GL_ARRAY_BUFFER, 0, data);
    }

    private static void uploadLightBufferIfNeeded(OpenGlModelInstance target, int blockBrightness, int skyBrightness) {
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
        GL46C.glBufferData(GL46C.GL_ARRAY_BUFFER, (long) target.vertexCount * 8L, GL46C.GL_STREAM_DRAW);
        GL46C.glBufferSubData(GL46C.GL_ARRAY_BUFFER, 0, target.uv2Buffer);
        target.lastBlockBrightness = blockBrightness;
        target.lastSkyBrightness = skyBrightness;
    }

    private static void prepareMatrices(OpenGlModelInstance target, PoseStack deliverStack) {
        target.modelViewMatBuff.clear();
        target.projMatBuff.clear();
        com.shiroha.mmdskin.player.render.InventoryRenderHelper.modelView(deliverStack.last().pose()).get(target.modelViewMatBuff);
        RenderSystem.getProjectionMatrix().get(target.projMatBuff);
    }

    private static void uploadMatrixUniforms(OpenGlModelInstance target, PoseStack deliverStack) {
        prepareMatrices(target, deliverStack);
        if (ClientRenderRuntime.get().renderBackendRegistry().shaderPipelineMode() != 1) {
            return;
        }

        RenderSystem.glUniformMatrix4(target.modelViewLocation, false, target.modelViewMatBuff);
        RenderSystem.glUniformMatrix4(target.projMatLocation, false, target.projMatBuff);

        if (target.light0Location != -1) {
            target.light0Buff.clear();
            target.light0Buff.put(target.light0Direction.x);
            target.light0Buff.put(target.light0Direction.y);
            target.light0Buff.put(target.light0Direction.z);
            target.light0Buff.flip();
            RenderSystem.glUniform3(target.light0Location, target.light0Buff);
        }
        if (target.light1Location != -1) {
            target.light1Buff.clear();
            target.light1Buff.put(target.light1Direction.x);
            target.light1Buff.put(target.light1Direction.y);
            target.light1Buff.put(target.light1Direction.z);
            target.light1Buff.flip();
            RenderSystem.glUniform3(target.light1Location, target.light1Buff);
        }
        if (target.sampler0Location != -1) {
            GL46C.glUniform1i(target.sampler0Location, 0);
        }
        if (target.sampler1Location != -1) {
            RenderSystem.activeTexture(GL46C.GL_TEXTURE1);
            RenderSystem.bindTexture(target.lightMapMaterial.tex);
            GL46C.glUniform1i(target.sampler1Location, 1);
        }
        if (target.sampler2Location != -1) {
            RenderSystem.activeTexture(GL46C.GL_TEXTURE2);
            RenderSystem.bindTexture(target.lightMapMaterial.tex);
            GL46C.glUniform1i(target.sampler2Location, 2);
        }
    }

    private static void bindStandardAttributes(OpenGlModelInstance target, RenderScene scene) {
        if (target.uv2Location != -1) {
            GL46C.glEnableVertexAttribArray(target.uv2Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv2BufferObject);
            GL46C.glVertexAttribIPointer(target.uv2Location, 2, GL46C.GL_INT, 0, 0);
        }
        if (target.colorLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.colorLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.colorBufferObject);
            GL46C.glVertexAttribPointer(target.colorLocation, 4, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.positionLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.positionLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.vertexBufferObject);
            GL46C.glVertexAttribPointer(target.positionLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.normalLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.normalLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.normalBufferObject);
            GL46C.glVertexAttribPointer(target.normalLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.uv0Location != -1) {
            GL46C.glEnableVertexAttribArray(target.uv0Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.texcoordBufferObject);
            GL46C.glVertexAttribPointer(target.uv0Location, 2, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.uv1Location != -1) {
            GL46C.glEnableVertexAttribArray(target.uv1Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv1BufferObject);
            GL46C.glVertexAttribIPointer(target.uv1Location, 2, GL46C.GL_INT, 0, 0);
        }

        GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, target.drawIndexBuffer(scene, target.indexBufferObject));
    }

    private static void bindCustomShaderAttributes(OpenGlModelInstance target) {
        if (target.K_uv2Location != -1) {
            GL46C.glEnableVertexAttribArray(target.K_uv2Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv2BufferObject);
            GL46C.glVertexAttribIPointer(target.K_uv2Location, 2, GL46C.GL_INT, 0, 0);
        }
        if (target.K_positionLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.K_positionLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.vertexBufferObject);
            GL46C.glVertexAttribPointer(target.K_positionLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.K_normalLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.K_normalLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.normalBufferObject);
            GL46C.glVertexAttribPointer(target.K_normalLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.K_uv0Location != -1) {
            GL46C.glEnableVertexAttribArray(target.K_uv0Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.texcoordBufferObject);
            GL46C.glVertexAttribPointer(target.K_uv0Location, 2, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.K_projMatLocation != -1) {
            target.projMatBuff.position(0);
            RenderSystem.glUniformMatrix4(target.K_projMatLocation, false, target.projMatBuff);
        }
        if (target.K_modelViewLocation != -1) {
            target.modelViewMatBuff.position(0);
            RenderSystem.glUniformMatrix4(target.K_modelViewLocation, false, target.modelViewMatBuff);
        }
        if (target.K_sampler0Location != -1) {
            GL46C.glUniform1i(target.K_sampler0Location, 0);
        }
        if (target.K_sampler2Location != -1) {
            RenderSystem.activeTexture(GL46C.GL_TEXTURE2);
            RenderSystem.bindTexture(target.lightMapMaterial.tex);
            GL46C.glUniform1i(target.K_sampler2Location, 2);
        }
        if (target.KAIMyLocationV != -1) {
            GL46C.glUniform1i(target.KAIMyLocationV, 1);
        }
        if (target.KAIMyLocationF != -1) {
            GL46C.glUniform1i(target.KAIMyLocationF, 1);
        }
    }

    private static void bindIrisAttributes(OpenGlModelInstance target) {
        if (target.I_uv2Location != -1) {
            GL46C.glEnableVertexAttribArray(target.I_uv2Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv2BufferObject);
            GL46C.glVertexAttribIPointer(target.I_uv2Location, 2, GL46C.GL_INT, 0, 0);
        }
        if (target.I_colorLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.I_colorLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.colorBufferObject);
            GL46C.glVertexAttribPointer(target.I_colorLocation, 4, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.I_positionLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.I_positionLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.vertexBufferObject);
            GL46C.glVertexAttribPointer(target.I_positionLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.I_normalLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.I_normalLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.normalBufferObject);
            GL46C.glVertexAttribPointer(target.I_normalLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.I_uv0Location != -1) {
            GL46C.glEnableVertexAttribArray(target.I_uv0Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.texcoordBufferObject);
            GL46C.glVertexAttribPointer(target.I_uv0Location, 2, GL46C.GL_FLOAT, false, 0, 0);
        }
    }

    private static void drawSubMeshes(OpenGlModelInstance target, Minecraft minecraft, IrisEntityMaterial irisMaterial,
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

    private static void clearStandardRenderState(OpenGlModelInstance target) {
        if (target.KAIMyLocationV != -1) GL46C.glUniform1i(target.KAIMyLocationV, 0);
        if (target.KAIMyLocationF != -1) GL46C.glUniform1i(target.KAIMyLocationF, 0);

        if (target.positionLocation != -1) GL46C.glDisableVertexAttribArray(target.positionLocation);
        if (target.normalLocation != -1) GL46C.glDisableVertexAttribArray(target.normalLocation);
        if (target.uv0Location != -1) GL46C.glDisableVertexAttribArray(target.uv0Location);
        if (target.uv1Location != -1) GL46C.glDisableVertexAttribArray(target.uv1Location);
        if (target.uv2Location != -1) GL46C.glDisableVertexAttribArray(target.uv2Location);
        if (target.colorLocation != -1) GL46C.glDisableVertexAttribArray(target.colorLocation);
        if (target.K_positionLocation != -1) GL46C.glDisableVertexAttribArray(target.K_positionLocation);
        if (target.K_normalLocation != -1) GL46C.glDisableVertexAttribArray(target.K_normalLocation);
        if (target.K_uv0Location != -1) GL46C.glDisableVertexAttribArray(target.K_uv0Location);
        if (target.K_uv2Location != -1) GL46C.glDisableVertexAttribArray(target.K_uv2Location);
        if (target.I_positionLocation != -1) GL46C.glDisableVertexAttribArray(target.I_positionLocation);
        if (target.I_normalLocation != -1) GL46C.glDisableVertexAttribArray(target.I_normalLocation);
        if (target.I_uv0Location != -1) GL46C.glDisableVertexAttribArray(target.I_uv0Location);
        if (target.I_uv2Location != -1) GL46C.glDisableVertexAttribArray(target.I_uv2Location);
        if (target.I_colorLocation != -1) GL46C.glDisableVertexAttribArray(target.I_colorLocation);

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

    private static void renderToon(OpenGlModelInstance target, LightingHelper.LightData light, PoseStack deliverStack,
                                   RenderScene scene, Entity entity, float pitch, org.joml.Quaternionfc glideRotation) {
        BufferUploader.reset();
        GL46C.glBindVertexArray(target.vertexArrayObject);
        RenderSystem.enableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.blendEquation(GL46C.GL_FUNC_ADD);
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);

        uploadGeometryIfNeeded(target, false);
        prepareMatrices(target, deliverStack);
        GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, target.drawIndexBuffer(scene, target.indexBufferObject));

        drawWorldMasks(target, scene, entity, light.glowing());
        ToonRenderHelper.resolveNeckFaceBlend(target, target.nativeBackendPort(), target.nativeModelHandle(),
                target.vertexCount, target.mats, target.subMeshDataBuf, target.subMeshCount, target.surfaceRain);
        SurfaceRain water = updateRain(target, entity, scene, pitch, glideRotation);
        if (SurfaceCutoutApi.hasCutouts(entity, target.surfaceModelId()) || SurfaceErosionApi.has(entity, target.surfaceModelId())
                || SurfaceCanvasClient.hasCanvas(SurfaceCanvasClient.owner(entity), target.surfaceModelId()))
            target.surfaceRain.ensureReferenceBuffer(target.nativeBackendPort(), target.nativeModelHandle(), target.vertexCount, 0);
        OpenGlModelInstance.toonShaderCpu.selectSurfaceWeatherMasks(entity, target.surfaceModelId());
        boolean outline = !light.glowing() && ConfigManager.isToonRenderingEnabled()
                && OpenGlModelInstance.toonConfig.isOutlineEnabled();
        var mainTarget = Minecraft.getInstance().getMainRenderTarget();
        boolean multisampled = ToonMultisampleTarget.begin(mainTarget, outline, target, 0, 0, target.mats,
                target.modelViewMatBuff, target.projMatBuff);
        var cameraFade = ToonRenderHelper.cameraFadeParams(target, entity, scene,
                target.modelViewMatBuff, 0, 0);
        boolean drawn = false;
        boolean bloom = light.glowing() && ToonGlowBloom.begin(mainTarget, multisampled);
        try (var eyes = (target.hasEyesOverHair() || target.hasTranslucentBangs()) && !light.glowing()
                ? EyesOverHair.begin(scene, multisampled, target.nativeModelHandle(),
                    target.getNativeUpdateRevision(), target.modelViewMatBuff, target.hasTranslucentBangs()) : null) {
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

        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, 0);
        GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, 0);
        GL46C.glBindVertexArray(0);
        GL46C.glUseProgram(0);
        RenderSystem.activeTexture(GL46C.GL_TEXTURE0);
        BufferUploader.reset();
    }

    private static SurfaceRain updateRain(OpenGlModelInstance target, Entity entity, RenderScene scene,
                                          float pitch, org.joml.Quaternionfc glideRotation) {
        if (scene == null || !scene.isWorldScene() || IrisCompat.isRenderingShadows()) return null;
        return target.surfaceRain.update(entity, target.surfaceModelId(), target.nativeBackendPort(), target.nativeModelHandle(), target.vertexCount,
                target.vertexBufferObject, target.normalBufferObject, 0, pitch, glideRotation,
                new SurfaceRain.OccluderMesh(target.texcoordBufferObject, target.indexBufferObject,
                        target.indexElementSize, target.indexType, target.mats, target.subMeshDataBuf,
                        target.subMeshCount, target::effectiveMaterialAlpha, () -> target.renderBounds(0, 0)));
    }

    private static void renderOutlinePass(OpenGlModelInstance target,
                                          ToonRenderHelper.CameraFadeParams cameraFade) {
        OpenGlModelInstance.toonShaderCpu.useOutline();
        int posLoc = OpenGlModelInstance.toonShaderCpu.getOutlinePositionLocation();
        int norLoc = OpenGlModelInstance.toonShaderCpu.getOutlineNormalLocation();
        int uvLoc = OpenGlModelInstance.toonShaderCpu.getOutlineUv0Location();

        if (posLoc != -1) {
            GL46C.glEnableVertexAttribArray(posLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.vertexBufferObject);
            GL46C.glVertexAttribPointer(posLoc, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (norLoc != -1) {
            GL46C.glEnableVertexAttribArray(norLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.normalBufferObject);
            GL46C.glVertexAttribPointer(norLoc, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (uvLoc != -1) {
            GL46C.glEnableVertexAttribArray(uvLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.texcoordBufferObject);
            GL46C.glVertexAttribPointer(uvLoc, 2, GL46C.GL_FLOAT, false, 0, 0);
        }

        OpenGlModelInstance.toonShaderCpu.setOutlineProjectionMatrix(target.projMatBuff);
        OpenGlModelInstance.toonShaderCpu.setOutlineModelViewMatrix(target.modelViewMatBuff);
        ToonRenderHelper.setupOutlineUniforms(OpenGlModelInstance.toonShaderCpu);
        OpenGlModelInstance.toonShaderCpu.bindOutlineRainReference(target.surfaceRain.referenceBuffer());
        OpenGlModelInstance.toonShaderCpu.setOutlineCameraFadeParams(
                cameraFade.nearStart(), cameraFade.nearEnd(), cameraFade.entityAlpha());
        RenderSystem.depthMask(false);
        GL46C.glCullFace(GL46C.GL_FRONT);
        RenderSystem.enableCull();
        try {
            ToonRenderHelper.drawOutlines(OpenGlModelInstance.toonShaderCpu, target.mats, target.subMeshDataBuf,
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

    private static void renderToonMainPass(OpenGlModelInstance target, LightingHelper.LightData light, SurfaceRain water,
                                            boolean translucent, ToonRenderHelper.CameraFadeParams cameraFade, EyesOverHair eyes, RenderScene scene) {
        OpenGlModelInstance.toonShaderCpu.useMain();
        int posLoc = OpenGlModelInstance.toonShaderCpu.getPositionLocation();
        int norLoc = OpenGlModelInstance.toonShaderCpu.getNormalLocation();
        int uvLoc = OpenGlModelInstance.toonShaderCpu.getUv0Location();

        if (posLoc != -1) {
            GL46C.glEnableVertexAttribArray(posLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.vertexBufferObject);
            GL46C.glVertexAttribPointer(posLoc, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (norLoc != -1) {
            GL46C.glEnableVertexAttribArray(norLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.normalBufferObject);
            GL46C.glVertexAttribPointer(norLoc, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (uvLoc != -1) {
            GL46C.glEnableVertexAttribArray(uvLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.texcoordBufferObject);
            GL46C.glVertexAttribPointer(uvLoc, 2, GL46C.GL_FLOAT, false, 0, 0);
        }

        OpenGlModelInstance.toonShaderCpu.setProjectionMatrix(target.projMatBuff);
        OpenGlModelInstance.toonShaderCpu.setModelViewMatrix(target.modelViewMatBuff);
        ToonRenderHelper.setupToonUniforms(OpenGlModelInstance.toonShaderCpu, light, target.light0Direction, scene);
        OpenGlModelInstance.toonShaderCpu.setEntityGlowing(light.glowing());
        ToonRenderHelper.setupFaceNormalMatrix(OpenGlModelInstance.toonShaderCpu, target.modelViewMatBuff, target.nativeModelHandle(), target.getNativeUpdateRevision());
        OpenGlModelInstance.toonShaderCpu.setCameraFadeParams(
                cameraFade.nearStart(), cameraFade.nearEnd(), cameraFade.entityAlpha());

        ToonRenderHelper.bindSphereUv(target.sphereUvBuffer);
        OpenGlModelInstance.toonShaderCpu.bindSurfaceRain(water);
        OpenGlModelInstance.toonShaderCpu.bindRainReference(target.surfaceRain.referenceBuffer());
        ToonRenderHelper.drawMaterials(OpenGlModelInstance.toonShaderCpu, target.mats, target.subMeshDataBuf,
                target.subMeshCount, target.indexElementSize, target.indexType, target::effectiveMaterialAlpha, translucent, eyes);
        GL46C.glDisableVertexAttribArray(3);
        GL46C.glDisableVertexAttribArray(5);
        GL46C.glDisableVertexAttribArray(4);

        if (posLoc != -1) GL46C.glDisableVertexAttribArray(posLoc);
        if (norLoc != -1) GL46C.glDisableVertexAttribArray(norLoc);
        if (uvLoc != -1) GL46C.glDisableVertexAttribArray(uvLoc);
    }

}

