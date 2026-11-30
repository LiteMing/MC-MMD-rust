package com.shiroha.mmdskin.scene.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.bridge.runtime.NativeScenePort;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelInstance;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.scene.ScenePlacement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Vector3f;

/** 文件职责：管理场景模型的放置状态，并复用统一模型仓储完成加载与渲染。 */
public final class SceneModelManager {
    private static final Logger logger = LogManager.getLogger();
    private static final SceneModelManager INSTANCE = new SceneModelManager();
    private static final float MODEL_SCALE = 0.09f;
    private static final float DEGREES_TO_RADIANS = (float) Math.PI / 180.0F;
    private static final Vector3f ZERO_TRANSLATION = new Vector3f();
    private static final NativeScenePort NOOP_SCENE_PORT = new NativeScenePort() {
        @Override
        public void setHeadAngle(long modelHandle, float x, float y, float z, boolean worldSpace) {
        }

        @Override
        public void setModelPositionAndYaw(long modelHandle, float x, float y, float z, float yawRadians) {
        }

        @Override
        public void setAutoBlinkEnabled(long modelHandle, boolean enabled) {
        }

        @Override
        public void setEyeTrackingEnabled(long modelHandle, boolean enabled) {
        }

        @Override
        public void setEyeMaxAngle(long modelHandle, float maxAngle) {
        }

        @Override
        public void setEyeAngle(long modelHandle, float eyeX, float eyeY) {
        }
    };

    private final SceneModelCatalog catalog;

    private volatile NativeScenePort scenePort = NOOP_SCENE_PORT;
    private volatile ManagedModel sceneModel;
    private volatile String sceneModelName;
    private volatile ModelRequestKey sceneRequestKey;

    private double placeX;
    private double placeY;
    private double placeZ;
    private float placeYaw;
    private float placeYawRadians;
    private boolean active;
    private Level placedLevel;
    private static java.util.function.Predicate<String> sendPlacement = ignored -> false;
    private final java.util.Map<net.minecraft.resources.ResourceLocation, ScenePlacement> remoteScenes = new java.util.HashMap<>();

    private SceneModelManager() {
        this.catalog = SceneModelCatalog.getInstance();
    }

    public static SceneModelManager getInstance() {
        return INSTANCE;
    }

    public static void bindNetwork(java.util.function.Predicate<String> sender) {
        sendPlacement = sender;
    }

    public void receive(ScenePlacement packet) {
        if (packet.model().isEmpty()) remoteScenes.remove(packet.dimension());
        else remoteScenes.put(packet.dimension(), packet);
        var level = Minecraft.getInstance().level;
        if (level != null && packet.dimension().equals(level.dimension().location())) {
            applyPlacement(level, packet);
        }
    }

    public void disconnect() {
        remoteScenes.clear();
        clearPlacement();
    }

    public synchronized void configureRuntimeCollaborators(NativeScenePort scenePort) {
        this.scenePort = scenePort != null ? scenePort : NOOP_SCENE_PORT;
    }

    public boolean isActive() {
        return active && isValidSceneModel(sceneModel);
    }

    public boolean isLoading() {
        ModelRequestKey requestKey = sceneRequestKey;
        return active
                && requestKey != null
                && ClientRenderRuntime.get().modelRepository().isPending(requestKey);
    }

    public String getSceneModelName() {
        return sceneModelName;
    }

    public boolean isPlaced() { return active; }

    public boolean isMissingAsset() {
        return active && !isActive() && !isLoading() && catalog.findByFolderName(sceneModelName).isEmpty();
    }

    public void placeScene(String folderName) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null || folderName == null || folderName.isBlank()) {
            return;
        }

        ModelCatalogEntry modelInfo = catalog.findByFolderName(folderName).orElse(null);
        if (modelInfo == null) {
            logger.warn("Scene model not found: {}", folderName);
            return;
        }
        if (sendPlacement.test(folderName)) return;
        applyPlacement(minecraft.level, new ScenePlacement(minecraft.level.dimension().location(), folderName,
                minecraft.player.getX(), minecraft.player.getY(), minecraft.player.getZ(), minecraft.player.getYRot()));
    }

    private void applyPlacement(Level level, ScenePlacement packet) {
        boolean sameModel = active && placedLevel == level && packet.model().equals(sceneModelName);
        if (!sameModel) clearPlacement();
        if (packet.model().isEmpty()) return;
        placeX = packet.x();
        placeY = packet.y();
        placeZ = packet.z();
        placeYaw = packet.yaw();
        placeYawRadians = placeYaw * DEGREES_TO_RADIANS;
        placedLevel = level;
        sceneModelName = packet.model();
        sceneRequestKey = ModelRequestKey.scene(sceneModelName, sceneModelName);
        active = true;

        sceneModel = ClientRenderRuntime.get().modelRepository().acquire(sceneRequestKey);
    }

    public void removeScene() {
        if (!sendPlacement.test("")) clearPlacement();
    }

    private void clearPlacement() {
        var request = sceneRequestKey;
        sceneModel = null;
        sceneModelName = null;
        sceneRequestKey = null;
        placeYawRadians = 0.0f;
        active = false;
        placedLevel = null;
        if (request != null) ClientRenderRuntime.get().modelRepository().reloadSubject(request);
    }

    public void renderScene(PoseStack poseStack, Camera camera, float tickDelta) {
        if (IrisCompat.isRenderingShadows()) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != placedLevel) {
            if (active) clearPlacement();
            var next = minecraft.level == null ? null : remoteScenes.get(minecraft.level.dimension().location());
            if (next != null) applyPlacement(minecraft.level, next);
        }
        if (!active || minecraft.player == null || minecraft.level == null) {
            return;
        }

        ManagedModel managedModel = resolveSceneModel();
        if (managedModel == null || managedModel.modelInstance() == null) {
            return;
        }

        ModelInstance modelInstance = managedModel.modelInstance();
        long modelHandle = modelInstance.getModelHandle();
        if (modelHandle == 0L) {
            sceneModel = null;
            return;
        }

        float posX = (float) (placeX * MODEL_SCALE);
        float posY = (float) (placeY * MODEL_SCALE);
        float posZ = (float) (placeZ * MODEL_SCALE);
        scenePort.setModelPositionAndYaw(modelHandle, posX, posY, posZ, placeYawRadians);

        poseStack.pushPose();
        try {
            var eye = camera.getPosition();
            poseStack.translate(placeX - eye.x, placeY - eye.y, placeZ - eye.z);
            RenderSystem.setShader(GameRenderer::getRendertypeEntityTranslucentShader);
            int packedLight = LevelRenderer.getLightColor(minecraft.level, BlockPos.containing(placeX, placeY, placeZ));
            modelInstance.render(null, placeYaw, 0.0f, ZERO_TRANSLATION, tickDelta, poseStack, packedLight, RenderScene.WORLD);
        } finally {
            poseStack.popPose();
        }
    }

    private ManagedModel resolveSceneModel() {
        var repository = ClientRenderRuntime.get().modelRepository();
        ManagedModel cachedModel = repository.findLoaded(sceneRequestKey);
        if (isValidSceneModel(cachedModel)) {
            sceneModel = cachedModel;
            return cachedModel;
        }

        ModelRequestKey requestKey = sceneRequestKey;
        if (!active || requestKey == null) {
            return null;
        }

        ManagedModel resolvedModel = repository.acquire(requestKey);
        if (resolvedModel != null) {
            sceneModel = resolvedModel;
            return resolvedModel;
        }

        sceneModel = null;
        return null;
    }

    private static boolean isValidSceneModel(ManagedModel model) {
        return model != null
                && model.modelInstance() != null
                && model.modelInstance().getModelHandle() != 0L;
    }
}
