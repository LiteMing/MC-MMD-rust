package com.shiroha.mmdskin.render.shader;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import com.shiroha.mmdskin.api.SurfaceWeatherMaskApi;
import net.minecraft.world.entity.Entity;
import java.util.UUID;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.config.ToonStyle;
import org.joml.Matrix3f;
import org.lwjgl.system.MemoryStack;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.GL46C;

import java.nio.FloatBuffer;

/**
 * Toon 着色器抽象基类。
 */
public abstract class ToonShaderBase {
    protected static final Logger logger = LogManager.getLogger();

    protected int mainProgram = 0;
    protected int outlineProgram = 0;
    protected boolean initialized = false;

    protected int projMatLocation = -1;
    protected int modelViewMatLocation = -1;
    protected int sampler0Location = -1;
    protected int lightIntensityLocation = -1;
    private int entityGlowingLocation = -1;
    protected int toonLevelsLocation = -1;
    protected int rimPowerLocation = -1;
    protected int rimIntensityLocation = -1;
    protected int shadowColorLocation = -1;
    protected int specularPowerLocation = -1;
    protected int specularIntensityLocation = -1;
    private int bangsFadeLocation = -1;
    private int worldKeyLightLocation = -1;
    protected int lightDirLocation = -1;
    protected int alphaCutoffLocation = -1;
    private int sphereSamplerLocation;
    private int toonSamplerLocation;
    private int sphereModeLocation;
    private int hasToonLocation;
    private int autoToonWarmthLocation;
    PbrTextureBindings pbrTextures;
    private int hasDiffuseLocation;
    private int parallaxLocation;
    private int surfaceRainLocation;
    private int rainMeshLocation;
    private int rainReferenceLocation;
    private int rainDropletsLocation;
    private int snowSpecksLocation;
    private int rainPhaseLocation;
    private int rainDropSettingsLocation;
    private int rainTrailSamplerLocation;
    private int rainNormalSamplerLocation;
    private int rainAtlasLocation;
    private RainAtlas rainAtlas;
    private boolean sampleRainAtlas;
    private int rainUpLocation;
    private int environmentUpLocation;
    private int faceShadingLocation;
    private int materialNoRainLocation;
    private int translucentPassLocation;
    private int materialAlphaLocation;
    private int pmxMaterialLocation;
    private int materialDiffuseLocation;
    private int materialAmbientLocation;
    private int materialSpecularLocation;
    private int outlineMaterialLocation;
    private int outlineHasDiffuseLocation;
    private int cameraFadeLocation;
    private int outlineCameraFadeLocation;
    private int faceBlendRangeLocation;
    private int faceColorMatchLocation;
    private int neckBlendBoundsLocation;
    private int faceEllipsoidCenterLocation;
    private int faceEllipsoidInvRadiiLocation;
    private int faceNormalMatrixLocation;
    private int toonWidthLocation;
    private int toonStyleParamsLocation;
    private int faceStyleParamsLocation;

    protected int outlineProjMatLocation = -1;
    protected int outlineModelViewMatLocation = -1;
    protected int outlineWidthLocation = -1;
    protected int outlineColorLocation = -1;
    protected int outlineSampler0Location = -1;

    protected int positionLocation = -1;
    protected int normalLocation = -1;
    protected int uv0Location = -1;
    protected int outlinePositionLocation = -1;
    protected int outlineNormalLocation = -1;
    protected int outlineUv0Location = -1;

    protected abstract String getMainVertexShader();

    protected abstract String getOutlineVertexShader();

    protected abstract void onInitialized();

    protected abstract String getShaderName();

    public boolean init() {
        if (initialized) return true;

        try {

            mainProgram = compileProgram(getMainVertexShader(), SurfaceShaderSource.load("toon_main_body.frag.glsl"),
                                        getShaderName() + "主着色器");
            if (mainProgram == 0) return false;

            outlineProgram = compileProgram(getOutlineVertexShader(), SurfaceShaderSource.load("toon_outline_body.frag.glsl"),
                                            getShaderName() + "描边着色器");
            if (outlineProgram == 0) {
                GL46C.glDeleteProgram(mainProgram);
                mainProgram = 0;
                return false;
            }

            initCommonUniforms();

            initCommonAttributes();

            onInitialized();
            try {
                rainAtlas = RainAtlas.load();
            } catch (java.io.IOException | RuntimeException e) {
                logger.warn("Rain atlas unavailable; using uniform surface wetness", e);
            }

            initialized = true;
            return true;

        } catch (Exception e) {
            cleanup();
            logger.error("{} 初始化异常", getShaderName(), e);
            return false;
        }
    }

    private void initCommonUniforms() {

        projMatLocation = GL46C.glGetUniformLocation(mainProgram, "ProjMat");
        modelViewMatLocation = GL46C.glGetUniformLocation(mainProgram, "ModelViewMat");
        sampler0Location = GL46C.glGetUniformLocation(mainProgram, "Sampler0");
        lightIntensityLocation = GL46C.glGetUniformLocation(mainProgram, "LightIntensity");
        entityGlowingLocation = GL46C.glGetUniformLocation(mainProgram, "EntityGlowing");
        toonLevelsLocation = GL46C.glGetUniformLocation(mainProgram, "ToonLevels");
        rimPowerLocation = GL46C.glGetUniformLocation(mainProgram, "RimPower");
        rimIntensityLocation = GL46C.glGetUniformLocation(mainProgram, "RimIntensity");
        shadowColorLocation = GL46C.glGetUniformLocation(mainProgram, "ShadowColor");
        specularPowerLocation = GL46C.glGetUniformLocation(mainProgram, "SpecularPower");
        specularIntensityLocation = GL46C.glGetUniformLocation(mainProgram, "SpecularIntensity");
        bangsFadeLocation = GL46C.glGetUniformLocation(mainProgram, "BangsFade");
        worldKeyLightLocation = GL46C.glGetUniformLocation(mainProgram, "WorldKeyLight");
        lightDirLocation = GL46C.glGetUniformLocation(mainProgram, "LightDir");
        alphaCutoffLocation = GL46C.glGetUniformLocation(mainProgram, "AlphaCutoff");
        sphereSamplerLocation = GL46C.glGetUniformLocation(mainProgram, "SphereSampler");
        toonSamplerLocation = GL46C.glGetUniformLocation(mainProgram, "ToonSampler");
        sphereModeLocation = GL46C.glGetUniformLocation(mainProgram, "SphereMode");
        hasToonLocation = GL46C.glGetUniformLocation(mainProgram, "HasToon");
        pbrTextures = new PbrTextureBindings(mainProgram);
        autoToonWarmthLocation = GL46C.glGetUniformLocation(mainProgram, "AutoToonWarmth");
        hasDiffuseLocation = GL46C.glGetUniformLocation(mainProgram, "HasDiffuse");
        parallaxLocation = GL46C.glGetUniformLocation(mainProgram, "PupilParallax");
        surfaceRainLocation = GL46C.glGetUniformLocation(mainProgram, "RainWetness");
        rainMeshLocation = GL46C.glGetUniformLocation(mainProgram, "HasRainMesh");
        rainReferenceLocation = GL46C.glGetUniformLocation(mainProgram, "HasRainReference");
        rainDropletsLocation = GL46C.glGetUniformLocation(mainProgram, "RainDroplets");
        snowSpecksLocation = GL46C.glGetUniformLocation(mainProgram, "SnowSpecks");
        rainPhaseLocation = GL46C.glGetUniformLocation(mainProgram, "RainPhase");
        rainDropSettingsLocation = GL46C.glGetUniformLocation(mainProgram, "RainDropSettings");
        rainTrailSamplerLocation = GL46C.glGetUniformLocation(mainProgram, "RainTrailSampler");
        rainNormalSamplerLocation = GL46C.glGetUniformLocation(mainProgram, "RainNormalSampler");
        rainAtlasLocation = GL46C.glGetUniformLocation(mainProgram, "HasRainAtlas");
        rainUpLocation = GL46C.glGetUniformLocation(mainProgram, "RainUp");
        environmentUpLocation = GL46C.glGetUniformLocation(mainProgram, "EnvironmentUp");
        faceShadingLocation = GL46C.glGetUniformLocation(mainProgram, "FaceShading");
        weatherMasks = new SurfaceWeatherMaskUniforms(mainProgram);
        surfaceCanvasSampler = GL46C.glGetUniformLocation(mainProgram, "mmdSurfaceCanvas");
        surfaceCanvasFlags = GL46C.glGetUniformLocation(mainProgram, "mmdSurfaceCanvasFlags");
        surfaceDecals = new SurfaceCanvasUniforms(mainProgram);
        int textureUnits = GL46C.glGetInteger(GL46C.GL_MAX_TEXTURE_IMAGE_UNITS);
        int previous = GL46C.glGetInteger(GL46C.GL_CURRENT_PROGRAM);
        GL46C.glUseProgram(mainProgram);
        try {
            surfaceDecals.setUnits(SurfaceDecalGrid.TOON_DATA_UNIT,
                    textureUnits > SurfaceDecalGrid.TOON_STRIP_UNIT ? SurfaceDecalGrid.TOON_STRIP_UNIT : -1);
            // Even disabled sampler2D uniforms must not alias the sampler2DArray canvas.
            GL46C.glUniform1i(surfaceCanvasSampler, SurfaceCanvasBindings.TOON_TEXTURE_UNIT);
            pbrTextures.setUnits(7, 8, 9, 10);
        } finally {
            GL46C.glUseProgram(previous);
        }
        mainCutouts = new SurfaceCutoutUniforms(mainProgram, SurfaceCutoutUniforms.GRID_UNIT, SurfaceCutoutUniforms.TABLE_UNIT);
        outlineCutouts = new SurfaceCutoutUniforms(outlineProgram, SurfaceCutoutUniforms.GRID_UNIT, SurfaceCutoutUniforms.TABLE_UNIT);
        outlineRainReferenceLocation = GL46C.glGetUniformLocation(outlineProgram, "HasRainReference");
        materialNoRainLocation = GL46C.glGetUniformLocation(mainProgram, "MaterialNoRain");
        translucentPassLocation = GL46C.glGetUniformLocation(mainProgram, "MaterialPass");
        materialAlphaLocation = GL46C.glGetUniformLocation(mainProgram, "MaterialAlpha");
        pmxMaterialLocation = GL46C.glGetUniformLocation(mainProgram, "PmxMaterial");
        materialDiffuseLocation = GL46C.glGetUniformLocation(mainProgram, "MaterialDiffuse");
        materialAmbientLocation = GL46C.glGetUniformLocation(mainProgram, "MaterialAmbient");
        materialSpecularLocation = GL46C.glGetUniformLocation(mainProgram, "MaterialSpecular");

        outlineProjMatLocation = GL46C.glGetUniformLocation(outlineProgram, "ProjMat");
        outlineModelViewMatLocation = GL46C.glGetUniformLocation(outlineProgram, "ModelViewMat");
        outlineWidthLocation = GL46C.glGetUniformLocation(outlineProgram, "OutlineWidth");
        outlineColorLocation = GL46C.glGetUniformLocation(outlineProgram, "OutlineColor");
        outlineSampler0Location = GL46C.glGetUniformLocation(outlineProgram, "Sampler0");
        outlineMaterialLocation = GL46C.glGetUniformLocation(outlineProgram, "MaterialEdge");
        outlineHasDiffuseLocation = GL46C.glGetUniformLocation(outlineProgram, "HasDiffuse");
        cameraFadeLocation = GL46C.glGetUniformLocation(mainProgram, "CameraFadeParams");
        outlineCameraFadeLocation = GL46C.glGetUniformLocation(outlineProgram, "CameraFadeParams");
        faceBlendRangeLocation = GL46C.glGetUniformLocation(mainProgram, "FaceBlendRange");
        faceColorMatchLocation = GL46C.glGetUniformLocation(mainProgram, "FaceColorMatch");
        neckBlendBoundsLocation = GL46C.glGetUniformLocation(mainProgram, "NeckBlendBounds");
        faceEllipsoidCenterLocation = GL46C.glGetUniformLocation(mainProgram, "FaceEllipsoidCenter");
        faceEllipsoidInvRadiiLocation = GL46C.glGetUniformLocation(mainProgram, "FaceEllipsoidInvRadii");
        faceNormalMatrixLocation = GL46C.glGetUniformLocation(mainProgram, "FaceNormalMatrix");
        toonWidthLocation = GL46C.glGetUniformLocation(mainProgram, "ToonWidth");
        toonStyleParamsLocation = GL46C.glGetUniformLocation(mainProgram, "ToonStyleParams");
        faceStyleParamsLocation = GL46C.glGetUniformLocation(mainProgram, "FaceStyleParams");
    }

    private void initCommonAttributes() {

        positionLocation = GL46C.glGetAttribLocation(mainProgram, "Position");
        normalLocation = GL46C.glGetAttribLocation(mainProgram, "Normal");
        uv0Location = GL46C.glGetAttribLocation(mainProgram, "UV0");

        outlinePositionLocation = GL46C.glGetAttribLocation(outlineProgram, "Position");
        outlineNormalLocation = GL46C.glGetAttribLocation(outlineProgram, "Normal");
        outlineUv0Location = GL46C.glGetAttribLocation(outlineProgram, "UV0");
    }

    protected int compileProgram(String vertexSource, String fragmentSource, String name) {
        return ShaderCompiler.compileRenderProgram(vertexSource, fragmentSource, name);
    }

    public void useMain() {
        if (mainProgram > 0) {
            GL46C.glUseProgram(mainProgram);
            GL46C.glUniform1i(sphereSamplerLocation, 3);
            GL46C.glUniform1i(toonSamplerLocation, 4);
            // Row Y of view-to-world is world up expressed in view space.
            var invView = RenderSystem.getInverseViewRotationMatrix();
            GL46C.glUniform3f(environmentUpLocation, invView.m01(), invView.m11(), invView.m21());
            GL46C.glUniform1i(rainTrailSamplerLocation, 5);
            GL46C.glUniform1i(rainNormalSamplerLocation, 6);
        }
    }

    public void bindSurfaceRain(SurfaceRain rain) {
        GL46C.glUniform1f(surfaceRainLocation, rain == null ? 0f : rain.wetness());
        GL46C.glUniform1f(snowSpecksLocation, rain == null ? 0f : rain.snowSpecks());
        float density = ConfigManager.getRainDropDensity();
        sampleRainAtlas = rainAtlas != null && rain != null && rain.referenceBuffer() != 0
                && (Math.max(rain.droplets(), rain.snowSpecks()) >= 0.005f || rain.hasWater()) && density > 0f;
        GL46C.glUniform1i(rainAtlasLocation, sampleRainAtlas ? 1 : 0);
        if (rain == null) return;
        int buffer = rain.buffer();
        GL46C.glUniform1f(rainDropletsLocation, rain.droplets());
        GL46C.glUniform1i(rainMeshLocation, buffer == 0 ? 0 : 1);
        GL46C.glUniform1f(rainPhaseLocation, rain.phase());
        GL46C.glUniform2f(rainDropSettingsLocation, ConfigManager.getRainDropSize(), density);
        var up = rain.up();
        GL46C.glUniform3f(rainUpLocation, up.x, up.y, up.z);
        if (buffer != 0) {
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, buffer);
            GL46C.glVertexAttribPointer(4, 1, GL46C.GL_FLOAT, false, 0, 0);
            GL46C.glEnableVertexAttribArray(4);
        }
    }

    RainAtlas sampledRainAtlas() {
        return sampleRainAtlas ? rainAtlas : null;
    }

    private SurfaceWeatherMaskUniforms weatherMasks;
    private int surfaceCanvasSampler, surfaceCanvasFlags;
    private SurfaceCanvasUniforms surfaceDecals;
    private UUID canvasEntity;
    private String canvasModel;
    private SurfaceCutoutUniforms mainCutouts;
    private SurfaceCutoutUniforms outlineCutouts;
    private int outlineRainReferenceLocation;

    public void selectSurfaceWeatherMasks(Entity entity, String model) {
        var cutouts = SurfaceCutoutApi.forDraw(entity);
        mainCutouts.select(entity, cutouts, model);
        outlineCutouts.select(entity, cutouts, model);
        weatherMasks.select(SurfaceWeatherMaskApi.forDraw(entity, model));
        weatherMasks.selectWater(entity == null ? null : SurfaceWeatherMaskApi.waterForDraw(entity, model));
        canvasEntity = entity == null ? null : entity.getUUID();
        canvasModel = model;
    }

    public void bindMaterial(ModelMaterial material, float alpha) {
        SurfaceCanvasBindings.bind(canvasEntity, canvasModel, material.name, surfaceCanvasSampler, surfaceCanvasFlags, surfaceDecals);
        weatherMasks.bind(material.materialIndex);
        mainCutouts.bind(material.name);
        GL46C.glUniform1i(faceShadingLocation, material.faceShading());
        GL46C.glUniform1i(materialNoRainLocation, material.noRain ? 1 : 0);
        GL46C.glUniform1f(materialAlphaLocation, alpha);
        GL46C.glUniform1i(pmxMaterialLocation, material.pmx == null ? 0 : 1);
        if (material.pmx != null) {
            float[] values = material.pmx.values();
            GL46C.glUniform3f(materialDiffuseLocation, values[0], values[1], values[2]);
            GL46C.glUniform3f(materialAmbientLocation, values[3], values[4], values[5]);
            GL46C.glUniform4f(materialSpecularLocation, values[6], values[7], values[8], values[9]);
        }
        GL46C.glUniform1i(sphereModeLocation, material.sphereMode);
        GL46C.glUniform1i(hasToonLocation, material.toonTexture == 0 ? 0 : 1);
        GL46C.glUniform1f(autoToonWarmthLocation, material.autoToonWarmth());
        GL46C.glUniform1i(hasDiffuseLocation, material.tex == 0 ? 0 : 1);
        GL46C.glUniform1i(parallaxLocation, material.pupilParallax ? 1 : 0);
        GL46C.glUniform2f(faceBlendRangeLocation, material.faceBlendLowerY(), material.faceBlendUpperY());
        if (faceColorMatchLocation >= 0) {
            GL46C.glUniform3f(faceColorMatchLocation, material.faceColorMatchR(), material.faceColorMatchG(), material.faceColorMatchB());
        }
        if (neckBlendBoundsLocation >= 0) {
            GL46C.glUniform4f(neckBlendBoundsLocation, material.neckBlendCenterX(), material.neckBlendCenterZ(),
                    material.neckBlendInnerRadius(), material.neckBlendOuterRadius());
        }
        if (faceEllipsoidCenterLocation >= 0) {
            GL46C.glUniform3f(faceEllipsoidCenterLocation, material.faceEllipsoidCenterX(),
                    material.faceEllipsoidCenterY(), material.faceEllipsoidCenterZ());
        }
        if (faceEllipsoidInvRadiiLocation >= 0) {
            GL46C.glUniform3f(faceEllipsoidInvRadiiLocation, material.faceEllipsoidInvRadiusX(),
                    material.faceEllipsoidInvRadiusY(), material.faceEllipsoidInvRadiusZ());
        }
        bindAuxiliaryTextures(material.sphereTexture, material.toonTexture);
        pbrTextures.bind(material);
    }

    public void bindRainReference(int referenceBuffer) {
        bindReference(rainReferenceLocation, referenceBuffer);
    }

    public void bindOutlineRainReference(int referenceBuffer) {
        bindReference(outlineRainReferenceLocation, referenceBuffer);
    }

    private static void bindReference(int location, int referenceBuffer) {
        GL46C.glUniform1i(location, referenceBuffer == 0 ? 0 : 1);
        if (referenceBuffer == 0) {
            GL46C.glDisableVertexAttribArray(5);
            return;
        }
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, referenceBuffer);
        GL46C.glVertexAttribPointer(5, 3, GL46C.GL_FLOAT, false, 0, 0);
        GL46C.glEnableVertexAttribArray(5);
    }

    public void setCameraFadeParams(float nearStart, float nearEnd, float entityAlpha) {
        if (cameraFadeLocation >= 0) {
            GL46C.glUniform3f(cameraFadeLocation, nearStart, nearEnd, entityAlpha);
        }
    }

    public void setOutlineCameraFadeParams(float nearStart, float nearEnd, float entityAlpha) {
        if (outlineCameraFadeLocation >= 0) {
            GL46C.glUniform3f(outlineCameraFadeLocation, nearStart, nearEnd, entityAlpha);
        }
    }

    public void setTranslucentPass(boolean translucent) {
        GL46C.glUniform1i(translucentPassLocation, translucent ? 1 : 0);
    }

    public void restoreSurfaceCanvas() { SurfaceCanvasBindings.restore(); }
    public void bindSurfaceCanvas(UUID entity, String model) {
        SurfaceCanvasBindings.bind(entity, model, "*", surfaceCanvasSampler, surfaceCanvasFlags, surfaceDecals);
    }

    public void bindSurfaceCanvas(UUID entity, String model, String materialName) {
        SurfaceCanvasBindings.bind(entity, model, materialName, surfaceCanvasSampler, surfaceCanvasFlags, surfaceDecals);
    }

    public void setFaceDecalPass() {
        GL46C.glUniform1i(translucentPassLocation, 2);
    }

    public void bindOutlineMaterial(ModelMaterial material, float alpha, float width) {
        outlineCutouts.bind(material.name);
        GL46C.glUniform1i(outlineHasDiffuseLocation, material.tex == 0 ? 0 : 1);
        if (material.pmx == null) {
            setOutlineWidth(width);
            GL46C.glUniform4f(outlineMaterialLocation, 1.0f, 1.0f, 1.0f, alpha);
        } else {
            float[] values = material.pmx.values();
            setOutlineWidth(width * material.pmx.edgeScale());
            GL46C.glUniform4f(outlineMaterialLocation, values[10], values[11], values[12], alpha * values[13]);
        }
    }

    public static void bindAuxiliaryTextures(int sphere, int toon) {
        RenderSystem.activeTexture(GL46C.GL_TEXTURE3);
        GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, sphere);
        RenderSystem.activeTexture(GL46C.GL_TEXTURE4);
        GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, toon);
        RenderSystem.activeTexture(GL46C.GL_TEXTURE0);
    }

    public void useOutline() {
        if (outlineProgram > 0) {
            GL46C.glUseProgram(outlineProgram);
        }
    }

    public void setProjectionMatrix(FloatBuffer matrix) {
        if (projMatLocation >= 0) {
            matrix.position(0);
            GL46C.glUniformMatrix4fv(projMatLocation, false, matrix);
        }
    }

    public void setModelViewMatrix(FloatBuffer matrix) {
        if (modelViewMatLocation >= 0) {
            matrix.position(0);
            GL46C.glUniformMatrix4fv(modelViewMatLocation, false, matrix);
        }
    }

    public void setSampler0(int textureUnit) {
        if (sampler0Location >= 0) {
            GL46C.glUniform1i(sampler0Location, textureUnit);
        }
    }

    public void setEntityGlowing(boolean glowing) {
        GL46C.glUniform1i(entityGlowingLocation, glowing ? 1 : 0);
    }

    public void setLightIntensity(float intensity) {
        if (lightIntensityLocation >= 0) {
            GL46C.glUniform1f(lightIntensityLocation, intensity);
        }
    }

    public void setToonLevels(int levels) {
        if (toonLevelsLocation >= 0) {
            GL46C.glUniform1i(toonLevelsLocation, Math.max(2, Math.min(5, levels)));
        }
    }

    public void setToonStyle(ToonStyle style, int levels) {
        ToonStyle resolved = style != null ? style : ToonStyle.ANIME_CEL;
        int clampedLevels = Math.max(2, Math.min(5, levels));
        if (toonWidthLocation >= 0) {
            GL46C.glUniform1f(toonWidthLocation, resolved.celEdgeWidth(clampedLevels));
        }
        if (toonStyleParamsLocation >= 0) {
            GL46C.glUniform4f(toonStyleParamsLocation,
                    resolved.multiBandThreshold(),
                    resolved.multiBandDepth(clampedLevels),
                    resolved.pmxToonBlend(),
                    resolved.pmxToonBlurScale());
        }
        if (faceStyleParamsLocation >= 0) {
            GL46C.glUniform2f(faceStyleParamsLocation,
                    resolved.faceSmoothNormalWeight(),
                    resolved.faceShadowStrength());
        }
    }

    public void setFaceNormalMatrix(Matrix3f matrix) {
        if (faceNormalMatrixLocation >= 0 && matrix != null) {
            try (var stack = MemoryStack.stackPush()) {
                GL46C.glUniformMatrix3fv(faceNormalMatrixLocation, false, matrix.get(stack.mallocFloat(9)));
            }
        }
    }

    public void setRimLight(float power, float intensity) {
        if (rimPowerLocation >= 0) {
            GL46C.glUniform1f(rimPowerLocation, power);
        }
        if (rimIntensityLocation >= 0) {
            GL46C.glUniform1f(rimIntensityLocation, intensity);
        }
    }

    public void setShadowColor(float r, float g, float b) {
        if (shadowColorLocation >= 0) {
            GL46C.glUniform3f(shadowColorLocation, r, g, b);
        }
    }

    public void setSpecular(float power, float intensity) {
        if (specularPowerLocation >= 0) {
            GL46C.glUniform1f(specularPowerLocation, power);
        }
        if (specularIntensityLocation >= 0) {
            GL46C.glUniform1f(specularIntensityLocation, intensity);
        }
    }

    public void setLightDirection(float x, float y, float z) {
        if (lightDirLocation >= 0) {
            GL46C.glUniform3f(lightDirLocation, x, y, z);
        }
    }

    void setBangsFade(float centerY, float invRadiusY, float amount) {
        if (bangsFadeLocation >= 0) GL46C.glUniform3f(bangsFadeLocation, centerY, invRadiusY, amount);
    }

    void setWorldKeyLight(float x, float y, float z, float weight) {
        if (worldKeyLightLocation >= 0) GL46C.glUniform4f(worldKeyLightLocation, x, y, z, weight);
    }

    public void setAlphaCutoff(float cutoff) {
        if (alphaCutoffLocation >= 0) {
            GL46C.glUniform1f(alphaCutoffLocation, cutoff);
        }
    }

    public void setOutlineProjectionMatrix(FloatBuffer matrix) {
        if (outlineProjMatLocation >= 0) {
            matrix.position(0);
            GL46C.glUniformMatrix4fv(outlineProjMatLocation, false, matrix);
        }
    }

    public void setOutlineModelViewMatrix(FloatBuffer matrix) {
        if (outlineModelViewMatLocation >= 0) {
            matrix.position(0);
            GL46C.glUniformMatrix4fv(outlineModelViewMatLocation, false, matrix);
        }
    }

    public void setOutlineWidth(float width) {
        if (outlineWidthLocation >= 0) {
            GL46C.glUniform1f(outlineWidthLocation, width);
        }
    }

    public void setOutlineColor(float r, float g, float b) {
        if (outlineColorLocation >= 0) {
            GL46C.glUniform3f(outlineColorLocation, r, g, b);
        }
    }

    public void setOutlineSampler0(int textureUnit) {
        if (outlineSampler0Location >= 0) {
            GL46C.glUniform1i(outlineSampler0Location, textureUnit);
        }
    }


    public int getMainProgram() { return mainProgram; }
    public int getOutlineProgram() { return outlineProgram; }

    public int getPositionLocation() { return positionLocation; }
    public int getNormalLocation() { return normalLocation; }
    public int getUv0Location() { return uv0Location; }

    public int getOutlinePositionLocation() { return outlinePositionLocation; }
    public int getOutlineNormalLocation() { return outlineNormalLocation; }
    public int getOutlineUv0Location() { return outlineUv0Location; }

    public boolean isInitialized() { return initialized; }

    public void cleanup() {
        sampleRainAtlas = false;
        if (rainAtlas != null) {
            rainAtlas.close();
            rainAtlas = null;
        }
        if (mainProgram > 0) {
            GL46C.glDeleteProgram(mainProgram);
            mainProgram = 0;
        }
        if (outlineProgram > 0) {
            GL46C.glDeleteProgram(outlineProgram);
            outlineProgram = 0;
        }
        initialized = false;
    }
}
