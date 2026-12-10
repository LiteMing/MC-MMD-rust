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
import net.minecraft.world.entity.Entity;

/** Client-only KubeJS facade for asynchronous model semantic data. */
public final class ModelSemanticsApi {
    private static final Gson GSON = new Gson();
    private static final ConcurrentHashMap<String, String> RESULTS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Boolean> PENDING = new ConcurrentHashMap<>();
    private static final java.util.concurrent.ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "mmdskin-semantics"); thread.setDaemon(true); return thread;
    });
    private static volatile ModelSemanticsStore store;
    private ModelSemanticsApi() {}

    public static boolean requestSummary(String modelId) {
        ModelCatalogEntry entry = entry(modelId); if (entry == null || entry.isPMD() || entry.isVRM()) return false;
        if (RESULTS.containsKey(modelId) || PENDING.putIfAbsent(modelId, Boolean.TRUE) != null) return true;
        EXECUTOR.execute(() -> {
            try { RESULTS.put(modelId, PmxSemanticSummaryExtractor.extract(Path.of(entry.getModelFilePath()), modelId)); }
            catch (Exception e) { RESULTS.put(modelId, "ERROR:" + safeError(e)); }
            finally { PENDING.remove(modelId); trimResults(); }
        });
        return true;
    }
    public static String pollSummary(String modelId) { String result=RESULTS.remove(modelId);return result==null?"":result; }
    public static String getMorphNamesJson(String modelId) {
        ModelCatalogEntry e=entry(modelId);if(e==null||e.isPMD()||e.isVRM())return "";
        try{return GSON.toJson(PmxSemanticSummaryExtractor.morphNames(Path.of(e.getModelFilePath())));}
        catch(Exception ex){return "";}
    }
    public static String getPmxHash(String modelId) { ModelCatalogEntry e=entry(modelId);if(e==null||e.isPMD()||e.isVRM())return "";try{return PmxSemanticSummaryExtractor.hashPmx(Path.of(e.getModelFilePath()));}catch(IOException ex){return "";} }
    public static boolean hasCached(String modelId) { ModelCatalogEntry e=entry(modelId);if(e==null)return false;String hash=getPmxHash(modelId);return !hash.isEmpty()&&store().hasCached(hash,Path.of(e.getFolderPath())); }
    public static String getForModelJson(String modelId) { ModelCatalogEntry e=entry(modelId);if(e==null)return "";try{String hash=getPmxHash(modelId);ModelSemantics value=store().get(hash,Path.of(e.getFolderPath()));return value==null?"":store().toJson(value);}catch(Exception ex){return "";} }
    public static boolean saveJson(String pmxSha256,String modelId,String json) {
        ModelCatalogEntry e=entry(modelId);if(e==null||!pmxSha256.equals(getPmxHash(modelId)))return false;
        try { ModelSemantics input=store().parse(json);if(!pmxSha256.equals(input.pmxSha256()))return false;store().save(input);ModelSemanticsRuntime.onSemanticsChanged(pmxSha256);return true; }
        catch(Exception ex){return false;}
    }
    public static boolean clearCached(String pmxSha256) { try{store().clear(pmxSha256);ModelSemanticsRuntime.onSemanticsChanged(pmxSha256);return true;}catch(IOException e){return false;} }
    public static String getModelIdForEntity(int entityId) { Minecraft mc=Minecraft.getInstance();if(mc.level==null)return "";Entity entity=mc.level.getEntity(entityId);if(!(entity instanceof net.minecraft.world.entity.LivingEntity living))return "";String id=NearbyMmdEntities.resolveModelName(living,entity==mc.player);return id==null?"":id; }
    public static List<String> listLoadedModelIds() { return NearbyMmdEntities.scan(false).stream().map(target -> target.modelName()).filter(java.util.Objects::nonNull).distinct().toList(); }

    private static ModelCatalogEntry entry(String id) { return id==null?null:ModelCatalogEntry.findByFolderName(id); }
    private static ModelSemanticsStore store() {
        ModelSemanticsStore current=store;if(current!=null)return current;
        synchronized(ModelSemanticsApi.class){if(store==null){store=new ModelSemanticsStore(PathConstants.getConfigRootPath().resolve("semantics"));ModelSemanticsRuntime.configureStore(store);}return store;}
    }
    private static String safeError(Exception e) { String m=e.getMessage();if(m==null||m.isBlank())m=e.getClass().getSimpleName();m=m.replaceAll("[\\p{Cntrl}]"," ");return m.length()>160?m.substring(0,160):m; }
    private static void trimResults() { if(RESULTS.size()>128){var it=RESULTS.keySet().iterator();while(RESULTS.size()>96&&it.hasNext())RESULTS.remove(it.next());} }
}
