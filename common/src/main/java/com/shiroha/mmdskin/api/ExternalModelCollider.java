package com.shiroha.mmdskin.api;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.player.render.PlayerBoneRenderFrame;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Vector3d;

/** One client-owned kinematic capsule in a rendered model's PMX physics world. */
public final class ExternalModelCollider implements AutoCloseable {
    private static final AtomicLong NEXT = new AtomicLong();
    private final long owner = NEXT.incrementAndGet();
    private final Matrix4d inverse = new Matrix4d();
    private final Vector3d a = new Vector3d(), b = new Vector3d();
    private long model;

    /** Call during the level render pass. Endpoints are cap centers, radius is in blocks. */
    public void update(LivingEntity entity, String modelId, Vec3 start, Vec3 end, double radius) {
        RenderSystem.assertOnRenderThread();
        long handle = PlayerBoneRenderFrame.copyModelFromWorld(entity, modelId, inverse);
        if (handle != model) close();
        if (handle == 0) return;
        // PMX entity draws scale uniformly. Endpoints use the full inverse including translation.
        float localRadius = (float)(radius * inverse.getColumn(0, a).length());
        inverse.transformPosition(a.set(start.x, start.y, start.z));
        inverse.transformPosition(b.set(end.x, end.y, end.z));
        if (!a.isFinite() || !b.isFinite() || !Float.isFinite(localRadius) || localRadius <= 0) {
            close();
            return;
        }
        model = handle;
        NativeFunc.GetInst().SetExternalCapsule(model, owner, (float)a.x(), (float)a.y(), (float)a.z(),
                (float)b.x(), (float)b.y(), (float)b.z(), localRadius);
    }

    /** Release on a miss, cancellation or end of use. Safe to reuse after release. */
    @Override public void close() {
        RenderSystem.assertOnRenderThread();
        if (model != 0) {
            NativeFunc.GetInst().SetExternalCapsule(model, owner, 0, 0, 0, 0, 0, 0, 0);
            model = 0;
        }
    }
}
