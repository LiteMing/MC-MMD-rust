package com.shiroha.mmdskin.stage.client;

import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.stage.domain.model.StageOrigin;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;

/** Render-thread bindings. A model replacement may finish releasing after its successor binds. */
public final class StageActorPlacement {
    private record Binding(ManagedModel model, StageOrigin origin) {}
    private static final Map<UUID, Binding> actors = new HashMap<>();

    private StageActorPlacement() {}

    public static void bind(UUID actor, ManagedModel model, StageOrigin origin) {
        if (origin == null) actors.remove(actor);
        else actors.put(actor, new Binding(model, origin));
    }

    public static StageOrigin origin(Entity actor) {
        Binding binding = actors.get(actor.getUUID());
        return binding != null ? binding.origin() : null;
    }

    public static void release(ManagedModel model) {
        actors.values().removeIf(binding -> binding.model() == model);
    }

    public static void clear() { actors.clear(); }

    public static void renderWorldActor(EntityRenderDispatcher dispatcher, Entity entity, double x, double y, double z,
                                        float yaw, float tick, PoseStack stack, MultiBufferSource buffers, int light) {
        StageOrigin origin = origin(entity);
        if (origin != null) {
            var offset = dispatcher.getRenderer(entity).getRenderOffset(entity, tick);
            x += origin.x() - Mth.lerp((double) tick, entity.xOld, entity.getX()) - offset.x;
            y += origin.y() - Mth.lerp((double) tick, entity.yOld, entity.getY()) - offset.y;
            z += origin.z() - Mth.lerp((double) tick, entity.zOld, entity.getZ()) - offset.z;
            yaw = StageOrigin.YAW;
            light = LevelRenderer.getLightColor(entity.level(), BlockPos.containing(origin.x(), origin.y(), origin.z()));
        }
        dispatcher.render(entity, x, y, z, yaw, tick, stack, buffers, light);
    }
}
