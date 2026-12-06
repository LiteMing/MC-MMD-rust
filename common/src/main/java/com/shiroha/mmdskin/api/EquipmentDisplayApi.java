package com.shiroha.mmdskin.api;

import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.entity.NearbyMmdEntities;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.player.render.EquipmentAttachments;
import com.shiroha.mmdskin.render.scene.RenderScene;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Standalone rendering of the equipment editor's binding. Resolve on the render thread each frame. */
public final class EquipmentDisplayApi {
    private EquipmentDisplayApi() {}

    public static Display resolve(AbstractClientPlayer player, EquipmentSlot slot) {
        String avatar = NearbyMmdEntities.resolveModelName(player, player == Minecraft.getInstance().player);
        if (avatar == null) return null;
        var binding = EquipmentAttachments.get(avatar, EquipmentAttachments.key(player, slot));
        if (binding == null || binding.asset().isEmpty()) return null;
        var model = EquipmentAttachments.acquireAsset(binding);
        return model == null || model.modelInstance().modelHandle() == 0 ? null : new Display(binding, model);
    }

    public record Display(EquipmentAttachments.Attachment binding, ManagedModel model) {
        public Quaternionf rotation() {
            float rad = (float)Math.PI / 180;
            return new Quaternionf().rotationXYZ(binding.pitch()*rad, binding.yaw()*rad, binding.roll()*rad);
        }

        /** Owned copy of the rest mesh, xyz triples in the same units accepted by render. Cache per display. */
        public FloatBuffer vertices() {
            long handle = model.modelInstance().modelHandle();
            var api = NativeFunc.GetInst();
            int count = Math.toIntExact(api.GetVertexCount(handle));
            var bytes = ByteBuffer.allocateDirect(Math.multiplyExact(count, 12)).order(ByteOrder.nativeOrder());
            if (api.CopyOriginalPositionsToBuffer(handle, bytes, count) != count) return FloatBuffer.allocate(0);
            return bytes.asFloatBuffer().asReadOnlyBuffer();
        }

        /** Caller supplies the item pose including orientation, size and pivot in PMX coordinates. */
        public void render(AbstractClientPlayer player, PoseStack pose, int light, float partialTick) {
            pose.pushPose();
            try {
                float scale = 1 / model.modelInstance().modelSpaceScale();
                pose.scale(scale, scale, scale);
                model.modelInstance().render(player, 0, 0, new Vector3f(), partialTick, pose, light, RenderScene.ITEM);
            } finally {
                pose.popPose();
            }
        }
    }
}
