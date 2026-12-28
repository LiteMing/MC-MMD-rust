package com.shiroha.mmdskin.render.backend;

import com.shiroha.mmdskin.player.sync.BodyPreviewClient;
import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.bridge.runtime.NativeBoneNames;
import com.shiroha.mmdskin.bridge.runtime.NativeRuntimeBridgeHolder;
import com.shiroha.mmdskin.config.RuntimeConfigPortHolder;
import com.shiroha.mmdskin.model.runtime.ModelInstance;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.render.pipeline.LivingEntityModelStateHelper;
import com.shiroha.mmdskin.render.pipeline.ModelMorphPreview;
import com.shiroha.mmdskin.render.pipeline.BodyMorphTransitionClient;
import com.shiroha.mmdskin.render.terrain.PosePhysicsRecovery;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import com.shiroha.mmdskin.player.sync.MorphEditClient;
import com.shiroha.mmdskin.api.BodyMorphTransitionApi;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.render.pipeline.RenderPerformanceProfiler;
import com.shiroha.mmdskin.render.policy.WorldRenderPolicy;
import com.shiroha.mmdskin.render.policy.RenderPriorityService;
import com.shiroha.mmdskin.render.shader.EntityOutlineMask;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.player.render.InventoryRenderHelper;
import com.shiroha.mmdskin.player.render.HumanoidBoneAliases;
import com.shiroha.mmdskin.player.render.PlayerBoneRenderFrame;
import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import com.shiroha.mmdskin.texture.runtime.TextureRepository;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Quaternionfc;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.opengl.GL46C;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * MMD 模型抽象基类。
 */
public abstract class BaseModelInstance implements ModelInstance {
    private int firstPersonIndices = -1;

    public final int drawIndexBuffer(RenderScene scene, int original) {
        if (scene != RenderScene.FIRST_PERSON || IrisCompat.isRenderingShadows()) return original;
        if (firstPersonIndices < 0) {
            int bytes = backendPort().copyFirstPersonIndices(model, null);
            firstPersonIndices = 0;
            if (bytes > 0) {
                ByteBuffer data = MemoryUtil.memAlloc(bytes);
                try {
                    if (backendPort().copyFirstPersonIndices(model, data) == bytes) {
                        firstPersonIndices = GL46C.glGenBuffers();
                        GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, firstPersonIndices);
                        GL46C.glBufferData(GL46C.GL_ELEMENT_ARRAY_BUFFER, data, GL46C.GL_STATIC_DRAW);
                    }
                } finally {
                    MemoryUtil.memFree(data);
                }
            }
        }
        return firstPersonIndices == 0 ? original : firstPersonIndices;
    }
    public static void rotateGlide(PoseStack stack, Quaternionfc rotation) {
        // Rotate about the torso so a barrel roll doesn't swing the model around its feet.
        stack.translate(0, 0.86, 0);
        stack.mulPose(new org.joml.Quaternionf(rotation));
        stack.translate(0, -0.86, 0);
    }
    protected static final Logger logger = LogManager.getLogger();

    protected static final float MAX_DELTA_TIME = 0.25f;
    protected static final float MODEL_SCALE = 0.09f;
    protected NativeRenderBackendPort nativeRenderBackendPort;
    protected long model;
    private long boneAliasesHandle;
    private long boneAliasesRevision;
    private HumanoidBoneAliases boneAliases;
    protected String modelDir;
    private String cachedModelName;
    private String playerPmxModelId;
    private boolean interactivePmx;
    private boolean playerBonePoseNeedsUpdate;
    private java.util.Map<String, Float> appliedRemoteWeights = java.util.Map.of();
    private ModelMorphPreview.Frame appliedMorphPreview = ModelMorphPreview.EMPTY;
    private boolean bodyPhysicsSuspended;
    private final PosePhysicsRecovery physicsRecovery = new PosePhysicsRecovery();
    private final Vector3f sleepOffset = new Vector3f();
    private float sleepPitch;
    private BodyMorphTransitionApi.Snapshot appliedBodyMorphs;
    private java.util.Set<String> appliedServerHiddenMaterials = java.util.Set.of();
    private java.util.Set<Integer> liveUserHiddenMaterials;
    private long userHiddenMaterialsRevision = -1L;
    private String userHiddenMaterialsModel = "";

    protected long lastUpdateTime = -1;
    private long lastUpdateFrame = Long.MIN_VALUE;
    private long lastWorldRenderFrame = Long.MIN_VALUE;

    protected final Quaternionf tempQuat = new Quaternionf();

    protected ByteBuffer materialMorphResultsByteBuffer;
    protected int materialMorphResultCount = 0;

    protected List<String> textureKeys;

    private volatile boolean vrActive;
    protected final AtomicLong nativeUpdateRevision = new AtomicLong(0L);
    private float[] renderBounds;
    private long boundsRevision = Long.MIN_VALUE;
    private boolean hasBounds;
    private boolean physicsStateInitialized = false;
    private boolean physicsEnabled = true;
    private boolean neckFaceBlendResolved;

    public void setVrActive(boolean active) { this.vrActive = active; }

    public boolean isVrActive() { return vrActive; }

    public final boolean isNeckFaceBlendResolved() { return neckFaceBlendResolved; }

    public final void markNeckFaceBlendResolved() { neckFaceBlendResolved = true; }

    protected final NativeRenderBackendPort backendPort() {
        if (nativeRenderBackendPort == null) {
            throw new IllegalStateException("nativeRenderBackendPort has not been initialized");
        }
        return nativeRenderBackendPort;
    }

    public final float[] renderBounds(int gpuBones, int gpuMorphs) {
        long revision = nativeUpdateRevision.get();
        if (boundsRevision != revision) {
            if (renderBounds == null) renderBounds = new float[6];
            hasBounds = backendPort().getRenderBounds(model, gpuBones, gpuMorphs, renderBounds);
            boundsRevision = revision;
        }
        return hasBounds ? renderBounds : null;
    }

    @Override
    public void render(Entity entityIn, float entityYaw, float entityPitch,
                       Vector3f entityTrans, float tickDelta, PoseStack mat,
                       int packedLight, RenderScene context) {
        render(entityIn, entityYaw, entityPitch, entityTrans, tickDelta, mat, packedLight, context, null);
    }

    @Override
    public void render(Entity entityIn, float entityYaw, float entityPitch,
                       Vector3f entityTrans, float tickDelta, PoseStack mat,
                       int packedLight, RenderScene context, Quaternionfc glideRotation) {
        if (model == 0 || !isReady()) return;

        if (context == RenderScene.ITEM) {
            drawModel(entityIn, entityYaw, entityPitch, entityTrans, mat, packedLight, context, glideRotation);
            return;
        }

        WorldRenderPolicy.Decision worldDecision = nonWorldDecision(context);
        if (context != null && context.isWorldScene()) {
            worldDecision = WorldRenderPolicy.get().resolve(model, entityIn);
            if (!worldDecision.shouldRender()) {
                return;
            }
            if (IrisCompat.isRenderingShadows()) {
                lastWorldRenderFrame = RenderPriorityService.get().currentFrameIndex();
                drawModel(entityIn, entityYaw, entityPitch, entityTrans, mat, packedLight, context, glideRotation);
                return;
            }
        } else {
            applyPhysicsState(worldDecision.physicsEnabled());
        }

        if (entityIn instanceof LivingEntity living) {
            handleLivingEntity(living, entityYaw, entityPitch, entityTrans,
                    tickDelta, mat, packedLight, context, worldDecision, glideRotation);
            return;
        }

        applyPhysicsState(worldDecision.physicsEnabled());
        if (worldDecision.shouldUpdate()) {
            update(shouldDedupFrame(context));
        }
        drawModel(entityIn, entityYaw, entityPitch, entityTrans, mat, packedLight, context, glideRotation);
    }

    @Override
    public void changeAnim(long anim, long layer) {
        if (model != 0) {
            backendPort().changeModelAnimation(model, anim, layer);
            // A new base layer evaluates its first keyframe before the next simulation update.
            if (interactivePmx && layer == 0 && anim != 0) playerBonePoseNeedsUpdate = true;
        }
    }

    @Override
    public void transitionAnim(long anim, long layer, float transitionTime) {
        if (model != 0) backendPort().transitionLayerTo(model, layer, anim, transitionTime);
    }

    @Override
    public void setLayerLoop(long layer, boolean loop) {
        if (model != 0) backendPort().setLayerLoop(model, layer, loop);
    }

    @Override
    public void setLayerWeight(long layer, float weight) {
        if (model != 0) backendPort().setLayerWeight(model, layer, weight);
    }

    @Override
    public boolean isLayerAnimationFinished(long layer) {
        return model == 0 || backendPort().isLayerAnimationFinished(model, layer);
    }

    @Override
    public float locomotionPhase() {
        return model == 0 ? 0f : backendPort().getLocomotionPhase(model);
    }

    @Override
    public void setLocomotion(float phase, float speed) {
        if (model != 0) backendPort().setLocomotion(model, phase, speed);
    }

    @Override
    public int getFootIkPositions(float[] positions) {
        return model == 0 ? 0 : backendPort().getFootIkPositions(model, positions);
    }

    @Override
    public void setFootTerrain(float[] offsets) {
        if (model != 0) backendPort().setFootTerrain(model, offsets);
    }

    @Override
    public boolean startPlayerRagdoll(float yaw, float scale, float vx, float vy, float vz, float[] boxes, int count) {
        return model != 0 && backendPort().startPlayerRagdoll(model, yaw, scale, vx, vy, vz, boxes, count);
    }

    @Override
    public void stopPlayerRagdoll() {
        if (model != 0) backendPort().stopPlayerRagdoll(model);
    }

    @Override
    public void setWorldClothTerrain(float[] boxes, int count, double x, double y, double z,
                                    int originX, int originY, int originZ, float scale, Quaternionfc rotation) {
        if (model != 0) backendPort().setWorldClothTerrain(model, boxes, count, x, y, z,
                originX, originY, originZ, scale, rotation);
    }

    private boolean eyesOverHair;
    private boolean translucentBangs;

    public final boolean hasTranslucentBangs() { return translucentBangs; }

    public final boolean hasEyesOverHair() { return eyesOverHair; }

    @Override
    public void applySidecar(com.shiroha.mmdskin.asset.catalog.ModelSidecar sidecar) {
        neckFaceBlendResolved = false;
        var pbr = new com.shiroha.mmdskin.render.material.PbrMaterialMaps.Resolver(java.nio.file.Path.of(modelDir), sidecar.texturePbr());
        var materials = sidecarMaterials();
        boolean hair = false, features = false, fade = false, skin = false;
        int withNormals = 0, withPacked = 0, withEmission = 0, withFaceSdf = 0, withHairAniso = 0;
        for (int i = 0; i < materials.length; i++) {
            var material = materials[i];
            var flags = sidecar.materials().get(Integer.toString(i));
            if (flags == null) flags = sidecar.materials().get(material.name);
            if (material.pmx != null) {
                material.bindDiffuseTexture(pbr.resolveDiffuse(material.texturePath, flags == null ? null : flags.pbr()), textureKeys);
            }
            material.applySidecar(flags == null ? com.shiroha.mmdskin.asset.catalog.ModelSidecar.Material.DEFAULT : flags);
            hair |= material.frontHair;
            fade |= material.faceTransparency > 0;
            skin |= material.faceShading() == 1 && !material.frontHair;
            features |= material.overHairOpacity > 0;
            if (material.pmx != null) {
                material.bindPbrMaps(pbr.resolve(material.diffuseTexturePath(), flags == null ? null : flags.pbr()), textureKeys);
                if (material.pbrNormal != 0) withNormals++;
                if (material.pbrPacked != 0) withPacked++;
                if (material.emissionTexture != 0) withEmission++;
                if (material.faceSdfTexture != 0 && material.faceShading() == 1) withFaceSdf++;
                if (material.hairAnisoTexture != 0 && material.faceShading() == 0) withHairAniso++;
            }
        }
        eyesOverHair = hair && features;
        translucentBangs = fade && skin;
        if (withNormals + withPacked + withEmission + withFaceSdf + withHairAniso > 0) {
            org.apache.logging.log4j.LogManager.getLogger(BaseModelInstance.class).info(
                    "PMX PBR materials in {}: {} with normals, {} with packed maps, {} with emission maps, {} face SDF, {} hair anisotropy",
                    modelDir, withNormals, withPacked, withEmission, withFaceSdf, withHairAniso);
        }
    }

    protected abstract com.shiroha.mmdskin.render.material.ModelMaterial[] sidecarMaterials();

    public com.shiroha.mmdskin.render.material.ModelMaterial surfaceMaterial(int index) {
        var materials = sidecarMaterials();
        return materials != null && index >= 0 && index < materials.length ? materials[index] : null;
    }

    public boolean supportsMaterialMaps(int index) {
        var materials = sidecarMaterials();
        return model != 0 && index >= 0 && index < materials.length && materials[index].pmx != null;
    }

    public com.shiroha.mmdskin.render.material.PbrMaterialMaps loadedMaterialMaps(int index) {
        var materials = sidecarMaterials();
        if (!supportsMaterialMaps(index)) return null;
        var material = materials[index];
        var maps = material.pbrMaps;
        return new com.shiroha.mmdskin.render.material.PbrMaterialMaps(
                material.pbrNormal != 0 ? maps.normal() : "",
                material.pbrPacked != 0 ? maps.packed() : "", maps.layout(), maps.flipNormalY(),
                material.emissionTexture != 0 ? maps.emission() : "");
    }

    public String loadedDiffuseTexture(int index) {
        var materials = sidecarMaterials();
        return supportsMaterialMaps(index) ? materials[index].diffuseTexturePath() : "";
    }

    @Override
    public float modelSpaceScale() {
        return getModelScale();
    }

    @Override
    public void resetPhysics() {
        if (model != 0) backendPort().resetModelPhysics(model);
    }

    @Override
    public long getModelHandle() { return model; }

    /** Render-thread fallback after a bone transform lookup by exact name misses. */
    public final String findHumanoidBoneAlias(String boneName) {
        long handle = getModelHandle();
        if (handle == 0) return null;
        long revision = com.shiroha.mmdskin.semantics.ModelSemanticsRuntime.revision();
        if (boneAliases == null || boneAliasesHandle != handle || boneAliasesRevision != revision) {
            var semantics = com.shiroha.mmdskin.semantics.ModelSemanticsRuntime.semanticsForHandle(handle);
            boneAliases = new HumanoidBoneAliases(NativeBoneNames.parse(NativeRuntimeBridgeHolder.get().getBoneNames(handle)),
                    semantics == null ? java.util.Map.of() : semantics.mergedBones());
            boneAliasesHandle = handle;
            boneAliasesRevision = revision;
        }
        return boneAliases.resolve(boneName);
    }

    @Override
    public String getModelDir() { return modelDir; }

    @Override
    public boolean setLayerBoneMask(int layer, String rootBoneName) {
        return backendPort().setLayerBoneMask(model, layer, rootBoneName);
    }

    @Override
    public boolean setLayerBoneExclude(int layer, String rootBoneName) {
        return backendPort().setLayerBoneExclude(model, layer, rootBoneName);
    }

    @Override
    public String getModelName() {
        if (cachedModelName == null) {
            cachedModelName = ModelInstance.super.getModelName();
        }
        return cachedModelName;
    }

    @Override
    public long getRamUsage() {
        try {
            return backendPort().getModelMemoryUsage(model);
        } catch (Exception e) {
            return 0;
        }
    }

    private void handleLivingEntity(LivingEntity entityIn, float entityYaw, float entityPitch,
                                     Vector3f entityTrans, float tickDelta, PoseStack mat,
                                     int packedLight, RenderScene context, WorldRenderPolicy.Decision worldDecision,
                                     Quaternionfc glideRotation) {
        if (IrisCompat.isRenderingShadows()) {
            if (context != null && context.isWorldScene()) {
                lastWorldRenderFrame = RenderPriorityService.get().currentFrameIndex();
            }
            drawModel(entityIn, entityYaw, entityPitch, entityTrans, mat, packedLight, context, glideRotation);
            return;
        }
        long currentFrame = (context != null && context.isWorldScene())
                ? RenderPriorityService.get().currentFrameIndex()
                : Long.MIN_VALUE;
        if (currentFrame != Long.MIN_VALUE) {
            lastWorldRenderFrame = currentFrame;
        }

        if (context != RenderScene.FIRST_PERSON || lastUpdateFrame != currentFrame) {
            prepareLivingPose(entityIn, entityYaw, tickDelta, context, worldDecision, glideRotation);
        }
        boolean drawn = drawModel(entityIn, entityYaw, entityPitch, entityTrans, mat, packedLight, context, glideRotation);
        if (drawn && interactivePmx && context != null && context.isWorldScene()) {
            PlayerBoneRenderFrame.recordDraw(entityIn, playerPmxModelId, this, mat.last().pose(), context);
            // The rest mesh can be read now: gap fills of decals that changed are computed from it.
            com.shiroha.mmdskin.api.SurfaceDecalGaps.observe(entityIn, playerPmxModelId);
        }
    }

    public final void prepareFirstPersonPose(LivingEntity entity, float yaw, float tickDelta, Quaternionfc rotation) {
        if (!Minecraft.getInstance().isPaused()) {
            prepareLivingPose(entity, yaw, tickDelta, RenderScene.FIRST_PERSON,
                    WorldRenderPolicy.get().resolve(model, entity), rotation);
        }
        lastUpdateFrame = RenderPriorityService.get().currentFrameIndex();
    }

    public final void invalidateRenderedPose() {
        nativeUpdateRevision.incrementAndGet();
    }

    private void prepareLivingPose(LivingEntity entity, float yaw, float tickDelta, RenderScene scene,
                                   WorldRenderPolicy.Decision decision, Quaternionfc rotation) {
        boolean dedupFrame = shouldDedupFrame(scene);
        if (dedupFrame && lastUpdateFrame == RenderPriorityService.get().currentFrameIndex()) return;

        applyPhysicsState(decision.physicsEnabled());
        if (!decision.shouldUpdate()) return;
        long syncTimer = RenderPerformanceProfiler.get().startTimer();
        syncLivingState(entity, yaw, tickDelta, scene, MMDCameraController.getInstance().isStagePlayingModel(model), rotation);
        RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_LIVING_STATE_SYNC, syncTimer);
        update(dedupFrame);
    }

    private boolean drawModel(Entity entity, float yaw, float pitch, Vector3f translation, PoseStack pose,
                              int light, RenderScene scene, Quaternionfc glideRotation) {
        // Held items and equipment use the avatar's transformed pose even when its mesh is hidden.
        pose.mulPose(tempQuat.rotationY(-yaw * Mth.DEG_TO_RAD));
        if (glideRotation == null) {
            pose.mulPose(tempQuat.rotationX(pitch * Mth.DEG_TO_RAD));
        } else {
            rotateGlide(pose, glideRotation);
        }
        pose.translate(translation.x, translation.y, translation.z);
        float scale = getModelScale();
        pose.scale(scale, scale, scale);

        if (scene != null && scene.isWorldScene() && entity instanceof AbstractClientPlayer && entity.isInvisible()) {
            if (EntityOutlineMask.available(entity, scene)) {
                doRenderOutline(entity, pose, scene);
            }
            return false;
        }
        doRenderModel(entity, yaw, pitch, pose, light, scene, glideRotation);
        return true;
    }

    public final void setSleepPlacement(Vector3f worldOffset, float pitch) {
        sleepOffset.set(worldOffset);
        sleepPitch = pitch;
    }

    public final void syncLivingState(LivingEntity entity, float yaw, float tickDelta, RenderScene scene,
                                      boolean stagePlaying, Quaternionfc rotation) {
        boolean world = scene.isWorldScene();
        syncModelMorphPreview(entity, world, stagePlaying);
        LivingEntityModelStateHelper.syncModelState(model, entity, yaw, tickDelta, scene, getModelName(),
                stagePlaying, vrActive, rotation, world && !stagePlaying && entity.isSleeping() ? sleepOffset : null, sleepPitch);
    }

    private void syncModelMorphPreview(LivingEntity entity, boolean world, boolean stagePlaying) {
        MorphEditClient.target(model); // Reconcile local overrides when the server or model binding changes.
        ModelMorphPreview.Frame preview = ModelMorphPreview.frame(entity);
        String modelId = playerPmxModelId == null || playerPmxModelId.isBlank() ? getModelName() : playerPmxModelId;
        if (entity instanceof net.minecraft.world.entity.player.Player) {
            modelId = PlayerModelSyncService.bodyModel(entity.getUUID(), modelId);
        }
        var snapshot = modelId == null ? null : BodyMorphTransitionClient.get(entity.getUUID(), modelId);
        var nextHiddenMaterials = snapshot == null ? java.util.Set.<String>of() : snapshot.hiddenMaterials();
        if (appliedBodyMorphs == null || !appliedServerHiddenMaterials.equals(nextHiddenMaterials)) {
            var materials = sidecarMaterials();
            var changedNames = new java.util.HashSet<>(appliedServerHiddenMaterials);
            changedNames.addAll(nextHiddenMaterials);
            for (int i = 0; i < materials.length; i++) {
                if (changedNames.contains(materials[i].name)) {
                    boolean userVisible = liveUserHiddenMaterials == null || !liveUserHiddenMaterials.contains(i);
                    NativeFunc.GetInst().SetMaterialVisible(model, i, userVisible && !nextHiddenMaterials.contains(materials[i].name));
                }
            }
            appliedServerHiddenMaterials = java.util.Set.copyOf(nextHiddenMaterials);
        }
        String configModelName = (playerPmxModelId == null || playerPmxModelId.isBlank()) ? getModelName() : playerPmxModelId;
        long revision = com.shiroha.mmdskin.config.ModelConfigManager.visibilityRevision();
        if (liveUserHiddenMaterials == null || !configModelName.equals(userHiddenMaterialsModel) || revision != userHiddenMaterialsRevision) {
            liveUserHiddenMaterials = new java.util.HashSet<>(com.shiroha.mmdskin.config.ModelConfigManager.getConfig(configModelName).hiddenMaterials);
            userHiddenMaterialsModel = configModelName;
            userHiddenMaterialsRevision = revision;
            var materials = sidecarMaterials();
            for (int i = 0; i < materials.length; i++)
                NativeFunc.GetInst().SetMaterialVisible(model, i, !liveUserHiddenMaterials.contains(i) && !appliedServerHiddenMaterials.contains(materials[i].name));
        }
        long tick = entity.level().getGameTime();
        boolean recovering = !stagePlaying && (world ? physicsRecovery.update(entity.getPose(), tick) : physicsRecovery.active(tick));
        boolean suspended = recovering || snapshot != null && snapshot.refitUntil() > tick;
        if (bodyPhysicsSuspended != suspended) {
            bodyPhysicsSuspended = suspended;
            NativeFunc.GetInst().SetBodyPhysicsSuspended(model, suspended);
        }
        var weights = snapshot == null ? java.util.Map.<String, Float>of() : snapshot.weights();
        var remoteWeights = BodyPreviewClient.render(entity, model, modelId, weights);
        if (appliedMorphPreview == preview && appliedBodyMorphs == snapshot && appliedRemoteWeights.equals(remoteWeights)) return;
        if (weights.isEmpty() && remoteWeights.isEmpty()) {
            backendPort().setModelMorphPreview(model, preview.names(), preview.weights());
        } else {
            var resolved = new java.util.LinkedHashMap<String, Float>();
            for (int i = 0; i < preview.names().length; i++) resolved.put(preview.names()[i], preview.weights()[i]);
            resolved.putAll(weights);
            resolved.putAll(remoteWeights);
            var names = resolved.keySet().toArray(String[]::new);
            var values = new float[names.length];
            for (int i = 0; i < names.length; i++) values[i] = resolved.get(names[i]);
            backendPort().setModelMorphPreview(model, names, values);
        }
        List<BodyMorphTransitionApi.Arm> arms = snapshot == null ? List.of() : snapshot.arms();
        var previousArms = appliedBodyMorphs == null ? List.of() : appliedBodyMorphs.arms();
        if (!arms.equals(previousArms)) {
            var nativeFunc = NativeFunc.GetInst();
            nativeFunc.ClearBodyArmTargets(model);
            for (var arm : arms) {
                nativeFunc.AddBodyArmTarget(model, arm.upper(), arm.elbow(), arm.wrist(),
                        arm.offset().x(), arm.offset().y(), arm.offset().z(), arm.weight());
            }
        }
        appliedRemoteWeights = remoteWeights;
        appliedMorphPreview = preview;
        appliedBodyMorphs = snapshot;
    }


    public final boolean bodyPhysicsSuspended() { return bodyPhysicsSuspended; }

    private static boolean shouldDedupFrame(RenderScene context) {
        return context != null && context.isWorldScene()
                && !InventoryRenderHelper.isRenderingPreview()
                && !Minecraft.getInstance().isPaused();
    }

    protected boolean update() {
        return update(false);
    }

    protected boolean update(boolean dedupByWorldFrame) {
        if (IrisCompat.isRenderingShadows()) return false;
        long frame = dedupByWorldFrame ? RenderPriorityService.get().currentFrameIndex() : Long.MIN_VALUE;
        if (dedupByWorldFrame && lastUpdateFrame == frame) return false;
        long currentTime = System.currentTimeMillis();
        if (lastUpdateTime < 0) {
            lastUpdateTime = currentTime;
            if (dedupByWorldFrame) lastUpdateFrame = frame;
            return false;
        }

        float deltaTime = (currentTime - lastUpdateTime) / 1000.0f;
        lastUpdateTime = currentTime;

        if (deltaTime <= 0.0f) return false;
        if (deltaTime > MAX_DELTA_TIME) deltaTime = MAX_DELTA_TIME;

        long updateTimer = RenderPerformanceProfiler.get().startTimer();
        onUpdate(deltaTime);
        playerBonePoseNeedsUpdate = false;
        RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_NATIVE_MODEL_UPDATE, updateTimer);
        nativeUpdateRevision.incrementAndGet();
        if (dedupByWorldFrame) lastUpdateFrame = frame;
        return true;
    }

    public final void enablePmxInteraction(String playerModelId) {
        interactivePmx = true;
        playerPmxModelId = playerModelId;
    }

    /** Effective PMX selection, including variants; matches BodyInteractionScreen.ModelSurface.modelId. */
    public final String surfaceModelId() { return playerPmxModelId; }

    /** Position buffer of the last PMX draw, valid on the render thread. */
    public int renderedPositionBuffer() { return 0; }

    public final boolean supportsPmxInteraction() {
        return interactivePmx;
    }

    public final boolean hasEvaluatedPlayerBonePose() {
        return !playerBonePoseNeedsUpdate && getNativeUpdateRevision() > 0;
    }

    public final long getNativeUpdateRevision() {
        return nativeUpdateRevision.get();
    }

    public boolean supportsBatchAnimationUpdate() {
        return false;
    }

    public boolean usesCpuSkinningForBatch() {
        return false;
    }

    public final boolean isModelReady() {
        return model != 0L && isReady();
    }

    public final boolean wasRenderedInWorldRecently(long currentFrame, long maxAgeFrames) {
        return lastWorldRenderFrame != Long.MIN_VALUE
                && currentFrame >= lastWorldRenderFrame
                && (currentFrame - lastWorldRenderFrame) <= maxAgeFrames;
    }

    public final boolean isUpdatedForFrame(long frame) {
        return lastUpdateFrame == frame;
    }

    public final void applyWorldPhysicsState(boolean enabled) {
        applyPhysicsState(enabled);
    }

    private long stagePhysicsResumeAt;
    private boolean stagePhysicsWaitingForAnimation;

    @Override
    public final void suspendPhysicsForStage() {
        stagePhysicsWaitingForAnimation = false;
        stagePhysicsResumeAt = System.nanoTime() + 500_000_000L;
        applyPhysicsState(false);
        resetPhysics();
    }

    @Override
    public final void suspendPhysicsForStageExit() {
        stagePhysicsResumeAt = 0;
        applyPhysicsState(false);
        resetPhysics();
        stagePhysicsWaitingForAnimation = true;
    }

    public final boolean stagePhysicsSuspended() {
        return stagePhysicsWaitingForAnimation
                || (stagePhysicsResumeAt != 0 && System.nanoTime() - stagePhysicsResumeAt < 0);
    }

    public final float consumeBatchDeltaTime(long frame) {
        if (IrisCompat.isRenderingShadows() || lastUpdateFrame == frame) {
            return 0.0f;
        }
        long currentTime = System.currentTimeMillis();
        if (lastUpdateTime < 0) {
            lastUpdateTime = currentTime;
            lastUpdateFrame = frame;
            return 0.0f;
        }
        float deltaTime = (currentTime - lastUpdateTime) / 1000.0f;
        lastUpdateTime = currentTime;
        if (deltaTime <= 0.0f) {
            return 0.0f;
        }
        return Math.min(deltaTime, MAX_DELTA_TIME);
    }

    public final void markBatchUpdated(long frame) {
        playerBonePoseNeedsUpdate = false;
        nativeUpdateRevision.incrementAndGet();
        lastUpdateFrame = frame;
    }

    protected void fetchMaterialMorphResults() {
        if (materialMorphResultCount <= 0 || materialMorphResultsByteBuffer == null) return;
        materialMorphResultsByteBuffer.clear();
        backendPort().copyMaterialMorphResultsToBuffer(model, materialMorphResultsByteBuffer);
        materialMorphResultsByteBuffer.rewind();
    }

    private static final int MATERIAL_MORPH_STRIDE_FLOATS = 56;
    private static final int MATERIAL_MORPH_MUL_ALPHA_OFFSET = 3;
    private static final int MATERIAL_MORPH_ADD_ALPHA_OFFSET = 28 + 3;

    protected float getEffectiveMaterialAlpha(int materialIndex, float baseAlpha) {
        if (materialMorphResultsByteBuffer == null || materialIndex < 0 || materialIndex >= materialMorphResultCount)
            return baseAlpha;
        int mulOffset = materialIndex * MATERIAL_MORPH_STRIDE_FLOATS + MATERIAL_MORPH_MUL_ALPHA_OFFSET;
        int addOffset = materialIndex * MATERIAL_MORPH_STRIDE_FLOATS + MATERIAL_MORPH_ADD_ALPHA_OFFSET;
        int capacity = materialMorphResultsByteBuffer.capacity() / 4;
        float mulAlpha = (mulOffset < capacity) ? materialMorphResultsByteBuffer.getFloat(mulOffset * 4) : 1.0f;
        float addAlpha = (addOffset < capacity) ? materialMorphResultsByteBuffer.getFloat(addOffset * 4) : 0.0f;
        return baseAlpha * mulAlpha + addAlpha;
    }

    protected float getModelScale() {
        return MODEL_SCALE * com.shiroha.mmdskin.config.ModelConfigManager.getConfig(getModelName()).modelScale;
    }

    protected void disposeModelHandle() {
        appliedServerHiddenMaterials = java.util.Set.of();
        liveUserHiddenMaterials = null;
        userHiddenMaterialsRevision = -1L;
        userHiddenMaterialsModel = "";
        boneAliases = null;
        boneAliasesHandle = 0;
        boneAliasesRevision = 0;
        if (firstPersonIndices > 0) GL46C.glDeleteBuffers(firstPersonIndices);
        firstPersonIndices = -1;
        if (model != 0) {
            MorphEditClient.detach(model);
            com.shiroha.mmdskin.expression.ModelMorphCatalog.invalidate(model);
            com.shiroha.mmdskin.semantics.ModelSemanticsRuntime.unbindHandle(model);
            com.shiroha.mmdskin.render.shader.ToonRenderHelper.invalidateHeadRotationCache(model);
            backendPort().deleteModel(model);
            model = 0;
        }
    }

    public final void applyUserMaterialVisibility(int index, boolean userVisible) {
        if (model == 0) return;
        if (liveUserHiddenMaterials == null) liveUserHiddenMaterials = new java.util.HashSet<>();
        if (userVisible) liveUserHiddenMaterials.remove(index); else liveUserHiddenMaterials.add(index);
        userHiddenMaterialsRevision = com.shiroha.mmdskin.config.ModelConfigManager.visibilityRevision();
        var materials = sidecarMaterials();
        if (index >= 0 && index < materials.length)
            NativeFunc.GetInst().SetMaterialVisible(model, index, userVisible && !appliedServerHiddenMaterials.contains(materials[index].name));
    }

    public final void applyAllUserMaterialsVisible(boolean userVisible) {
        var materials = sidecarMaterials();
        if (liveUserHiddenMaterials == null) liveUserHiddenMaterials = new java.util.HashSet<>();
        if (userVisible) liveUserHiddenMaterials.clear();
        else { liveUserHiddenMaterials.clear(); for (int i = 0; i < materials.length; i++) liveUserHiddenMaterials.add(i); }
        userHiddenMaterialsRevision = com.shiroha.mmdskin.config.ModelConfigManager.visibilityRevision();
        if (model != 0) for (int i = 0; i < materials.length; i++)
            NativeFunc.GetInst().SetMaterialVisible(model, i, userVisible && !appliedServerHiddenMaterials.contains(materials[i].name));
    }

    protected void releaseTextures() {
        if (textureKeys != null) {
            TextureRepository.releaseAll(textureKeys);
            textureKeys = null;
        }
    }

    protected void disposeMaterialMorphBuffers() {
        if (materialMorphResultsByteBuffer != null) {
            MemoryUtil.memFree(materialMorphResultsByteBuffer);
            materialMorphResultsByteBuffer = null;
        }
    }

    protected static void setupShaderUniforms(ShaderInstance shader, PoseStack deliverStack,
                                               Vector3f light0Dir, Vector3f light1Dir, int lightMapTex) {
        if (shader.MODEL_VIEW_MATRIX != null)
            shader.MODEL_VIEW_MATRIX.set(com.shiroha.mmdskin.player.render.InventoryRenderHelper.modelView(deliverStack.last().pose()));
        if (shader.PROJECTION_MATRIX != null)
            shader.PROJECTION_MATRIX.set(RenderSystem.getProjectionMatrix());
        if (shader.INVERSE_VIEW_ROTATION_MATRIX != null)
            shader.INVERSE_VIEW_ROTATION_MATRIX.set(RenderSystem.getInverseViewRotationMatrix());
        if (shader.COLOR_MODULATOR != null)
            shader.COLOR_MODULATOR.set(RenderSystem.getShaderColor());
        if (shader.LIGHT0_DIRECTION != null)
            shader.LIGHT0_DIRECTION.set(light0Dir);
        if (shader.LIGHT1_DIRECTION != null)
            shader.LIGHT1_DIRECTION.set(light1Dir);
        if (shader.FOG_START != null)
            shader.FOG_START.set(RenderSystem.getShaderFogStart());
        if (shader.FOG_END != null)
            shader.FOG_END.set(RenderSystem.getShaderFogEnd());
        if (shader.FOG_COLOR != null)
            shader.FOG_COLOR.set(RenderSystem.getShaderFogColor());
        if (shader.FOG_SHAPE != null)
            shader.FOG_SHAPE.set(RenderSystem.getShaderFogShape().getIndex());
        if (shader.TEXTURE_MATRIX != null)
            shader.TEXTURE_MATRIX.set(RenderSystem.getTextureMatrix());
        if (shader.GAME_TIME != null)
            shader.GAME_TIME.set(RenderSystem.getShaderGameTime());
        if (shader.SCREEN_SIZE != null) {
            Window window = Minecraft.getInstance().getWindow();
            shader.SCREEN_SIZE.set((float) window.getScreenWidth(), (float) window.getScreenHeight());
        }
        if (shader.LINE_WIDTH != null)
            shader.LINE_WIDTH.set(RenderSystem.getShaderLineWidth());

        shader.setSampler("Sampler1", lightMapTex);
        shader.setSampler("Sampler2", lightMapTex);

        RenderSystem.setShaderTexture(1, lightMapTex);
        RenderSystem.setShaderTexture(2, lightMapTex);
    }

    protected abstract void doRenderModel(Entity entityIn, float entityYaw, float entityPitch,
                                           PoseStack mat, int packedLight, RenderScene scene,
                                           Quaternionfc glideRotation);

    protected abstract void doRenderOutline(Entity entity, PoseStack pose, RenderScene scene);

    protected abstract void onUpdate(float deltaTime);

    protected boolean isReady() {
        return true;
    }

    private void applyPhysicsState(boolean enabled) {
        if (model == 0) {
            return;
        }

        if (stagePhysicsWaitingForAnimation && !backendPort().hasAnimationTransition(model)) {
            stagePhysicsWaitingForAnimation = false;
        }
        enabled = enabled && !stagePhysicsSuspended();
        if (!physicsStateInitialized || physicsEnabled != enabled) {
            backendPort().setPhysicsEnabled(model, enabled);
            physicsEnabled = enabled;
            physicsStateInitialized = true;
        }
    }

    private static final WorldRenderPolicy.Decision NON_WORLD_DECISION =
            new WorldRenderPolicy.Decision(true, true, true);

    private WorldRenderPolicy.Decision nonWorldDecision(RenderScene context) {
        if (context == RenderScene.INVENTORY) {
            return new WorldRenderPolicy.Decision(true, true, false);
        }
        boolean physics = RuntimeConfigPortHolder.get().isPhysicsEnabled();
        if (physics) {
            return NON_WORLD_DECISION;
        }
        return new WorldRenderPolicy.Decision(true, true, false);
    }
}
