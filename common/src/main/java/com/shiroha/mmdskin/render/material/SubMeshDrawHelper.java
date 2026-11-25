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
                RenderSystem.setShaderTexture(0, textureId);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, textureId);
                lastBoundTexture = textureId;
            }

            if (binder != null) binder.bind(materialId, effectiveAlpha);
            long startPos = (long) beginIndex * indexElementSize;
            GL46C.glDrawElements(GL46C.GL_TRIANGLES, vertexCount, indexType, startPos);
        }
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
                RenderSystem.setShaderTexture(0, textureId);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, textureId);
                lastBoundTexture = textureId;
            }

            binder.bind(materialId, effectiveAlpha);
            long startPos = (long) beginIndex * indexElementSize;
            GL46C.glDrawElements(GL46C.GL_TRIANGLES, vertexCount, indexType, startPos);
        }
    }
}
