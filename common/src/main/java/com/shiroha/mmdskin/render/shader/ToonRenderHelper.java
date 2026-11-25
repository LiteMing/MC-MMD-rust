package com.shiroha.mmdskin.render.shader;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.config.ConfigManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureManager;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.scene.RenderScene;
import net.minecraft.world.entity.Entity;
import org.joml.Matrix4f;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper;
import java.nio.ByteBuffer;

/**
 * Toon 渲染辅助类。
 */
public class ToonRenderHelper {

    private static final ToonConfig toonConfig = ToonConfig.getInstance();
    private static final float ALPHA_CUTOFF = 1.0f / 255.0f;

    public record CameraFadeParams(float nearStart, float nearEnd, float entityAlpha) {
        private static final CameraFadeParams DISABLED = new CameraFadeParams(0.0f, 0.0f, 1.0f);
    }

    public static CameraFadeParams cameraFadeParams(BaseModelInstance model, Entity entity, RenderScene scene,
                                                    java.nio.FloatBuffer modelView, int gpuBones, int gpuMorphs) {
        if (!ConfigManager.isCameraProximityFadeEnabled() || scene == null || !scene.isWorldScene()
                || entity == null || model.isVrActive()) {
            return CameraFadeParams.DISABLED;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (entity != minecraft.player || minecraft.getCameraEntity() != entity) {
            return CameraFadeParams.DISABLED;
        }

        boolean firstPerson = minecraft.options.getCameraType().isFirstPerson();
        if (scene.isFirstPerson() && firstPerson) {
            float pitch = Math.max(0.0f, minecraft.gameRenderer.getMainCamera().getXRot());
            float downLook = smoothstep(45.0f, 75.0f, pitch);
            return new CameraFadeParams(lerp(0.26f, 0.34f, downLook),
                    lerp(0.10f, 0.14f, downLook), 1.0f);
        }

        if (firstPerson) return CameraFadeParams.DISABLED;
        float[] bounds = model.renderBounds(gpuBones, gpuMorphs);
        if (bounds == null) return CameraFadeParams.DISABLED;

        float centerX = (bounds[0] + bounds[3]) * 0.5f;
        float centerY = bounds[1] + (bounds[4] - bounds[1]) * 0.55f;
        float centerZ = (bounds[2] + bounds[5]) * 0.5f;
        var view = new Matrix4f().set(modelView.duplicate().position(0));
        var viewCenter = view.transformPosition(centerX, centerY, centerZ, new org.joml.Vector3f());
        float torsoDistance = viewCenter.length();
        float entityAlpha = smoothstep(0.28f, 0.90f, torsoDistance);
        return new CameraFadeParams(0.08f, 0.025f, entityAlpha);
    }

    private static float lerp(float from, float to, float amount) {
        return from + (to - from) * amount;
    }

    private static float smoothstep(float edge0, float edge1, float value) {
        float t = Math.max(0.0f, Math.min(1.0f, (value - edge0) / (edge1 - edge0)));
        return t * t * (3.0f - 2.0f * t);
    }

    public static int uploadSphereUv(NativeRenderBackendPort backend, long model, int vertexCount) {
        long address = backend.getSphereUvDataAddress(model);
        if (address == 0) return 0;
        int size = Math.multiplyExact(vertexCount, 8);
        var data = MemoryUtil.memAlloc(size);
        int buffer = GL46C.glGenBuffers();
        try {
            backend.copyNativeDataToBuffer(data, address, size);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, buffer);
            GL46C.glBufferData(GL46C.GL_ARRAY_BUFFER, data, GL46C.GL_STATIC_DRAW);
            return buffer;
        } catch (RuntimeException | Error e) {
            GL46C.glDeleteBuffers(buffer);
            throw e;
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    public static void bindSphereUv(int buffer) {
        if (buffer != 0) {
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, buffer);
            GL46C.glVertexAttribPointer(3, 2, GL46C.GL_FLOAT, false, 0, 0);
            GL46C.glEnableVertexAttribArray(3);
        }
    }

    public static void drawMaterials(ToonShaderBase shader, ModelMaterial[] materials, ByteBuffer meshes,
                                     int count, int indexSize, int indexType, SubMeshDrawHelper.AlphaResolver alpha,
                                     boolean translucent) {
        int previousActive = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
        RenderSystem.activeTexture(GL46C.GL_TEXTURE3);
        int previousSphere = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
        RenderSystem.activeTexture(GL46C.GL_TEXTURE4);
        int previousToon = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
        RainAtlas atlas = shader.sampledRainAtlas();
        int previousTrails = 0, previousNormals = 0, previousTrailSampler = 0, previousNormalSampler = 0;
        if (atlas != null) {
            // Keep transient atlas binds outside Mojang's per-unit cache.
            GL46C.glActiveTexture(GL46C.GL_TEXTURE5);
            previousTrails = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
            previousTrailSampler = GL46C.glGetInteger(GL46C.GL_SAMPLER_BINDING);
            GL46C.glActiveTexture(GL46C.GL_TEXTURE6);
            previousNormals = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
            previousNormalSampler = GL46C.glGetInteger(GL46C.GL_SAMPLER_BINDING);
            GL46C.glActiveTexture(GL46C.GL_TEXTURE4);
        }
        try {
            if (atlas != null) {
                atlas.bind();
                GL46C.glActiveTexture(GL46C.GL_TEXTURE4);
            }
            shader.setTranslucentPass(translucent);
            RenderSystem.depthMask(!translucent);
            SubMeshDrawHelper.draw(meshes, count, indexSize, indexType, id -> materials[id].tex, alpha,
                    (id, opacity) -> shader.bindMaterial(materials[id], opacity),
                    (id, opacity) -> translucent ? opacity < 0.99f || materials[id].hasAlpha : opacity >= 0.99f);
        } finally {
            if (atlas != null) {
                int drawActive = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
                GL46C.glActiveTexture(GL46C.GL_TEXTURE5);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, previousTrails);
                GL46C.glBindSampler(5, previousTrailSampler);
                GL46C.glActiveTexture(GL46C.GL_TEXTURE6);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, previousNormals);
                GL46C.glBindSampler(6, previousNormalSampler);
                GL46C.glActiveTexture(drawActive);
            }
            RenderSystem.depthMask(true);
            ToonShaderBase.bindAuxiliaryTextures(previousSphere, previousToon);
            RenderSystem.activeTexture(previousActive);
        }
    }

    public static void drawOutlines(ToonShaderBase shader, ModelMaterial[] materials, ByteBuffer meshes,
                                    int count, int indexSize, int indexType, SubMeshDrawHelper.AlphaResolver alpha) {
        float width = toonConfig.getOutlineWidth();
        SubMeshDrawHelper.drawOutline(meshes, count, indexSize, indexType, id -> materials[id].tex,
                (id, baseAlpha) -> {
                    ModelMaterial material = materials[id];
                    float opacity = alpha.resolve(id, baseAlpha);
                    if (material.isFacialFeature() || material.isAlphaHair() || opacity < 0.99f || material.pmx != null
                            && (!material.pmx.hasEdge() || material.pmx.edgeScale() <= 0f
                            || material.pmx.values()[13] <= 0f)) {
                        return 0f;
                    }
                    return opacity;
                },
                (id, opacity) -> shader.bindOutlineMaterial(materials[id], opacity, width));
    }

    static float outlineBoundsPadding(ModelMaterial[] materials) {
        float scale = 0f;
        for (ModelMaterial material : materials) {
            if (material.pmx == null) {
                scale = Math.max(scale, 1f);
            } else if (material.pmx.hasEdge() && material.pmx.values()[13] > 0f) {
                scale = Math.max(scale, material.pmx.edgeScale());
            }
        }
        // Upper bound for the view-space extrusion in toon_outline_body.vert.glsl.
        return toonConfig.getOutlineWidth() * scale * 3f;
    }

    public static void setupToonUniforms(ToonShaderBase shader, float lightIntensity, Vector3f lightDirection) {
        float lightX = 0.35f;
        float lightY = 0.85f;
        float lightZ = -0.4f;
        if (lightDirection != null) {
            float lenSq = lightDirection.x * lightDirection.x
                    + lightDirection.y * lightDirection.y
                    + lightDirection.z * lightDirection.z;
            if (lenSq > 1.0E-6f) {
                float invLen = (float) (1.0 / Math.sqrt(lenSq));
                lightX = lightDirection.x * invLen;
                lightY = lightDirection.y * invLen;
                lightZ = lightDirection.z * invLen;
            }
        }

        shader.setSampler0(0);
        shader.setLightIntensity(lightIntensity);
        shader.setToonLevels(toonConfig.getToonLevels());
        shader.setRimLight(toonConfig.getRimPower(), toonConfig.getRimIntensity());
        shader.setShadowColor(
            toonConfig.getShadowColorR(),
            toonConfig.getShadowColorG(),
            toonConfig.getShadowColorB()
        );
        shader.setSpecular(toonConfig.getSpecularPower(), toonConfig.getSpecularIntensity());
        shader.setLightDirection(lightX, lightY, lightZ);
        shader.setAlphaCutoff(ALPHA_CUTOFF);
    }

    public static void setupOutlineUniforms(ToonShaderBase shader) {
        shader.setOutlineSampler0(0);
        shader.setOutlineWidth(toonConfig.getOutlineWidth());
        shader.setOutlineColor(
            toonConfig.getOutlineColorR(),
            toonConfig.getOutlineColorG(),
            toonConfig.getOutlineColorB()
        );
    }

    public static void prepareRenderState(int vao) {
        BufferUploader.reset();
        GL46C.glBindVertexArray(vao);
        RenderSystem.enableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.blendEquation(GL46C.GL_FUNC_ADD);
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
    }

    public static void restoreRenderState() {
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, 0);
        GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, 0);
        GL46C.glBindVertexArray(0);
        GL46C.glUseProgram(0);
        RenderSystem.activeTexture(GL46C.GL_TEXTURE0);
        BufferUploader.reset();
    }

    public static boolean isOutlineEnabled() {
        return toonConfig.isOutlineEnabled();
    }

    public static void setupOutlineCulling() {
        GL46C.glCullFace(GL46C.GL_FRONT);
        RenderSystem.enableCull();
    }

    public static void restoreNormalCulling() {
        GL46C.glCullFace(GL46C.GL_BACK);
    }

    public static void drawSubMeshesOutline(NativeFunc nf, long model, int indexElementSize, int indexType) {
        long subMeshCount = nf.GetSubMeshCount(model);
        for (long i = 0; i < subMeshCount; ++i) {
            int materialID = nf.GetSubMeshMaterialID(model, i);
            if (!nf.IsMaterialVisible(model, materialID)) continue;
            if (nf.GetMaterialAlpha(model, materialID) == 0.0f) continue;

            long startPos = (long) nf.GetSubMeshBeginIndex(model, i) * indexElementSize;
            int count = nf.GetSubMeshVertexCount(model, i);
            GL46C.glDrawElements(GL46C.GL_TRIANGLES, count, indexType, startPos);
        }
    }

    public interface MaterialProvider {
        int getTextureId(int materialID);
    }

    public static void drawSubMeshesMain(Minecraft mc, NativeFunc nf, long model,
                                         int indexElementSize, int indexType,
                                         MaterialProvider materialProvider) {
        RenderSystem.activeTexture(GL46C.GL_TEXTURE0);
        long subMeshCount = nf.GetSubMeshCount(model);

        for (long i = 0; i < subMeshCount; ++i) {
            int materialID = nf.GetSubMeshMaterialID(model, i);
            if (!nf.IsMaterialVisible(model, materialID)) continue;

            float alpha = nf.GetMaterialAlpha(model, materialID);
            if (alpha == 0.0f) continue;

            if (nf.GetMaterialBothFace(model, materialID)) {
                RenderSystem.disableCull();
            } else {
                RenderSystem.enableCull();
            }

            int texId = materialProvider.getTextureId(materialID);
            if (texId == 0) {
                texId = mc.getTextureManager().getTexture(TextureManager.INTENTIONAL_MISSING_TEXTURE).getId();
            }
            RenderSystem.setShaderTexture(0, texId);
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, texId);

            long startPos = (long) nf.GetSubMeshBeginIndex(model, i) * indexElementSize;
            int count = nf.GetSubMeshVertexCount(model, i);

            GL46C.glDrawElements(GL46C.GL_TRIANGLES, count, indexType, startPos);
        }
    }

    public static void disableVertexAttribArray(int... locations) {
        for (int loc : locations) {
            if (loc != -1) {
                GL46C.glDisableVertexAttribArray(loc);
            }
        }
    }

    public static void setupFloatVertexAttrib(int location, int vbo, int size, java.nio.ByteBuffer data) {
        if (location != -1) {
            GL46C.glEnableVertexAttribArray(location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, vbo);
            GL46C.glBufferData(GL46C.GL_ARRAY_BUFFER, data, GL46C.GL_DYNAMIC_DRAW);
            GL46C.glVertexAttribPointer(location, size, GL46C.GL_FLOAT, false, 0, 0);
        }
    }

    public static void setupIntVertexAttrib(int location, int vbo, int size, java.nio.ByteBuffer data) {
        if (location != -1) {
            GL46C.glEnableVertexAttribArray(location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, vbo);
            GL46C.glBufferData(GL46C.GL_ARRAY_BUFFER, data, GL46C.GL_DYNAMIC_DRAW);
            GL46C.glVertexAttribIPointer(location, size, GL46C.GL_INT, 0, 0);
        }
    }
}
