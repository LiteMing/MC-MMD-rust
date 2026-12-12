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
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.render.pipeline.LightingHelper;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.util.Mth;
import com.shiroha.mmdskin.ui.selector.BodyInteractionScreen;
import net.minecraft.world.entity.Entity;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import java.nio.FloatBuffer;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper;
import com.shiroha.mmdskin.render.material.NeckFaceBlendDetector;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

/**
 * Toon 渲染辅助类。
 */
public class ToonRenderHelper {

    private static final Logger logger = LogManager.getLogger();
    private static final ToonConfig toonConfig = ToonConfig.getInstance();
    private static final String[] HEAD_BONE_NAMES = { "頭", "head", "Head" };
    private static final float[] HEAD_BONE_MATRIX = new float[16];
    private static final String NO_HEAD_BONE = "";
    private static final int MAX_HEAD_CACHE_ENTRIES = 256;
    private static final java.util.Map<Long, HeadRotationCacheEntry> HEAD_ROTATION_CACHE = new java.util.HashMap<>();

    private static final class HeadRotationCacheEntry {
        String boneName;
        long revision = Long.MIN_VALUE;
        final Matrix3f rotation = new Matrix3f();
        final Vector3f position = new Vector3f();
    }

    public static void invalidateHeadRotationCache(long modelHandle) {
        if (modelHandle != 0L) {
            HEAD_ROTATION_CACHE.remove(modelHandle);
        }
    }
    private static final Matrix4f WORK_MODEL_VIEW = new Matrix4f();
    private static final Matrix3f WORK_NORMAL_MATRIX = new Matrix3f();
    private static final Matrix3f WORK_HEAD_ROTATION = new Matrix3f();
    private static final float ALPHA_CUTOFF = 1.0f / 255.0f;

    public record CameraFadeParams(float nearStart, float nearEnd, float entityAlpha) {
        private static final CameraFadeParams DISABLED = new CameraFadeParams(0.0f, 0.0f, 1.0f);
    }

    public static CameraFadeParams cameraFadeParams(BaseModelInstance model, Entity entity, RenderScene scene,
                                                    java.nio.FloatBuffer modelView, int gpuBones, int gpuMorphs) {
        CameraFadeParams camera = proximityFade(model, entity, scene, modelView, gpuBones, gpuMorphs);
        float touchAlpha = BodyInteractionScreen.localModelOpacity(entity, scene);
        return touchAlpha < camera.entityAlpha()
                ? new CameraFadeParams(camera.nearStart(), camera.nearEnd(), touchAlpha) : camera;
    }

    private static CameraFadeParams proximityFade(BaseModelInstance model, Entity entity, RenderScene scene,
                                                 java.nio.FloatBuffer modelView, int gpuBones, int gpuMorphs) {
        if (!ConfigManager.isCameraProximityFadeEnabled() || scene == null || !scene.isWorldScene()
                || entity == null || model.isVrActive()) {
            return CameraFadeParams.DISABLED;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (entity != minecraft.player || minecraft.getCameraEntity() != entity
                || minecraft.screen instanceof com.shiroha.mmdskin.ui.selector.MaterialVisibilityScreen) {
            return CameraFadeParams.DISABLED;
        }

        boolean firstPerson = minecraft.options.getCameraType().isFirstPerson();
        if (scene.isFirstPerson() && firstPerson) {
            float pitch = Math.max(0.0f, minecraft.gameRenderer.getMainCamera().getXRot());
            float fadeEnd = ConfigManager.getFirstPersonFadeEndPitchDegrees();
            float fadeStart = fadeEnd - ConfigManager.getFirstPersonFadeTransitionDegrees();
            float fadeAlpha = 1.0f - Math.max(0.0f, Math.min(1.0f,
                    (pitch - fadeStart) / (fadeEnd - fadeStart)));
            return new CameraFadeParams(0.0f, 0.0f, fadeAlpha);
        }

        if (firstPerson) return CameraFadeParams.DISABLED;
        float[] bounds = model.renderBounds(gpuBones, gpuMorphs);
        if (bounds == null) return CameraFadeParams.DISABLED;

        var inverseModelView = new Matrix4f().set(modelView.duplicate().position(0)).invert();
        var cameraInModel = inverseModelView.transformPosition(0.0f, 0.0f, 0.0f, new Vector3f());
        if (cameraInModel.x < bounds[0] || cameraInModel.x > bounds[3]
                || cameraInModel.y < bounds[1] || cameraInModel.y > bounds[4]
                || cameraInModel.z < bounds[2] || cameraInModel.z > bounds[5]) {
            return CameraFadeParams.DISABLED;
        }

        float insideDepth = Math.min(Math.min(cameraInModel.x - bounds[0], bounds[3] - cameraInModel.x),
                Math.min(Math.min(cameraInModel.y - bounds[1], bounds[4] - cameraInModel.y),
                        Math.min(cameraInModel.z - bounds[2], bounds[5] - cameraInModel.z)));
        float entityAlpha = 1.0f - smoothstep(0.0f, 0.35f, insideDepth);
        return new CameraFadeParams(0.0f, 0.0f, entityAlpha);
    }

    private static float smoothstep(float edge0, float edge1, float value) {
        float t = Math.max(0.0f, Math.min(1.0f, (value - edge0) / (edge1 - edge0)));
        return t * t * (3.0f - 2.0f * t);
    }

    public static void resolveNeckFaceBlend(BaseModelInstance model, NativeRenderBackendPort backend,
                                            long modelHandle, int vertexCount, ModelMaterial[] materials,
                                            ByteBuffer submeshes, int submeshCount, SurfaceRain surfaceRain) {
        if (model.isNeckFaceBlendResolved()) return;
        model.markNeckFaceBlendResolved();
        if (vertexCount <= 0 || vertexCount > 1_000_000 || submeshCount <= 0
                || java.util.Arrays.stream(materials).noneMatch(material -> material.faceShading() == 1)) {
            return;
        }

        surfaceRain.ensureReferenceBuffer(backend, modelHandle, vertexCount, 0);

        long indexCount = backend.getIndexCount(modelHandle);
        int indexSize = backend.getIndexElementSize(modelHandle);
        if (indexCount <= 0 || indexCount > 3_600_000 || indexSize < 1 || indexSize > 4) return;

        ByteBuffer positions = null;
        ByteBuffer indices = null;
        ByteBuffer uvs = null;
        GlTextureReadbackCache textureCache = new GlTextureReadbackCache();
        try {
            positions = MemoryUtil.memAlloc(Math.multiplyExact(vertexCount, 3 * Float.BYTES))
                    .order(ByteOrder.LITTLE_ENDIAN);
            indices = MemoryUtil.memAlloc(Math.toIntExact(Math.multiplyExact(indexCount, indexSize)))
                    .order(ByteOrder.LITTLE_ENDIAN);
            if (backend.copyOriginalPositionsToBuffer(modelHandle, positions, vertexCount) != vertexCount) return;
            long indexAddress = backend.getIndexDataAddress(modelHandle);
            if (indexAddress == 0) return;
            backend.copyNativeDataToBuffer(indices, indexAddress, indices.capacity());
            long uvAddress = backend.getUvDataAddress(modelHandle);
            if (uvAddress != 0) {
                uvs = MemoryUtil.memAlloc(Math.multiplyExact(vertexCount, 2 * Float.BYTES))
                        .order(ByteOrder.LITTLE_ENDIAN);
                backend.copyNativeDataToBuffer(uvs, uvAddress, uvs.capacity());
                uvs.position(0);
            }
            positions.position(0);
            indices.position(0);
            NeckFaceBlendDetector.apply(materials, submeshes, submeshCount,
                    positions, indices, indexSize, vertexCount,
                    neckFaceBlendBandHeight(modelHandle), uvs, uvs != null ? textureCache : null);
        } catch (RuntimeException e) {
            logger.warn("Unable to resolve face-to-neck shading blend for this model", e);
        } finally {
            textureCache.close();
            if (positions != null) MemoryUtil.memFree(positions);
            if (indices != null) MemoryUtil.memFree(indices);
            if (uvs != null) MemoryUtil.memFree(uvs);
        }
    }

    private static float neckFaceBlendBandHeight(long modelHandle) {
        float headY = NativeFunc.GetInst().GetHeadBonePositionY(modelHandle);
        float[] position = new float[3];
        String[] neckNames = { "首", "neck", "Neck" };
        for (String name : neckNames) {
            if (NativeFunc.GetInst().GetBoneRestPosition(modelHandle, name, position)) {
                float distance = Math.abs(headY - position[1]);
                if (Float.isFinite(distance) && distance >= 0.25f && distance <= 1.3f) {
                    return distance * 0.65f;
                }
                break;
            }
        }
        return 0.42f;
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
        drawMaterials(shader, materials, meshes, count, indexSize, indexType, alpha, translucent, null);
    }

    public static void drawMaterials(ToonShaderBase shader, ModelMaterial[] materials, ByteBuffer meshes,
                                     int count, int indexSize, int indexType, SubMeshDrawHelper.AlphaResolver alpha,
                                     boolean translucent, EyesOverHair eyes) {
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
            if (translucent) {
                boolean layered = SubMeshDrawHelper.hasVisibleFaceShadow(materials, meshes, count, alpha);
                SubMeshDrawHelper.draw(meshes, count, indexSize, indexType, id -> materials[id].tex, alpha,
                        (id, opacity) -> {
                            if (eyes != null) eyes.mark(materials[id]);
                            shader.bindMaterial(materials[id], opacity);
                        },
                        (id, opacity) -> (opacity < 0.99f || materials[id].hasAlpha)
                                && !(layered && materials[id].isFaceShadowOverlay())
                                && (eyes == null || !eyes.defer(materials[id])));
                if (eyes != null) {
                    eyes.drawBangs(shader, materials, meshes, count, indexSize, indexType, alpha, true);
                    eyes.composite(shader, materials, meshes, count, indexSize, indexType, alpha);
                }
            } else {
                SubMeshDrawHelper.drawFaceLayers(materials, meshes, count, indexSize, indexType,
                        id -> materials[id].tex, alpha, (id, opacity) -> {
                            if (eyes != null) eyes.mark(materials[id]);
                            shader.setTranslucentPass(false);
                            shader.bindMaterial(materials[id], opacity);
                        }, (id, opacity) -> opacity >= 0.99f && (eyes == null || !eyes.defer(materials[id])),
                        (id, opacity) -> {
                            if (eyes != null) eyes.mark(materials[id]);
                            shader.setFaceDecalPass();
                            shader.bindMaterial(materials[id], opacity);
                        });
                if (eyes != null) {
                    eyes.drawBangs(shader, materials, meshes, count, indexSize, indexType, alpha, false);
                    eyes.mark(null); // Outlines never create hair coverage.
                }
            }
        } finally {
            shader.pbrTextures.restore();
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
                    return hasOutline(material, opacity) ? opacity : 0f;
                },
                (id, opacity) -> shader.bindOutlineMaterial(materials[id], opacity, width));
    }

    static boolean hasOutline(ModelMaterial material, float opacity) {
        return !material.isFaceShadowOverlay() && !material.isFacialFeature() && !material.isAlphaHair() && opacity >= 0.99f
                && (material.pmx == null || material.pmx.hasEdge() && material.pmx.edgeScale() > 0f
                    && material.pmx.values()[13] > 0f);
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
        shader.setWorldKeyLight(0, 1, 0, 0);
        setupMaterialLight(shader, lightIntensity, lightDirection);
    }

    public static void setupToonUniforms(ToonShaderBase shader, LightingHelper.LightData light,
                                         Vector3f lightDirection, RenderScene scene) {
        setupMaterialLight(shader, light.intensity(), lightDirection);
        if (!ConfigManager.isToonWorldKeyLightEnabled() || scene == null || !scene.isWorldScene()
                || scene.isFirstPerson() || scene.isMirror() || light.skyLight() <= 8) {
            shader.setWorldKeyLight(0, 1, 0, 0);
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        var level = minecraft.level;
        if (level == null || !level.dimensionType().hasSkyLight() || level.dimensionType().hasFixedTime()
                || level.effects().skyType() != DimensionSpecialEffects.SkyType.NORMAL) {
            shader.setWorldKeyLight(0, 1, 0, 0);
            return;
        }
        float tick = minecraft.getFrameTime();
        float angle = level.getSunAngle(tick);
        float sunY = Mth.cos(angle);
        // Vanilla rotates the sky by Ry(-90) * Rx(angle). The moon is opposite the sun.
        float x = sunY < 0 ? Mth.sin(angle) : -Mth.sin(angle);
        float y = Math.abs(sunY);
        float weight = skyWeight(sunY, light.skyLight(), level.getRainLevel(tick));
        var viewToWorld = RenderSystem.getInverseViewRotationMatrix();
        shader.setWorldKeyLight(viewToWorld.m00() * x + viewToWorld.m01() * y,
                viewToWorld.m10() * x + viewToWorld.m11() * y,
                viewToWorld.m20() * x + viewToWorld.m21() * y, weight);
    }

    static float skyWeight(float sunY, int skyLight, float rain) {
        float exposure = Mth.clamp((skyLight - 8f) / 7f, 0f, 1f);
        // Fade to the original fill at the horizon so the direction can reverse continuously.
        float t = Mth.clamp(Math.abs(sunY) / 0.36f, 0f, 1f);
        return (sunY < 0 ? 0.62f : 0.86f) * exposure * t * t * (3f - 2f * t) * (1f - 0.8f * rain);
    }

    private static void setupMaterialLight(ToonShaderBase shader, float lightIntensity, Vector3f lightDirection) {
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
        int levels = toonConfig.getToonLevels();
        shader.setToonLevels(levels);
        shader.setToonStyle(toonConfig.getToonStyle(), levels);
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

    public static void resolveHeadRotationMatrix(long modelHandle, Matrix3f out) {
        resolveHeadRotationMatrix(modelHandle, Long.MIN_VALUE, out);
    }

    public static void resolveHeadRotationMatrix(long modelHandle, long revision, Matrix3f out) {
        if (out == null) return;
        out.identity();
        if (modelHandle == 0L) return;
        HeadRotationCacheEntry entry = HEAD_ROTATION_CACHE.get(modelHandle);
        if (entry != null) {
            if (NO_HEAD_BONE.equals(entry.boneName)) {
                return;
            }
            if (revision != Long.MIN_VALUE && entry.revision == revision) {
                out.set(entry.rotation);
                return;
            }
        }
        try {
            NativeFunc nativeFunc = NativeFunc.GetInst();
            String matchedBone = null;
            if (entry != null && entry.boneName != null) {
                if (nativeFunc.GetBoneTransform(modelHandle, entry.boneName, HEAD_BONE_MATRIX)) {
                    matchedBone = entry.boneName;
                }
            }
            if (matchedBone == null) {
                for (String boneName : HEAD_BONE_NAMES) {
                    if (nativeFunc.GetBoneTransform(modelHandle, boneName, HEAD_BONE_MATRIX)) {
                        matchedBone = boneName;
                        break;
                    }
                }
            }
            if (entry == null) {
                if (HEAD_ROTATION_CACHE.size() >= MAX_HEAD_CACHE_ENTRIES) {
                    HEAD_ROTATION_CACHE.clear();
                }
                entry = new HeadRotationCacheEntry();
                HEAD_ROTATION_CACHE.put(modelHandle, entry);
            }
            if (matchedBone == null) {
                entry.boneName = NO_HEAD_BONE;
                entry.revision = revision;
                entry.rotation.identity();
                return;
            }
            extractOrthonormalRotation(HEAD_BONE_MATRIX, out);
            entry.position.set(HEAD_BONE_MATRIX[12], HEAD_BONE_MATRIX[13], HEAD_BONE_MATRIX[14]);
            entry.boneName = matchedBone;
            entry.revision = revision;
            entry.rotation.set(out);
        } catch (RuntimeException | UnsatisfiedLinkError ignored) {
            out.identity();
        }
    }

    static float headFacing(long model, long revision, FloatBuffer view) {
        resolveHeadRotationMatrix(model, revision, WORK_HEAD_ROTATION);
        var entry = HEAD_ROTATION_CACHE.get(model);
        if (entry == null || entry.revision != revision || NO_HEAD_BONE.equals(entry.boneName)) return 0;
        return EyesOverHair.facing(WORK_MODEL_VIEW.set(0, view), entry.rotation, entry.position);
    }

    private static void extractOrthonormalRotation(float[] m, Matrix3f out) {
        float c0x = m[0], c0y = m[1], c0z = m[2];
        float c1x = m[4], c1y = m[5], c1z = m[6];
        float c2x = m[8], c2y = m[9], c2z = m[10];
        float l0 = (float) Math.sqrt(c0x * c0x + c0y * c0y + c0z * c0z);
        float l1 = (float) Math.sqrt(c1x * c1x + c1y * c1y + c1z * c1z);
        float l2 = (float) Math.sqrt(c2x * c2x + c2y * c2y + c2z * c2z);
        if (l0 > 1.0e-4f && l1 > 1.0e-4f && l2 > 1.0e-4f
                && Float.isFinite(l0) && Float.isFinite(l1) && Float.isFinite(l2)) {
            out.set(
                    c0x / l0, c0y / l0, c0z / l0,
                    c1x / l1, c1y / l1, c1z / l1,
                    c2x / l2, c2y / l2, c2z / l2
            );
            if (!Float.isFinite(out.determinant()) || Math.abs(out.determinant()) < 0.25f) {
                out.identity();
            }
        } else {
            out.identity();
        }
    }

    public static void setupFaceNormalMatrix(ToonShaderBase shader, FloatBuffer modelViewMatrix, long modelHandle) {
        setupFaceNormalMatrix(shader, modelViewMatrix, modelHandle, Long.MIN_VALUE);
    }

    public static void setupFaceNormalMatrix(ToonShaderBase shader, FloatBuffer modelViewMatrix, long modelHandle, long revision) {
        if (shader == null || modelViewMatrix == null) return;
        modelViewMatrix.position(0);
        WORK_MODEL_VIEW.set(modelViewMatrix).normal(WORK_NORMAL_MATRIX);
        resolveHeadRotationMatrix(modelHandle, revision, WORK_HEAD_ROTATION);
        WORK_NORMAL_MATRIX.mul(WORK_HEAD_ROTATION);
        shader.setFaceNormalMatrix(WORK_NORMAL_MATRIX);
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

    private static final class GlTextureReadbackCache implements NeckFaceBlendDetector.TextureSampler, AutoCloseable {
        private static final int MAX_READBACK_DIM = 4096;
        private final Map<Integer, CachedTexture> cache = new HashMap<>();

        private record CachedTexture(int width, int height, ByteBuffer pixels) {}

        @Override
        public boolean sample(ModelMaterial material, float u, float v, float[] rgbaOut) {
            if (material == null || material.tex <= 0) return false;
            CachedTexture tex = cache.computeIfAbsent(material.tex, GlTextureReadbackCache::readTexture);
            if (tex == null || tex.pixels == null || tex.width <= 0 || tex.height <= 0) return false;
            float wu = u - (float) Math.floor(u);
            float wv = v - (float) Math.floor(v);
            int px = Math.min(tex.width - 1, Math.max(0, (int) (wu * tex.width)));
            int py = Math.min(tex.height - 1, Math.max(0, (int) (wv * tex.height)));
            int offset = (py * tex.width + px) * 4;
            if (offset < 0 || offset + 3 >= tex.pixels.limit()) return false;
            rgbaOut[0] = (tex.pixels.get(offset) & 0xFF) / 255.0f;
            rgbaOut[1] = (tex.pixels.get(offset + 1) & 0xFF) / 255.0f;
            rgbaOut[2] = (tex.pixels.get(offset + 2) & 0xFF) / 255.0f;
            rgbaOut[3] = (tex.pixels.get(offset + 3) & 0xFF) / 255.0f;
            return true;
        }

        private static CachedTexture readTexture(int texId) {
            int prevTex = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
            int prevAlign = GL46C.glGetInteger(GL46C.GL_PACK_ALIGNMENT);
            int prevPbo = GL46C.glGetInteger(GL46C.GL_PIXEL_PACK_BUFFER_BINDING);
            try {
                if (prevPbo != 0) GL46C.glBindBuffer(GL46C.GL_PIXEL_PACK_BUFFER, 0);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, texId);
                int w = GL46C.glGetTexLevelParameteri(GL46C.GL_TEXTURE_2D, 0, GL46C.GL_TEXTURE_WIDTH);
                int h = GL46C.glGetTexLevelParameteri(GL46C.GL_TEXTURE_2D, 0, GL46C.GL_TEXTURE_HEIGHT);
                if (w <= 0 || h <= 0 || w > MAX_READBACK_DIM || h > MAX_READBACK_DIM) return null;
                ByteBuffer buf = MemoryUtil.memAlloc(w * h * 4);
                GL46C.glPixelStorei(GL46C.GL_PACK_ALIGNMENT, 1);
                GL46C.glGetTexImage(GL46C.GL_TEXTURE_2D, 0, GL46C.GL_RGBA, GL46C.GL_UNSIGNED_BYTE, buf);
                buf.position(0);
                buf.limit(w * h * 4);
                return new CachedTexture(w, h, buf);
            } catch (RuntimeException e) {
                return null;
            } finally {
                GL46C.glPixelStorei(GL46C.GL_PACK_ALIGNMENT, prevAlign);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, prevTex);
                if (prevPbo != 0) GL46C.glBindBuffer(GL46C.GL_PIXEL_PACK_BUFFER, prevPbo);
            }
        }

        @Override
        public void close() {
            for (CachedTexture tex : cache.values()) {
                if (tex != null && tex.pixels != null) {
                    MemoryUtil.memFree(tex.pixels);
                }
            }
            cache.clear();
        }
    }
}
