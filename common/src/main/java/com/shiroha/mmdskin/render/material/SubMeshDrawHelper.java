package com.shiroha.mmdskin.render.material;

import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL46C;

import java.nio.ByteBuffer;

/**
 * 子网格绘制公共逻辑。
 */
public final class SubMeshDrawHelper {

    private static final int SUB_MESH_STRIDE = 20;

    private SubMeshDrawHelper() {
    }

    @FunctionalInterface
    public interface TextureResolver {
        int resolve(int materialId);
    }

    @FunctionalInterface
    public interface AlphaResolver {
        float resolve(int materialId, float baseAlpha);
    }

    public static void draw(ByteBuffer subMeshDataBuf,
                            int subMeshCount,
                            int indexElementSize,
                            int indexType,
                            TextureResolver textureResolver,
                            AlphaResolver alphaResolver) {
        draw(subMeshDataBuf, subMeshCount, indexElementSize, indexType, textureResolver, alphaResolver, null);
    }

    @FunctionalInterface
    public interface MaterialBinder {
        void bind(int materialId, float alpha);
    }

    @FunctionalInterface
    public interface MaterialFilter {
        boolean include(int materialId, float alpha);
    }

    public static void draw(ByteBuffer subMeshDataBuf, int subMeshCount, int indexElementSize, int indexType,
                            TextureResolver textureResolver, AlphaResolver alphaResolver, MaterialBinder binder) {
        draw(subMeshDataBuf, subMeshCount, indexElementSize, indexType, textureResolver, alphaResolver, binder, null);
    }

    public static void draw(ByteBuffer subMeshDataBuf, int subMeshCount, int indexElementSize, int indexType,
                            TextureResolver textureResolver, AlphaResolver alphaResolver, MaterialBinder binder,
                            MaterialFilter filter) {
        RenderSystem.activeTexture(GL46C.GL_TEXTURE0);
        int lastBoundTexture = -1;

        for (int i = 0; i < subMeshCount; ++i) {
            int base = i * SUB_MESH_STRIDE;
            int materialId = subMeshDataBuf.getInt(base);
            int beginIndex = subMeshDataBuf.getInt(base + 4);
            int vertexCount = subMeshDataBuf.getInt(base + 8);
            float alpha = subMeshDataBuf.getFloat(base + 12);
            boolean visible = subMeshDataBuf.get(base + 16) != 0;
            boolean bothFace = subMeshDataBuf.get(base + 17) != 0;

            float effectiveAlpha = visible ? alphaResolver.resolve(materialId, alpha) : 0.0f;
            if (effectiveAlpha < 0.001f || filter != null && !filter.include(materialId, effectiveAlpha)) {
                continue;
            }

            if (bothFace) {
                RenderSystem.disableCull();
            } else {
                RenderSystem.enableCull();
            }

            int textureId = textureResolver.resolve(materialId);
            if (textureId != lastBoundTexture) {
                // Create the texture object on first bind before Iris sees its name via the DSA callback.
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, textureId);
                RenderSystem.setShaderTexture(0, textureId);
                lastBoundTexture = textureId;
            }

            if (binder != null) binder.bind(materialId, effectiveAlpha);
            long startPos = (long) beginIndex * indexElementSize;
            GL46C.glDrawElements(GL46C.GL_TRIANGLES, vertexCount, indexType, startPos);
        }
    }

    public static boolean hasVisibleFaceShadow(ModelMaterial[] materials, ByteBuffer meshes, int count,
                                               AlphaResolver alpha) {
        boolean shadow = false, face = false;
        for (int i = 0; i < count; i++) {
            int base = i * SUB_MESH_STRIDE;
            if (meshes.get(base + 16) == 0) continue;
            int id = meshes.getInt(base);
            ModelMaterial material = materials[id];
            if (material.isFaceShadowOverlay()) shadow |= alpha.resolve(id, meshes.getFloat(base + 12)) >= 0.001f;
            else if (material.faceShading() == 1) face |= alpha.resolve(id, meshes.getFloat(base + 12)) >= 0.99f;
            if (face && shadow) return true;
        }
        return false;
    }

    /** Composite authored face shadows before hair, leaving the face's depth in place. */
    public static void drawFaceLayers(ModelMaterial[] materials, ByteBuffer meshes, int count, int indexSize,
                                      int indexType, TextureResolver textures, AlphaResolver alpha,
                                      MaterialBinder binder, MaterialFilter filter, MaterialBinder shadowBinder) {
        if (!hasVisibleFaceShadow(materials, meshes, count, alpha)) {
            draw(meshes, count, indexSize, indexType, textures, alpha, binder, filter);
            return;
        }
        draw(meshes, count, indexSize, indexType, textures, alpha, binder,
                (id, a) -> materials[id].faceShading() != 0 && (filter == null || filter.include(id, a)));
        boolean writeDepth = GL46C.glGetBoolean(GL46C.GL_DEPTH_WRITEMASK);
        try {
            RenderSystem.depthMask(false);
            draw(meshes, count, indexSize, indexType, textures, alpha, shadowBinder,
                    (id, a) -> materials[id].isFaceShadowOverlay());
        } finally {
            RenderSystem.depthMask(writeDepth);
        }
        draw(meshes, count, indexSize, indexType, textures, alpha, binder, (id, a) ->
                materials[id].faceShading() == 0 && !materials[id].isFaceShadowOverlay()
                        && (filter == null || filter.include(id, a)));
    }

    /** Draw solid rain coverage without changing RenderSystem's cached texture or cull state. */
    public static void drawRainOccluders(ByteBuffer meshes, int count, int indexBytes, int indexType,
                                         TextureResolver textures, AlphaResolver alpha,
                                         int opacityUniform, int texturedUniform) {
        int lastTexture = -1;
        for (int i = 0; i < count; i++) {
            int base = i * SUB_MESH_STRIDE;
            if (meshes.get(base + 16) == 0) continue;
            int material = meshes.getInt(base);
            float opacity = alpha.resolve(material, meshes.getFloat(base + 12));
            if (opacity < 0.50f) continue;

            int texture = textures.resolve(material);
            if (texture != lastTexture) {
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, texture);
                GL46C.glUniform1i(texturedUniform, texture != 0 ? 1 : 0);
                lastTexture = texture;
            }
            GL46C.glUniform1f(opacityUniform, opacity);
            GL46C.glDrawElements(GL46C.GL_TRIANGLES, meshes.getInt(base + 8), indexType,
                    (long) meshes.getInt(base + 4) * indexBytes);
        }
    }

    public static void drawOutline(ByteBuffer subMeshDataBuf,
                                   int subMeshCount,
                                   int indexElementSize,
                                   int indexType,
                                   TextureResolver textureResolver,
                                   AlphaResolver alphaResolver,
                                   MaterialBinder binder) {
        RenderSystem.activeTexture(GL46C.GL_TEXTURE0);
        int lastBoundTexture = -1;

        for (int i = 0; i < subMeshCount; ++i) {
            int base = i * SUB_MESH_STRIDE;
            int materialId = subMeshDataBuf.getInt(base);
            int beginIndex = subMeshDataBuf.getInt(base + 4);
            int vertexCount = subMeshDataBuf.getInt(base + 8);
            float alpha = subMeshDataBuf.getFloat(base + 12);
            boolean visible = subMeshDataBuf.get(base + 16) != 0;

            float effectiveAlpha = visible ? alphaResolver.resolve(materialId, alpha) : 0.0f;
            if (effectiveAlpha < 0.001f) {
                continue;
            }

            int textureId = textureResolver.resolve(materialId);
            if (textureId != lastBoundTexture) {
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, textureId);
                RenderSystem.setShaderTexture(0, textureId);
                lastBoundTexture = textureId;
            }

            binder.bind(materialId, effectiveAlpha);
            long startPos = (long) beginIndex * indexElementSize;
            GL46C.glDrawElements(GL46C.GL_TRIANGLES, vertexCount, indexType, startPos);
        }
    }
}
