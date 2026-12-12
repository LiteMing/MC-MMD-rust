package com.shiroha.mmdskin.model.runtime;

import com.shiroha.mmdskin.config.ModelConfigData;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.model.port.ModelDiagnosticsPort;
import com.shiroha.mmdskin.model.port.ModelRepositoryExtensionPort;
import com.shiroha.mmdskin.model.port.ModelRepositoryPort;
import com.shiroha.mmdskin.model.port.ModelRuntimeAccessPort;
import com.shiroha.mmdskin.model.runtime.cache.ModelCache;
import com.shiroha.mmdskin.model.runtime.loading.ModelLoadCoordinator;
import com.shiroha.mmdskin.player.render.EquipmentAttachments;
import com.shiroha.mmdskin.player.render.ModelClay;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** 文件职责：统一管理模型实例的异步加载、缓存、重载与诊断。 */
public final class ModelRepository implements ModelRepositoryPort, ModelDiagnosticsPort {
    private static final Logger logger = LogManager.getLogger();

    private final ModelRuntimeAccessPort runtimeAccessPort;
    private final ModelRepositoryExtensionPort extensionPort;
    private final ModelCache<ManagedModel> modelCache = new ModelCache<>("MMDModel");
    private final ModelLoadCoordinator loadCoordinator;
    private final AtomicInteger totalModelsLoaded = new AtomicInteger();
    private record PendingGpu(ModelRequestKey key, ModelLoadCoordinator.AsyncLoadResult result) {}
    private final java.util.Map<String, PendingGpu> pendingGpu = new java.util.LinkedHashMap<>();

    public ModelRepository(ModelRuntimeAccessPort runtimeAccessPort) {
        this(runtimeAccessPort, new ModelRepositoryExtensionPort() {
        });
    }

    public ModelRepository(ModelRuntimeAccessPort runtimeAccessPort,
                           ModelRepositoryExtensionPort extensionPort) {
        if (runtimeAccessPort == null) {
            throw new IllegalArgumentException("runtimeAccessPort cannot be null");
        }
        this.runtimeAccessPort = runtimeAccessPort;
        this.extensionPort = extensionPort != null ? extensionPort : new ModelRepositoryExtensionPort() {
        };
        this.loadCoordinator = new ModelLoadCoordinator(runtimeAccessPort);
    }

    @Override
    public ManagedModel findLoaded(ModelRequestKey requestKey) {
        if (requestKey == null || "unknown".equals(requestKey.modelName())) {
            return null;
        }
        ModelCache.CacheEntry<ManagedModel> cached = modelCache.get(requestKey.cacheKey());
        return cached != null ? cached.value : null;
    }

    @Override
    public ManagedModel acquire(ModelRequestKey requestKey) {
        if (requestKey == null || "unknown".equals(requestKey.modelName())) {
            return null;
        }

        ModelCache.CacheEntry<ManagedModel> cached = modelCache.get(requestKey.cacheKey());
        if (cached != null) {
            return cached.value;
        }

        if (pendingGpu.containsKey(requestKey.cacheKey()) || runtimeAccessPort.isRenderingShadows()) {
            return null;
        }

        ManagedModel loadedModel = loadCoordinator.resolveOrQueue(
                requestKey.cacheKey(),
                requestKey.modelName(),
                requestKey.subjectKind(),
                requestKey.sidecarHash(),
                result -> {
                    if (!requestKey.modelName().startsWith("@relay:")) return finalizeLoadedModel(requestKey, result);
                    pendingGpu.put(requestKey.cacheKey(), new PendingGpu(requestKey, result));
                    return null;
                });
        if (loadedModel != null) {
            modelCache.put(requestKey.cacheKey(), loadedModel);
            totalModelsLoaded.incrementAndGet();
        }
        return loadedModel;
    }

    @Override
    public boolean isPending(ModelRequestKey requestKey) {
        return requestKey != null && (pendingGpu.containsKey(requestKey.cacheKey()) || loadCoordinator.isPending(requestKey.cacheKey()));
    }

    @Override
    public boolean refreshMaterialSidecar(String name, String coreHash, com.shiroha.mmdskin.asset.catalog.ModelSidecar next) {
        var matching = new java.util.ArrayList<ManagedModel>();
        modelCache.forEachRetained((key, entry) -> {
            var model = entry.value;
            if (name.equals(model.modelName()) && model.requestKey().sidecarHash().isEmpty()) matching.add(model);
        });
        if (matching.isEmpty()) return false;
        for (var model : matching) {
            var previous = model.sidecar();
            if (!model.contentHash().equals(coreHash) || !previous.scale().equals(next.scale())
                    || !previous.sockets().equals(next.sockets()) || previous.sharingPolicy() != next.sharingPolicy()
                    || previous.physics().damping() != next.physics().damping()
                    || previous.physics().inertia() != next.physics().inertia()
                    || !previous.physics().skirtRoots().equals(next.physics().skirtRoots())
                    || !previous.physics().sleeveRoots().equals(next.physics().sleeveRoots())
                    || !previous.physics().meshClothExcludedRoots().equals(next.physics().meshClothExcludedRoots())
                    || !java.util.Arrays.equals(previous.physics().exclusions(), next.physics().exclusions())) return false;
        }
        // An unfinished load may have read the previous sidecar before the edit.
        loadCoordinator.removeMatching(key -> key.endsWith("::" + name), this::cleanupLoadedResult);
        for (var model : matching) model.applySidecar(next, coreHash);
        return true;
    }

    @Override
    public void reloadModel(String modelName) {
        if (modelName == null || modelName.isBlank()) {
            return;
        }
        pendingGpu.entrySet().removeIf(entry -> {
            if (!entry.getKey().endsWith(":" + modelName)) return false;
            cleanupLoadedResult(entry.getValue().result());
            return true;
        });
        loadCoordinator.removeMatching(key -> key.endsWith(":" + modelName), this::cleanupLoadedResult);
        runtimeAccessPort.clearPreloadedTextures();
        modelCache.removeMatching(key -> key.endsWith(":" + modelName), this::disposeModel);
    }

    @Override
    public void reloadSubject(ModelRequestKey requestKey) {
        if (requestKey == null) {
            return;
        }
        var pending = pendingGpu.remove(requestKey.cacheKey());
        if (pending != null) cleanupLoadedResult(pending.result());
        loadCoordinator.removeMatching(key -> key.equals(requestKey.cacheKey()), this::cleanupLoadedResult);
        modelCache.removeMatching(key -> key.equals(requestKey.cacheKey()), this::disposeModel);
    }

    @Override
    public void reloadAll() {
        pendingGpu.values().forEach(pending -> cleanupLoadedResult(pending.result()));
        pendingGpu.clear();
        loadCoordinator.cancelAll(this::cleanupLoadedResult);
        modelCache.clear(this::disposeModel);
        extensionPort.onRepositoryReloadAll();
        runtimeAccessPort.clearPreloadedTextures();
    }

    @Override
    public void tick() {
        if (!pendingGpu.isEmpty()) {
            var iterator = pendingGpu.entrySet().iterator();
            var queued = iterator.next().getValue();
            if (!com.shiroha.mmdskin.player.sync.PresentationClient.ownsCurrentModel(
                    queued.key().subjectId(), queued.key().modelName())) {
                iterator.remove();
                cleanupLoadedResult(queued.result());
            } else if (queued.result().prepareGpuSlice()) {
                ModelRequestKey key = queued.key();
                iterator.remove();
                ManagedModel ready = finalizeLoadedModel(key, queued.result());
                if (ready != null) {
                    modelCache.put(key.cacheKey(), ready);
                    totalModelsLoaded.incrementAndGet();
                }
            }
        }
        modelCache.tick(this::disposeModel);
        runtimeAccessPort.tickTextures();
    }

    @Override
    public List<ManagedModel> loadedModels() {
        Set<Long> seenHandles = new HashSet<>();
        List<ManagedModel> result = new ArrayList<>();
        modelCache.forEach((key, entry) -> collectModel(entry.value, seenHandles, result));
        try {
            for (ManagedModel externalModel : extensionPort.additionalLoadedModels()) {
                collectModel(externalModel, seenHandles, result);
            }
        } catch (Exception e) {
            logger.warn("Failed to collect external managed models", e);
        }
        return result;
    }

    @Override
    public int totalModelsLoaded() {
        return totalModelsLoaded.get();
    }

    @Override
    public int pendingReleaseCount() {
        return modelCache.pendingSize();
    }

    private ManagedModel finalizeLoadedModel(ModelRequestKey requestKey, ModelLoadCoordinator.AsyncLoadResult result) {
        try {
            ModelInstance modelInstance = runtimeAccessPort.createModelFromHandle(
                    result.modelHandle,
                    result.modelInfo.getFolderPath(),
                    result.modelInfo.isPMD());
            if (modelInstance == null) {
                cleanupLoadedResult(result);
                return null;
            }

            if (!result.modelInfo.isPMD() && !result.modelInfo.isVRM()
                    && modelInstance instanceof BaseModelInstance baseModel) {
                baseModel.enablePmxInteraction(requestKey.modelName());
            }
            ManagedModel managedModel = createManagedModel(requestKey, modelInstance, result);
            return managedModel;
        } catch (Exception e) {
            logger.error("Failed to finalize model: {}", requestKey, e);
            cleanupLoadedResult(result);
            return null;
        }
    }

    private ManagedModel createManagedModel(ModelRequestKey requestKey, ModelInstance modelInstance, ModelLoadCoordinator.AsyncLoadResult result) {
        boolean equipment = requestKey.subjectKind() == ModelSubjectKind.EQUIPMENT;
        Properties properties = equipment ? new Properties() : result.properties;
        ManagedModel managedModel = new ManagedModel(
                requestKey,
                requestKey.modelName(),
                modelInstance,
                properties,
                ModelRenderProperties.from(properties).scaled(result.sidecar.scale().multiplier()));
        managedModel.applySidecar(result.sidecar, result.contentHash);
        if (!equipment && requestKey.subjectKind() != ModelSubjectKind.SCENE) {
            var catalogEntry = com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry.findByFolderName(requestKey.modelName());
            if (catalogEntry != null && !catalogEntry.isPMD() && !catalogEntry.isVRM()) {
                try {
                    String hash = com.shiroha.mmdskin.semantics.PmxSemanticSummaryExtractor.hashPmx(
                            java.nio.file.Path.of(catalogEntry.getModelFilePath()));
                    com.shiroha.mmdskin.semantics.ModelSemanticsRuntime.bindHandle(modelInstance.getModelHandle(),
                            requestKey.modelName(), hash, java.nio.file.Path.of(catalogEntry.getFolderPath()));
                } catch (java.io.IOException ignored) { }
            }
            modelInstance.resetPhysics();
            modelInstance.changeAnim(managedModel.animationLibrary().animation("idle"), 0);
            applyMaterialVisibility(modelInstance.getModelHandle(), requestKey.modelName());
            var config = ModelConfigManager.getConfig(requestKey.modelName());
            if (!config.clayStrokes.isEmpty()) {
                ModelClay.apply(modelInstance.getModelHandle(), config.clayStrokes);
            }
            if (!config.morphWeights.isEmpty()) {
                long handle = modelInstance.getModelHandle();
                var catalog = com.shiroha.mmdskin.expression.ModelMorphCatalog.getOrCreate(handle);
                for (var morph : catalog.entries()) {
                    Float weight = config.morphWeights.get(morph.originalName());
                    if (weight != null) com.shiroha.mmdskin.NativeFunc.GetInst()
                            .SetModelMorphOverride(handle, morph.index(), weight);
                }
            }
        }
        return managedModel;
    }

    private void applyMaterialVisibility(long modelHandle, String modelName) {
        try {
            ModelConfigData config = ModelConfigManager.getConfig(modelName);
            if (config.hiddenMaterials.isEmpty()) {
                return;
            }
            int materialCount = runtimeAccessPort.getMaterialCount(modelHandle);
            for (int index : config.hiddenMaterials) {
                if (index >= 0 && index < materialCount) {
                    runtimeAccessPort.setMaterialVisible(modelHandle, index, false);
                }
            }
        } catch (Exception e) {
            logger.warn("Failed to apply material visibility for {}", modelName, e);
        }
    }

    private void collectModel(ManagedModel model, Set<Long> seenHandles, List<ManagedModel> target) {
        if (model == null || model.modelInstance() == null) {
            return;
        }
        long handle = model.modelInstance().getModelHandle();
        if (handle != 0 && seenHandles.add(handle)) {
            target.add(model);
        }
    }

    private void disposeModel(ManagedModel model) {
        try {
            extensionPort.onManagedModelDisposed(model);
        } catch (Exception e) {
            logger.warn("Failed to notify model repository extension for {}", model != null ? model.modelName() : "unknown", e);
        }
        try {
            if (model.requestKey().subjectKind() == ModelSubjectKind.EQUIPMENT) {
                EquipmentAttachments.releasePivot(model.modelInstance().modelHandle());
            }
            model.dispose();
        } catch (Exception e) {
            logger.error("Failed to dispose model {}", model != null ? model.modelName() : "unknown", e);
        }
    }

    private void cleanupLoadedResult(ModelLoadCoordinator.AsyncLoadResult result) {
        if (result != null && result.modelHandle != 0L) {
            runtimeAccessPort.deleteModel(result.modelHandle);
        }
    }
}
