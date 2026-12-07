package com.shiroha.mmdskin.api;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.entity.NearbyMmdEntities;
import com.shiroha.mmdskin.player.render.PlayerBoneRenderFrame;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Vector3d;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;

/** PMX mesh intersection on the client render thread, after the target's draw in the current world pass. */
public final class ModelRaycastApi {
    private ModelRaycastApi() {}

    public record Hit(String modelId, int materialIndex, String materialName, int boneIndex, String boneName,
                      Vec3 worldPosition, Vec3 modelPosition, Vec3 restPosition, float fraction) {}

    public static Optional<Hit> raycast(LivingEntity entity,
                                        double sx, double sy, double sz, double ex, double ey, double ez) {
        return trace(entity, null, sx, sy, sz, ex, ey, ez);
    }

    /** Intersects PMX triangles. Texture alpha and fragment effects are outside the geometric query.
     * The rest hit can be passed directly to the surface patch APIs. */
    public static Optional<Hit> raycastModel(LivingEntity entity, String modelId,
                                             double sx, double sy, double sz, double ex, double ey, double ez) {
        if (modelId == null || modelId.isBlank()) return Optional.empty();
        return trace(entity, modelId, sx, sy, sz, ex, ey, ez);
    }

    private static Optional<Hit> trace(LivingEntity entity, String modelId,
                                       double sx, double sy, double sz, double ex, double ey, double ez) {
        if (!canRaycast(entity, sx, sy, sz, ex, ey, ez)) return Optional.empty();
        try {
            if (modelId == null) {
                modelId = NearbyMmdEntities.resolveModelName(entity, entity == Minecraft.getInstance().player);
                if (modelId == null) return Optional.empty();
            }
            var inverse = new Matrix4d();
            var draw = PlayerBoneRenderFrame.copySurfaceDraw(entity, modelId, inverse);
            if (draw == null) return Optional.empty();
            var a = inverse.transformPosition(new Vector3d(sx, sy, sz));
            var b = inverse.transformPosition(new Vector3d(ex, ey, ez));
            float[] ray = {(float) a.x, (float) a.y, (float) a.z, (float) b.x, (float) b.y, (float) b.z};
            for (float coordinate : ray) if (!Float.isFinite(coordinate)) return Optional.empty();
            float[] output = new float[8];

            var nativeFunc = NativeFunc.GetInst();
            int bone = hitBone(nativeFunc, draw, ray, output);
            if (bone < 0) return Optional.empty();
            int material = (int) output[7];
            var world = inverse.invert().transformPosition(new Vector3d(output[0], output[1], output[2]));
            if (!world.isFinite()) return Optional.empty();
            return Optional.of(new Hit(modelId, material, nativeFunc.GetMaterialName(draw.handle(), material),
                    bone, nativeFunc.GetBoneName(draw.handle(), bone), new Vec3(world.x, world.y, world.z),
                    new Vec3(output[0], output[1], output[2]), new Vec3(output[3], output[4], output[5]), output[6]));
        } catch (RuntimeException | LinkageError unavailable) {
            return Optional.empty();
        }
    }

    private static int hitBone(NativeFunc nativeFunc, PlayerBoneRenderFrame.SurfaceDraw draw,
                               float[] ray, float[] output) {
        if (draw.positionBuffer() == 0) {
            return nativeFunc.RaycastModelSurface(draw.handle(), ray, draw.hideHead(), output);
        }

        long vertices = nativeFunc.GetVertexCount(draw.handle());
        if (vertices <= 0 || vertices > Integer.MAX_VALUE / (3 * Float.BYTES)) return -1;
        int bytes = (int) vertices * 3 * Float.BYTES;
        // On-demand readback includes final vertex morphs, collider projection and GPU cloth.
        var positions = MemoryUtil.memAlloc(bytes);
        try {
            int previous = GL46C.glGetInteger(GL46C.GL_COPY_READ_BUFFER_BINDING);
            GL46C.glBindBuffer(GL46C.GL_COPY_READ_BUFFER, draw.positionBuffer());
            try {
                if (GL46C.glGetBufferParameteri64(GL46C.GL_COPY_READ_BUFFER, GL46C.GL_BUFFER_SIZE) < bytes) return -1;
                if (GL.getCapabilities().OpenGL42) {
                    GL46C.glMemoryBarrier(GL46C.GL_BUFFER_UPDATE_BARRIER_BIT);
                }
                GL46C.glGetBufferSubData(GL46C.GL_COPY_READ_BUFFER, 0, positions);
            } finally {
                GL46C.glBindBuffer(GL46C.GL_COPY_READ_BUFFER, previous);
            }
            return nativeFunc.RaycastRenderedModelSurface(draw.handle(), ray, draw.hideHead(), output, positions);
        } finally {
            MemoryUtil.memFree(positions);
        }
    }

    private static boolean canRaycast(LivingEntity entity, double sx, double sy, double sz,
                                      double ex, double ey, double ez) {
        return entity != null && entity.level().isClientSide() && !entity.isRemoved() && RenderSystem.isOnRenderThread()
                && Double.isFinite(sx) && Double.isFinite(sy) && Double.isFinite(sz)
                && Double.isFinite(ex) && Double.isFinite(ey) && Double.isFinite(ez)
                && (sx != ex || sy != ey || sz != ez);
    }
}
