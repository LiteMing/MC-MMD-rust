package com.shiroha.mmdskin;

import com.shiroha.mmdskin.command.ClientEntityTargetSuggestions;
import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.config.ModelAnimConfig;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.stage.client.bootstrap.StageClientBootstrap;
import com.shiroha.mmdskin.util.VectorParseUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Vector3f;
import net.minecraft.network.chat.Component;

public class MmdSkinClient {
    public static final Logger logger = LogManager.getLogger();

    public static void initClient() {
        StageClientBootstrap.initialize();
        MmdClientResourceBootstrap.initialize();
        ClientRenderRuntime.initialize();
        ClientEntityTargetSuggestions.registerClientHooks();
    }

    /** Reload local model files and the motions associated with their render instances. Client thread. */
    public static Component reloadLocalModels() {
        ModelCatalogEntry.invalidateCache();
        ModelAnimConfig.invalidateAll();
        ModelConfigManager.invalidateAll();
        NativeFunc.GetInst().ClearFbxCache();
        ClientRenderRuntime.get().modelRepository().reloadAll();
        logger.info("Reloaded local MmdSkin models and animations");
        return Component.translatable("commands.mmdskin.reload_local");
    }

    public static String calledFrom(int i){
        StackTraceElement[] steArray = Thread.currentThread().getStackTrace();
        if (steArray.length <= i) {
            return "";
        }
        return steArray[i].getClassName();
    }

    public static Vector3f str2Vec3f(String arg){
        return VectorParseUtil.parseVec3f(arg);
    }

}
