package com.shiroha.mmdskin.player.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.bridge.runtime.NativeRuntimeBridgeHolder;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.player.Player;
import org.joml.Matrix4d;
import org.joml.Matrix4dc;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Render-thread state for player PMX draws inside a level render pass. */
public final class PlayerBoneRenderFrame {
    private static final Deque<WorldPass> PASSES = new ArrayDeque<>();
    private static final float[] BONE_MATRIX = new float[16];

    private PlayerBoneRenderFrame() {}

    public static void beginWorldPass(ClientLevel level) {
        PASSES.push(new WorldPass(level, IrisCompat.isRenderingShadows()));
    }

    public static void endWorldPass() {
        PASSES.pop();
    }

    public static void beginPlayer(Player player, Matrix4fc view, double cameraX, double cameraY, double cameraZ) {
        WorldPass pass = PASSES.peek();
        if (pass == null || pass.shadow || IrisCompat.isRenderingShadows()) return;
        pass.origins.push(new RenderOrigin(player, worldFromView(view, cameraX, cameraY, cameraZ)));
        pass.draws.remove(player);
    }

    static Matrix4d worldFromView(Matrix4fc view, double cameraX, double cameraY, double cameraZ) {
        return new Matrix4d().translation(cameraX, cameraY, cameraZ).mul(new Matrix4d(view).invert());
    }

    public static void endPlayer() {
        WorldPass pass = PASSES.peek();
        if (pass != null && !pass.shadow && !IrisCompat.isRenderingShadows()) pass.origins.pop();
    }

    public static void recordDraw(Player player, String modelId, BaseModelInstance model, Matrix4f viewFromModel) {
        WorldPass pass = PASSES.peek();
        if (pass == null || pass.shadow || IrisCompat.isRenderingShadows()) return;
        RenderOrigin origin = pass.origins.peek();
        if (origin == null || origin.player() != player || player.level() != pass.level) return;

        long revision = model.getNativeUpdateRevision();
        if (!model.hasEvaluatedPlayerBonePose()) return;
        Matrix4d worldFromModel = new Matrix4d(origin.worldFromView()).mul(viewFromModel);
        if (!worldFromModel.isFinite()) return;
        pass.draws.put(player, new Draw(modelId, model,
                new RenderedPose(model.getModelHandle(), revision, worldFromModel)));
    }

    public static Optional<Matrix4d> findWorldTransform(Player player, String modelId, String boneName) {
        if (!RenderSystem.isOnRenderThread() || player == null || modelId == null || boneName == null
                || boneName.isEmpty() || IrisCompat.isRenderingShadows()) return Optional.empty();

        WorldPass pass = PASSES.peek();
        Minecraft minecraft = Minecraft.getInstance();
        if (pass == null || pass.shadow || pass.level == null || pass.level != minecraft.level
                || player.isRemoved() || player.level() != pass.level
                || pass.level.getEntity(player.getId()) != player) return Optional.empty();
        Draw draw = pass.draws.get(player);
        if (draw == null || !draw.modelId().equals(modelId)) return Optional.empty();

        boolean local = player == minecraft.player;
        String selected = PlayerModelSyncService.getPlayerModel(player.getUUID(), player.getName().getString(), local);
        if (!modelId.equals(selected)) return Optional.empty();
        var loaded = ClientRenderRuntime.get().modelRepository().findLoaded(ModelRequestKey.player(player, modelId));
        if (loaded == null || loaded.modelInstance() != draw.model() || !draw.model().isModelReady()
                || !draw.model().hasEvaluatedPlayerBonePose()) {
            return Optional.empty();
        }
        return draw.pose().worldTransform(draw.model().getModelHandle(), draw.model().getNativeUpdateRevision(),
                boneName, NativeRuntimeBridgeHolder.get()::getBoneTransform, BONE_MATRIX);
    }

    private static final class WorldPass {
        private final ClientLevel level;
        private final boolean shadow;
        private final Deque<RenderOrigin> origins = new ArrayDeque<>();
        private final Map<Player, Draw> draws = new IdentityHashMap<>();

        private WorldPass(ClientLevel level, boolean shadow) {
            this.level = level;
            this.shadow = shadow;
        }
    }

    private record RenderOrigin(Player player, Matrix4dc worldFromView) {}

    private record Draw(String modelId, BaseModelInstance model, RenderedPose pose) {}

    @FunctionalInterface
    interface BoneMatrixReader {
        boolean read(long modelHandle, String boneName, float[] matrix);
    }

    record RenderedPose(long handle, long revision, Matrix4dc worldFromModel) {
        Optional<Matrix4d> worldTransform(long currentHandle, long currentRevision, String boneName,
                                          BoneMatrixReader reader, float[] boneMatrix) {
            if (handle == 0 || revision == 0 || handle != currentHandle || revision != currentRevision
                    || !reader.read(handle, boneName, boneMatrix)) return Optional.empty();
            Matrix4d transform = new Matrix4d(worldFromModel).mul(new Matrix4f().set(boneMatrix));
            return transform.isFinite() ? Optional.of(transform) : Optional.empty();
        }
    }
}
