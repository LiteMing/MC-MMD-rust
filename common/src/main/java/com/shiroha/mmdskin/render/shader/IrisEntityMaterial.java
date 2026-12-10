package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import com.shiroha.mmdskin.api.SurfaceWeatherMaskApi;
import com.shiroha.mmdskin.render.shader.SurfaceCanvasBindings;
import net.minecraft.world.entity.Entity;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.config.ToonStyle;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.WeakHashMap;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.util.Mth;
import org.apache.logging.log4j.LogManager;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.opengl.GL46C.*;

/** A draw scope for the material uniforms on Iris's shared entity program. */
public final class IrisEntityMaterial {
    private static final WeakHashMap<ShaderInstance, IrisEntityMaterial> PROGRAMS = new WeakHashMap<>();
    private static RainAtlas atlas;
    private static boolean atlasLoadAttempted;

    private final int program;
    private final int enabled;
    private int projection, outlineWidth, edgeColor, cameraFade, toonEnabled, statusLightLocation, glowingLocation;
    private boolean glowing;
    private int modelView, normalMatrixLocation, shading, faceRange, faceColorMatch, diffuse, hasDiffuse, alpha, toonWidth, shadowColor, lightDirection;
    private int neckBlendBounds, faceEllipsoidCenter, faceEllipsoidInvRadii, faceNormalMatrixLocation, toonStyleParams, faceStyleParams;
    private int rainUp, hasAtlas, hasReference, hasMesh, noRain, wetness, droplets, snow, phase, dropSettings;
    private int trailSampler, normalSampler, referenceAttribute, waterAttribute;
    private int toonSampler, hasToon, autoToonWarmth;
    private final Matrix4f view = new Matrix4f();
    private final Matrix3f normalMatrix = new Matrix3f();
    private final Matrix3f headRotation = new Matrix3f();
    private final Matrix3f faceNormalMatrix = new Matrix3f();
    private final Vector3f transformed = new Vector3f();
    // 0 rain trail, 1 rain normal, 2 Toon, 3-6 PBR, 7 surface canvas, 8-9 cutout grid and table, 10 erosion,
    // 11 decal grid, 12 decal strip texture.
    private final int[] textureUnits = {-1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1};
    private PbrTextureBindings pbrTextures;
    private final int[] savedTextures = new int[textureUnits.length];
    private final int[] savedSamplers = new int[textureUnits.length];
    private boolean unitsResolved, atlasBound, toonBound, referenceBound, waterBound;
    private int boundToonTexture;
    private int canvasSampler, canvasFlags;
    private SurfaceCanvasUniforms decals;
    private java.util.UUID canvasEntity;
    private String canvasModel;

    private IrisEntityMaterial(ShaderInstance shader) {
        program = shader.getId();
        enabled = location("mmdMaterialEnabled");
        if (enabled < 0) return;
        modelView = location("mmdModelView");
        normalMatrixLocation = location("mmdNormalMatrix");
        projection = location("mmdProjection");
        outlineWidth = location("mmdOutlineWidth");
        edgeColor = location("mmdEdgeColor");
        cameraFade = location("mmdCameraFade");
        toonEnabled = location("mmdToonEnabled");
        statusLightLocation = location("mmdStatusLight");
        glowingLocation = location("mmdEntityGlowing");
        shading = location("mmdFaceShading");
        faceRange = location("mmdFaceBlendRange");
        faceColorMatch = location("mmdFaceColorMatch");
        neckBlendBounds = location("mmdNeckBlendBounds");
        faceEllipsoidCenter = location("mmdFaceEllipsoidCenter");
        faceEllipsoidInvRadii = location("mmdFaceEllipsoidInvRadii");
        faceNormalMatrixLocation = location("mmdFaceNormalMatrix");
        toonStyleParams = location("mmdToonStyleParams");
        faceStyleParams = location("mmdFaceStyleParams");
        diffuse = location("mmdDiffuse");
        hasDiffuse = location("mmdHasDiffuse");
        alpha = location("mmdMaterialAlpha");
        toonWidth = location("mmdToonWidth");
        shadowColor = location("mmdShadowColor");
        lightDirection = location("mmdLightDirection");
        rainUp = location("mmdRainUp");
        hasAtlas = location("HasRainAtlas");
        hasReference = location("HasRainReference");
        hasMesh = location("HasRainMesh");
        canvasSampler = location("mmdSurfaceCanvas");
        canvasFlags = location("mmdSurfaceCanvasFlags");
        decals = new SurfaceCanvasUniforms(program);
        weatherMasks = new SurfaceWeatherMaskUniforms(program);
        cutouts = new SurfaceCutoutUniforms(program);
        noRain = location("MaterialNoRain");
        wetness = location("RainWetness");
        droplets = location("RainDroplets");
        snow = location("SnowSpecks");
        phase = location("RainPhase");
        dropSettings = location("RainDropSettings");
        trailSampler = location("RainTrailSampler");
        normalSampler = location("RainNormalSampler");
        toonSampler = location("mmdToonSampler");
        hasToon = location("mmdHasToon");
        pbrTextures = new PbrTextureBindings(program);
        autoToonWarmth = location("mmdAutoToonWarmth");
        referenceAttribute = glGetAttribLocation(program, "mmdRainReference");
        waterAttribute = glGetAttribLocation(program, "mmdSurfaceWater");
    }

    public static IrisEntityMaterial forShader(ShaderInstance shader) {
        if (shader == null) return null;
        var material = PROGRAMS.computeIfAbsent(shader, IrisEntityMaterial::new);
        return material.enabled < 0 ? null : material;
    }

    private int location(String name) {
        return glGetUniformLocation(program, name);
    }

    public void begin(FloatBuffer modelViewMatrix, FloatBuffer projectionMatrix, Vector3f modelLight,
                      int reference, SurfaceRain weather, ToonRenderHelper.CameraFadeParams fade) {
        begin(modelViewMatrix, projectionMatrix, modelLight, reference, weather, fade, 0L);
    }

    public void begin(FloatBuffer modelViewMatrix, FloatBuffer projectionMatrix, Vector3f modelLight,
                      int reference, SurfaceRain weather, ToonRenderHelper.CameraFadeParams fade, long modelHandle) {
        begin(modelViewMatrix, projectionMatrix, modelLight, reference, weather, fade, modelHandle, Long.MIN_VALUE);
    }

    public void begin(FloatBuffer modelViewMatrix, FloatBuffer projectionMatrix, Vector3f modelLight,
                      int reference, SurfaceRain weather, ToonRenderHelper.CameraFadeParams fade,
                      long modelHandle, long updateRevision) {
        begin(modelViewMatrix, projectionMatrix, modelLight, reference, weather, fade, modelHandle, updateRevision, 0.0f, false);
    }

    public void begin(FloatBuffer modelViewMatrix, FloatBuffer projectionMatrix, Vector3f modelLight,
                      int reference, SurfaceRain weather, ToonRenderHelper.CameraFadeParams fade,
                      long modelHandle, long updateRevision, float statusLight, boolean glowing) {
        this.glowing = glowing;
        glUniform1i(glowingLocation, glowing ? 1 : 0);
        glUniform1f(statusLightLocation, statusLight);
        glUniformMatrix4fv(modelView, false, modelViewMatrix);
        glUniformMatrix4fv(projection, false, projectionMatrix);
        glUniform3f(cameraFade, fade.nearStart(), fade.nearEnd(), fade.entityAlpha());
        glUniform1i(toonEnabled, ConfigManager.isToonRenderingEnabled() ? 1 : 0);
        view.set(modelViewMatrix).normal(normalMatrix);
        if (modelHandle != 0L) {
            ToonRenderHelper.resolveHeadRotationMatrix(modelHandle, updateRevision, headRotation);
        } else {
            headRotation.identity();
        }
        faceNormalMatrix.set(normalMatrix).mul(headRotation);
        try (var stack = MemoryStack.stackPush()) {
            var matBuf = stack.mallocFloat(9);
            glUniformMatrix3fv(normalMatrixLocation, false, normalMatrix.get(matBuf));
            if (faceNormalMatrixLocation >= 0) {
                matBuf.clear();
                glUniformMatrix3fv(faceNormalMatrixLocation, false, faceNormalMatrix.get(matBuf));
            }
        }
        normalMatrix.transform(modelLight, transformed);
        glUniform3f(lightDirection, transformed.x, transformed.y, transformed.z);
        if (weather != null) normalMatrix.transform(weather.up(), transformed);
        else transformed.set(0, 1, 0);
        glUniform3f(rainUp, transformed.x, transformed.y, transformed.z);

        int levels = ConfigManager.getToonLevels();
        ToonStyle style = ConfigManager.getToonStyle();
        glUniform1f(toonWidth, style.celEdgeWidth(levels));
        if (toonStyleParams >= 0) {
            glUniform4f(toonStyleParams, style.multiBandThreshold(), style.multiBandDepth(levels),
                    style.pmxToonBlend(), style.pmxToonBlurScale());
        }
        if (faceStyleParams >= 0) {
            glUniform3f(faceStyleParams, style.faceSmoothNormalWeight(),
                    style.faceShadowStrength(), style.irisShadowFloorNdotL());
        }
        glUniform3f(shadowColor, ConfigManager.getToonShadowR(), ConfigManager.getToonShadowG(), ConfigManager.getToonShadowB());
        glUniform1f(wetness, weather == null ? 0 : weather.wetness());
        glUniform1f(droplets, weather == null ? 0 : weather.droplets());
        glUniform1f(snow, weather == null ? 0 : weather.snowSpecks());
        glUniform1f(phase, weather == null ? 0 : weather.phase());
        float density = ConfigManager.getRainDropDensity();
        glUniform2f(dropSettings, ConfigManager.getRainDropSize(), density);
        int water = weather == null ? 0 : weather.buffer();
        int previousBuffer = glGetInteger(GL_ARRAY_BUFFER_BINDING);
        try {
            referenceBound = bindAttribute(referenceAttribute, reference, 3);
            waterBound = bindAttribute(waterAttribute, water, 1);
        } finally {
            glBindBuffer(GL_ARRAY_BUFFER, previousBuffer);
        }
        glUniform1i(hasReference, referenceBound ? 1 : 0);
        glUniform1i(hasMesh, waterBound ? 1 : 0);

        // Iris has assigned its sampler uniforms in ShaderInstance.apply() by this point.
        if (!unitsResolved) resolveTextureUnits();
        if (referenceBound && weather != null && density > 0
                && (Math.max(weather.droplets(), weather.snowSpecks()) >= 0.005f || weather.hasWater())
                && textureUnits[1] >= 0 && loadAtlas()) {
            bindAtlas();
        }
        glUniform1i(hasAtlas, atlasBound ? 1 : 0);
        glUniform1i(hasToon, 0);
        glUniform1i(enabled, 1);
    }

    public void drawOutline(ModelMaterial[] materials, ByteBuffer meshes, int count, int indexSize,
                            int indexType, SubMeshDrawHelper.TextureResolver textures,
                            SubMeshDrawHelper.AlphaResolver alphaResolver) {
        float width = ConfigManager.getToonOutlineWidth();
        if (glowing || !ConfigManager.isToonRenderingEnabled() || !ConfigManager.isToonOutlineEnabled() || width <= 0f || outlineWidth < 0) return;
        boolean cull = glIsEnabled(GL_CULL_FACE);
        int cullMode = glGetInteger(GL_CULL_FACE_MODE);
        boolean depthWrite = glGetBoolean(GL_DEPTH_WRITEMASK);
        float r = ConfigManager.getToonOutlineR();
        float g = ConfigManager.getToonOutlineG();
        float b = ConfigManager.getToonOutlineB();
        try {
            // Use the same program and framebuffer as the body so the pack owns fog and MRTs.
            // Draw the back-face hull first. Body fragments then cover it at their
            // original depth, including where the pack blends its translucent pass.
            glDepthMask(false);
            glCullFace(GL_FRONT);
            glEnable(GL_CULL_FACE);
            SubMeshDrawHelper.drawOutline(meshes, count, indexSize, indexType, textures,
                    (id, baseAlpha) -> {
                        float opacity = alphaResolver.resolve(id, baseAlpha);
                        return ToonRenderHelper.hasOutline(materials[id], opacity) ? opacity : 0f;
                    }, (id, opacity) -> {
                        ModelMaterial material = materials[id];
                        cutouts.bind(material.name);
                        glUniform1i(hasDiffuse, material.tex != 0 ? 1 : 0);
                        if (material.pmx == null) {
                            glUniform1f(outlineWidth, width);
                            glUniform4f(edgeColor, r, g, b, opacity);
                        } else {
                            float[] pmx = material.pmx.values();
                            glUniform1f(outlineWidth, width * material.pmx.edgeScale());
                            glUniform4f(edgeColor, r * pmx[10], g * pmx[11], b * pmx[12], opacity * pmx[13]);
                        }
                    });
        } finally {
            glUniform1f(outlineWidth, 0f);
            if (!cull) glDisable(GL_CULL_FACE);
            glCullFace(cullMode);
            glDepthMask(depthWrite);
        }
    }

    private static boolean bindAttribute(int location, int buffer, int components) {
        if (location < 0 || buffer == 0) return false;
        glBindBuffer(GL_ARRAY_BUFFER, buffer);
        glVertexAttribPointer(location, components, GL_FLOAT, false, 0, 0);
        glEnableVertexAttribArray(location);
        return true;
    }

    private SurfaceWeatherMaskUniforms weatherMasks;
    private SurfaceCutoutUniforms cutouts;

    public void selectSurfaceWeatherMasks(Entity entity, String model) {
        cutouts.select(entity, SurfaceCutoutApi.forDraw(entity), model);
        weatherMasks.select(SurfaceWeatherMaskApi.forDraw(entity, model));
        weatherMasks.selectWater(entity == null ? null : SurfaceWeatherMaskApi.waterForDraw(entity, model));
        canvasEntity = entity == null ? null : entity.getUUID();
        canvasModel = model;
    }

    public void bindMaterial(ModelMaterial material, float opacity) {
        weatherMasks.bind(material.materialIndex);
        cutouts.bind(material.name);
        glUniform1i(shading, material.faceShading());
        glUniform1i(noRain, material.noRain ? 1 : 0);
        glUniform1i(hasDiffuse, material.tex != 0 ? 1 : 0);
        glUniform1f(alpha, opacity);
        glUniform2f(faceRange, material.faceBlendLowerY(), material.faceBlendUpperY());
        if (faceColorMatch >= 0) {
            glUniform3f(faceColorMatch, material.faceColorMatchR(), material.faceColorMatchG(), material.faceColorMatchB());
        }
        if (neckBlendBounds >= 0) {
            glUniform4f(neckBlendBounds, material.neckBlendCenterX(), material.neckBlendCenterZ(),
                    material.neckBlendInnerRadius(), material.neckBlendOuterRadius());
        }
        if (faceEllipsoidCenter >= 0) {
            glUniform3f(faceEllipsoidCenter, material.faceEllipsoidCenterX(),
                    material.faceEllipsoidCenterY(), material.faceEllipsoidCenterZ());
        }
        if (faceEllipsoidInvRadii >= 0) {
            glUniform3f(faceEllipsoidInvRadii, material.faceEllipsoidInvRadiusX(),
                    material.faceEllipsoidInvRadiusY(), material.faceEllipsoidInvRadiusZ());
        }
        boolean sampleToon = textureUnits[2] >= 0 && material.toonTexture != 0 && material.faceShading() == 0;
        glUniform1i(hasToon, sampleToon ? 1 : 0);
        pbrTextures.bind(material);
        glUniform1f(autoToonWarmth, material.autoToonWarmth());
        if (sampleToon && (!toonBound || boundToonTexture != material.toonTexture)) {
            int active = glGetInteger(GL_ACTIVE_TEXTURE);
            if (!toonBound) {
                saveTextureUnit(2);
                toonBound = true;
            } else {
                glActiveTexture(GL_TEXTURE0 + textureUnits[2]);
            }
            glBindTexture(GL_TEXTURE_2D, material.toonTexture);
            glBindSampler(textureUnits[2], 0);
            boundToonTexture = material.toonTexture;
            glActiveTexture(active);
        }
        var values = material.pmx == null ? null : material.pmx.values();
        if (values == null) glUniform3f(diffuse, 1, 1, 1);
        else glUniform3f(diffuse, values[0], values[1], values[2]);
    }

    public int canvasTextureUnit() { return textureUnits[7]; }
    public int canvasSamplerLocation() { return canvasSampler; }
    public int canvasFlagsLocation() { return canvasFlags; }
    public SurfaceCanvasUniforms decalUniforms() { return decals; }

    public void end() {
        cutouts.clear();
        glUniform1i(enabled, 0);
        pbrTextures.restore();
        if (referenceBound) glDisableVertexAttribArray(referenceAttribute);
        if (waterBound) glDisableVertexAttribArray(waterAttribute);
        referenceBound = waterBound = false;
        if (atlasBound || toonBound) {
            int active = glGetInteger(GL_ACTIVE_TEXTURE);
            if (atlasBound) {
                restoreTextureUnit(0);
                restoreTextureUnit(1);
            }
            if (toonBound) restoreTextureUnit(2);
            glActiveTexture(active);
            atlasBound = toonBound = false;
        }
        SurfaceCanvasBindings.restore(textureUnits[7]);
    }

    private void resolveTextureUnits() {
        unitsResolved = true;
        boolean[] used = new boolean[glGetInteger(GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS)];
        Arrays.fill(used, 0, Math.min(3, used.length), true);
        try (var stack = MemoryStack.stackPush()) {
            var size = stack.mallocInt(1);
            var type = stack.mallocInt(1);
            int count = glGetProgrami(program, GL_ACTIVE_UNIFORMS);
            for (int i = 0; i < count; i++) {
                String name = glGetActiveUniform(program, i, size, type);
                if (!isSampler(type.get(0))) continue;
                int base = name.indexOf("[0]");
                for (int element = 0; element < size.get(0); element++) {
                    String sampler = base < 0 ? name : name.substring(0, base) + "[" + element + "]" + name.substring(base + 3);
                    int location = location(sampler);
                    if (location < 0 || location == trailSampler || location == normalSampler || location == toonSampler
                            || location == canvasSampler || location == cutouts.gridSamplerLocation()
                            || location == cutouts.tableSamplerLocation() || location == cutouts.erosionSamplerLocation()
                            || location == decals.dataSamplerLocation() || location == decals.stripSamplerLocation()) continue;
                    if (location == pbrTextures.normalSampler || location == pbrTextures.packedSampler
                            || location == pbrTextures.emissionSampler || location == pbrTextures.styleSampler) continue;
                    int unit = glGetUniformi(program, location);
                    if (unit >= 0 && unit < used.length) used[unit] = true;
                }
            }
        }

        int found = 0;
        for (int i = used.length - 1; i >= 3 && found < textureUnits.length; i--) {
            if (!used[i]) textureUnits[found++] = i;
        }
        if (found > 0) {
            // With only one free slot the model can still sample its Toon ramp.
            if (found == 1) textureUnits[2] = textureUnits[0];
            glUniform1i(trailSampler, textureUnits[0]);
            glUniform1i(normalSampler, found >= 2 ? textureUnits[1] : textureUnits[0]);
            glUniform1i(toonSampler, textureUnits[2] >= 0 ? textureUnits[2] : textureUnits[0]);
        }
        pbrTextures.setUnits(textureUnits[3], textureUnits[4], textureUnits[5], textureUnits[6]);
        // Without two spare units the pack program keeps the 24-hole uniform loop.
        cutouts.setUnits(textureUnits[8], textureUnits[9]);
        cutouts.setErosionUnit(textureUnits[10]);
        // Without a spare unit for it the pack program keeps the newest 24 preset decals in uniforms.
        decals.setUnits(textureUnits[11], textureUnits[12]);
        if (found < 2) LogManager.getLogger().warn("Iris entity program has too few unused texture units for the MMD rain atlas");
    }

    private static boolean isSampler(int type) {
        return switch (type) {
            case GL_SAMPLER_1D, GL_SAMPLER_2D, GL_SAMPLER_3D, GL_SAMPLER_CUBE,
                 GL_SAMPLER_1D_SHADOW, GL_SAMPLER_2D_SHADOW, GL_SAMPLER_2D_RECT, GL_SAMPLER_2D_RECT_SHADOW,
                 GL_SAMPLER_1D_ARRAY, GL_SAMPLER_2D_ARRAY, GL_SAMPLER_BUFFER, GL_SAMPLER_1D_ARRAY_SHADOW,
                 GL_SAMPLER_2D_ARRAY_SHADOW, GL_SAMPLER_CUBE_SHADOW, GL_SAMPLER_CUBE_MAP_ARRAY,
                 GL_SAMPLER_CUBE_MAP_ARRAY_SHADOW, GL_SAMPLER_2D_MULTISAMPLE, GL_SAMPLER_2D_MULTISAMPLE_ARRAY,
                 GL_INT_SAMPLER_1D, GL_INT_SAMPLER_2D, GL_INT_SAMPLER_3D, GL_INT_SAMPLER_CUBE, GL_INT_SAMPLER_2D_RECT,
                 GL_INT_SAMPLER_1D_ARRAY, GL_INT_SAMPLER_2D_ARRAY, GL_INT_SAMPLER_BUFFER,
                 GL_INT_SAMPLER_CUBE_MAP_ARRAY, GL_INT_SAMPLER_2D_MULTISAMPLE, GL_INT_SAMPLER_2D_MULTISAMPLE_ARRAY,
                 GL_UNSIGNED_INT_SAMPLER_1D, GL_UNSIGNED_INT_SAMPLER_2D, GL_UNSIGNED_INT_SAMPLER_3D,
                 GL_UNSIGNED_INT_SAMPLER_CUBE, GL_UNSIGNED_INT_SAMPLER_2D_RECT, GL_UNSIGNED_INT_SAMPLER_1D_ARRAY,
                 GL_UNSIGNED_INT_SAMPLER_2D_ARRAY, GL_UNSIGNED_INT_SAMPLER_BUFFER, GL_UNSIGNED_INT_SAMPLER_CUBE_MAP_ARRAY,
                 GL_UNSIGNED_INT_SAMPLER_2D_MULTISAMPLE, GL_UNSIGNED_INT_SAMPLER_2D_MULTISAMPLE_ARRAY -> true;
            default -> false;
        };
    }

    private static boolean loadAtlas() {
        if (!atlasLoadAttempted) {
            atlasLoadAttempted = true;
            try {
                atlas = RainAtlas.load();
            } catch (IOException | RuntimeException e) {
                LogManager.getLogger().warn("Could not load the MMD rain atlas for Iris", e);
            }
        }
        return atlas != null;
    }

    private void bindAtlas() {
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        saveTextureUnit(0);
        saveTextureUnit(1);
        atlas.bind(textureUnits[0], textureUnits[1]);
        atlasBound = true;
        glActiveTexture(active);
    }

    private void saveTextureUnit(int index) {
        glActiveTexture(GL_TEXTURE0 + textureUnits[index]);
        savedTextures[index] = glGetInteger(GL_TEXTURE_BINDING_2D);
        savedSamplers[index] = glGetInteger(GL_SAMPLER_BINDING);
    }

    private void restoreTextureUnit(int index) {
        glActiveTexture(GL_TEXTURE0 + textureUnits[index]);
        glBindTexture(GL_TEXTURE_2D, savedTextures[index]);
        glBindSampler(textureUnits[index], savedSamplers[index]);
    }

    public static void clear() {
        PROGRAMS.clear();
        IrisShadowCutouts.clearPrograms();
        if (atlas != null) atlas.close();
        atlas = null;
        atlasLoadAttempted = false;
    }
}
