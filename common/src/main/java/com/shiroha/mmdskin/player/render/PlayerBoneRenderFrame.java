package com.shiroha.mmdskin.player.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.bridge.runtime.NativeRuntimeBridgeHolder;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.entity.NearbyMmdEntities;
import com.shiroha.mmdskin.render.entity.MobReplacementService;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Camera;
import net.minecraft.world.entity.LivingEntity;
import com.shiroha.mmdskin.render.scene.RenderScene;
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

    public static void beginWorldPass(ClientLevel level, Camera camera, Matrix4fc view, Matrix4fc projection) {
        boolean shadow = IrisCompat.isRenderingShadows();
        PASSES.push(new WorldPass(level, shadow, shadow ? null : ModelGrabController.begin(camera, view, projection),
                camera, new Matrix4f(view)));
    }

    public static void endWorldPass() {
        WorldPass pass = PASSES.pop();
        if (pass.grab != null) pass.grab.finish();
        if (!pass.shadow) {
            com.shiroha.mmdskin.ui.selector.TouchMacroManager.tickPlayback(pass.entityHandles, pass.handleModels);
            if (Minecraft.getInstance().screen instanceof com.shiroha.mmdskin.ui.selector.BodyInteractionScreen body) {
                body.drawWorldOverlay(pass.camera, pass.view, pass.worldFromModels);
            }
        }
    }

    public static void beginEntity(LivingEntity entity, Matrix4fc view, double cameraX, double cameraY, double cameraZ) {
        WorldPass pass = PASSES.peek();
        if (pass == null || pass.shadow || IrisCompat.isRenderingShadows()) return;
        pass.origins.push(new RenderOrigin(entity, view, cameraX, cameraY, cameraZ));
        pass.draws.remove(entity);
    }

    static Matrix4d worldFromView(Matrix4fc view, double cameraX, double cameraY, double cameraZ) {
        return new Matrix4d().translation(cameraX, cameraY, cameraZ).mul(new Matrix4d(view).invert());
    }

    public static void endEntity() {
        WorldPass pass = PASSES.peek();
        if (pass != null && !pass.shadow && !IrisCompat.isRenderingShadows()) pass.origins.pop();
    }

    public static void recordDraw(LivingEntity entity, String playerModelId, BaseModelInstance model,
                                  Matrix4f viewFromModel, RenderScene scene) {
        WorldPass pass = PASSES.peek();
        if (pass == null || pass.shadow || IrisCompat.isRenderingShadows()) return;
        RenderOrigin origin = pass.origins.peek();
        if (origin == null || origin.entity() != entity || entity.level() != pass.level) return;

        long revision = model.getNativeUpdateRevision();
        if (!model.hasEvaluatedPlayerBonePose()) return;
        Matrix4d worldFromModel = new Matrix4d(origin.worldFromView()).mul(viewFromModel);
        if (!worldFromModel.isFinite()) return;
        long handle = model.getModelHandle();
        pass.worldFromModels.put(handle, new Matrix4d(worldFromModel));
        if (handle != 0L) {
            pass.entityHandles.put(entity.getUUID(), handle);
            if (playerModelId != null) pass.handleModels.put(handle, playerModelId);
        }
        if (pass.grab != null) pass.grab.consider(entity, model, worldFromModel, scene);
        if (playerModelId != null) {
            pass.draws.put(entity, new Draw(playerModelId, model,
                    new RenderedPose(model.getModelHandle(), revision, worldFromModel), scene.isFirstPerson()));
        }
    }

    public static Optional<Matrix4d> findWorldTransform(Player player, String modelId, String boneName) {
        return findWorldTransform((LivingEntity) player, modelId, boneName);
    }

    public static Optional<Matrix4d> findWorldTransform(LivingEntity entity, String modelId, String boneName) {
        if (!RenderSystem.isOnRenderThread() || entity == null || modelId == null || boneName == null
                || boneName.isEmpty() || IrisCompat.isRenderingShadows()) return Optional.empty();

        Draw draw = currentDraw(entity, modelId);
        if (draw == null) return Optional.empty();
        return draw.pose().worldTransform(draw.model().getModelHandle(), draw.model().getNativeUpdateRevision(),
                boneName, NativeRuntimeBridgeHolder.get()::getBoneTransform, draw.model()::findHumanoidBoneAlias, BONE_MATRIX);
    }

    /** Copy the inverse of this entity's actual model draw. The handle is valid for this pass. */
    public static long copyModelFromWorld(LivingEntity entity, String modelId, Matrix4d inverse) {
        return copyModelFromWorld(currentDraw(entity, modelId), inverse);
    }

    private static long copyModelFromWorld(Draw draw, Matrix4d inverse) {
        if (draw == null || draw.pose().handle() != draw.model().getModelHandle()
                || draw.pose().revision() != draw.model().getNativeUpdateRevision()) return 0;
        inverse.set(draw.pose().worldFromModel()).invert();
        return inverse.isFinite() ? draw.pose().handle() : 0;
    }

    public record SurfaceDraw(long handle, int positionBuffer, boolean hideHead, BaseModelInstance model) {}

    /** Copies the inverse and identifies the position buffer from the same world draw. */
    public static SurfaceDraw copySurfaceDraw(LivingEntity entity, String modelId, Matrix4d inverse) {
        Draw draw = currentDraw(entity, modelId);
        long handle = copyModelFromWorld(draw, inverse);
        return handle == 0 ? null : new SurfaceDraw(handle, draw.model().renderedPositionBuffer(), draw.hideHead(), draw.model());
    }

    private static Draw currentDraw(LivingEntity entity, String modelId) {
        if (!RenderSystem.isOnRenderThread() || entity == null || modelId == null || IrisCompat.isRenderingShadows()) return null;
        WorldPass pass = PASSES.peek();
        Minecraft minecraft = Minecraft.getInstance();
        if (pass == null || pass.shadow || pass.level == null || pass.level != minecraft.level
                || entity.isRemoved() || entity.level() != pass.level
                || pass.level.getEntity(entity.getId()) != entity) return null;
        Draw draw = pass.draws.get(entity);
        if (draw == null || !draw.modelId().equals(modelId)) return null;

        String selected = NearbyMmdEntities.resolveModelName(entity, entity == minecraft.player);
        if (!modelId.equals(selected)) return null;
        var key = entity instanceof Player player ? ModelRequestKey.player(player, modelId)
                : MobReplacementService.isMaidEntity(entity) ? ModelRequestKey.maid(entity.getUUID(), modelId)
                : ModelRequestKey.mob(entity, modelId);
        var loaded = ClientRenderRuntime.get().modelRepository().findLoaded(key);
        if (loaded == null || loaded.modelInstance() != draw.model() || !draw.model().isModelReady()
                || !draw.model().hasEvaluatedPlayerBonePose()) {
            return null;
        }
        return draw;
    }

    private static final class WorldPass {
        private final ClientLevel level;
        private final boolean shadow;
        private final ModelGrabController.Pass grab;
        private final Camera camera;
        private final Matrix4f view;
        private final Map<Long, Matrix4d> worldFromModels = new java.util.HashMap<>();
        private final Map<java.util.UUID, Long> entityHandles = new java.util.HashMap<>();
        private final Map<Long, String> handleModels = new java.util.HashMap<>();
        private final Deque<RenderOrigin> origins = new ArrayDeque<>();
        private final Map<LivingEntity, Draw> draws = new IdentityHashMap<>();

        private WorldPass(ClientLevel level, boolean shadow, ModelGrabController.Pass grab, Camera camera, Matrix4f view) {
            this.grab = grab;
            this.level = level;
            this.shadow = shadow;
            this.camera = camera;
            this.view = view;
        }
    }

    private record RenderOrigin(LivingEntity entity, Matrix4fc view, double x, double y, double z) {
        private RenderOrigin {
            view = new Matrix4f(view);
        }
        Matrix4d worldFromView() { return PlayerBoneRenderFrame.worldFromView(view, x, y, z); }
    }

    private record Draw(String modelId, BaseModelInstance model, RenderedPose pose, boolean hideHead) {}

    @FunctionalInterface
    interface BoneMatrixReader {
        boolean read(long modelHandle, String boneName, float[] matrix);
    }

    record RenderedPose(long handle, long revision, Matrix4dc worldFromModel) {
        Optional<Matrix4d> worldTransform(long currentHandle, long currentRevision, String boneName,
                                          BoneMatrixReader reader, Function<String, String> aliasResolver,
                                          float[] boneMatrix) {
            if (handle == 0 || revision == 0 || handle != currentHandle || revision != currentRevision) {
                return Optional.empty();
            }
            if (!reader.read(handle, boneName, boneMatrix)) {
                String alias = aliasResolver.apply(boneName);
                if (alias == null || !reader.read(handle, alias, boneMatrix)) return Optional.empty();
            }
            Matrix4d transform = new Matrix4d(worldFromModel).mul(new Matrix4f().set(boneMatrix));
            return transform.isFinite() ? Optional.of(transform) : Optional.empty();
        }
    }
}
