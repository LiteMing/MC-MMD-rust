package com.shiroha.mmdskin.api;

import com.google.gson.Gson;
import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.entity.NearbyMmdEntities;
import com.shiroha.mmdskin.semantics.ModelSemantics;
import com.shiroha.mmdskin.semantics.ModelSemanticsRuntime;
import com.shiroha.mmdskin.semantics.ModelSemanticsStore;
import com.shiroha.mmdskin.semantics.PmxSemanticSummaryExtractor;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;

/** Client-only KubeJS facade for asynchronous model semantic data. */
public final class ModelSemanticsApi {
    private static final Gson GSON = new Gson();
    private static final ConcurrentHashMap<String, String> RESULTS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Boolean> PENDING = new ConcurrentHashMap<>();
    private static final java.util.concurrent.ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "mmdskin-semantics");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile ModelSemanticsStore store;
    private ModelSemanticsApi() {}

    public static boolean requestSummary(String modelId) {
        ModelCatalogEntry entry = pmxEntry(modelId);
        if (entry == null) return false;
        if (RESULTS.containsKey(modelId) || PENDING.putIfAbsent(modelId, Boolean.TRUE) != null) return true;
        EXECUTOR.execute(() -> {
            try { RESULTS.put(modelId, PmxSemanticSummaryExtractor.extract(Path.of(entry.getModelFilePath()), modelId)); }
            catch (Exception e) { RESULTS.put(modelId, "ERROR:" + safeError(e)); }
            finally { PENDING.remove(modelId); trimResults(); }
        });
        return true;
    }

    public static String pollSummary(String modelId) {
        String result = RESULTS.remove(modelId);
        return result == null ? "" : result;
    }

    public static String getMorphNamesJson(String modelId) {
        ModelCatalogEntry entry = pmxEntry(modelId);
        if (entry == null) return "";
        try {
            return GSON.toJson(PmxSemanticSummaryExtractor.morphNames(Path.of(entry.getModelFilePath())));
        } catch (Exception ex) {
            return "";
        }
    }

    public static String getPmxHash(String modelId) {
        return hash(pmxEntry(modelId));
    }

    private static String hash(ModelCatalogEntry entry) {
        if (entry == null) return "";
        try {
            return PmxSemanticSummaryExtractor.hashPmx(Path.of(entry.getModelFilePath()));
        } catch (IOException ex) {
            return "";
        }
    }

    public static boolean hasCached(String modelId) {
        ModelCatalogEntry entry = pmxEntry(modelId);
        String hash = hash(entry);
        return !hash.isEmpty() && store().hasCached(hash, Path.of(entry.getFolderPath()));
    }

    public static String getForModelJson(String modelId) {
        ModelCatalogEntry entry = entry(modelId);
        if (entry == null) return "";
        try {
            // An author sidecar can also exist for a model without a PMX hash.
            String hash = isPmx(entry) ? hash(entry) : "";
            ModelSemantics value = store().get(hash, Path.of(entry.getFolderPath()));
            return value == null ? "" : store().toJson(value);
        } catch (Exception ex) {
            return "";
        }
    }

    public static boolean saveJson(String pmxSha256, String modelId, String json) {
        if (pmxSha256 == null || pmxSha256.isEmpty() || !pmxSha256.equals(getPmxHash(modelId))) return false;
        try {
            ModelSemantics input = store().parse(json);
            if (!pmxSha256.equals(input.pmxSha256())) return false;
            store().save(input);
            ModelSemanticsRuntime.onSemanticsChanged(pmxSha256);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    public static boolean clearCached(String pmxSha256) {
        try {
            store().clear(pmxSha256);
            ModelSemanticsRuntime.onSemanticsChanged(pmxSha256);
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    /** Client-side folder key for a live entity, or the empty string when unavailable.
     * This lookup never reads a PMX file or requests a semantic summary. */
    public static String getModelIdForEntity(int entityId) {
        var level = Minecraft.getInstance().level;
        if (level == null || !(level.getEntity(entityId) instanceof LivingEntity living)) return "";
        String folder = NearbyMmdEntities.resolveModelName(living);
        return folder == null ? "" : folder;
    }

    public static List<String> listLoadedModelIds() {
        return NearbyMmdEntities.scan(false).stream()
                .map(target -> target.modelName())
                .distinct()
                .toList();
    }

    private static ModelCatalogEntry entry(String id) {
        return id == null ? null : ModelCatalogEntry.findByFolderName(id);
    }

    private static boolean isPmx(ModelCatalogEntry entry) {
        return entry != null && !entry.isPMD() && !entry.isVRM();
    }

    private static ModelCatalogEntry pmxEntry(String id) {
        ModelCatalogEntry entry = entry(id);
        return isPmx(entry) ? entry : null;
    }

    private static ModelSemanticsStore store() {
        ModelSemanticsStore current = store;
        if (current != null) return current;
        synchronized (ModelSemanticsApi.class) {
            if (store == null) {
                current = new ModelSemanticsStore(PathConstants.getConfigRootPath().resolve("semantics"));
                ModelSemanticsRuntime.configureStore(current);
                store = current;
            }
            return store;
        }
    }

    private static String safeError(Exception e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) message = e.getClass().getSimpleName();
        message = message.replaceAll("[\\p{Cntrl}]", " ");
        return message.length() > 160 ? message.substring(0, 160) : message;
    }

    private static void trimResults() {
        if (RESULTS.size() <= 128) return;
        var keys = RESULTS.keySet().iterator();
        while (RESULTS.size() > 96 && keys.hasNext()) RESULTS.remove(keys.next());
    }
}
