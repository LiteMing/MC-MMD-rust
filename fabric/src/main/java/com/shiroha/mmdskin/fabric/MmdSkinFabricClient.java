package com.shiroha.mmdskin.fabric;

import com.shiroha.mmdskin.MmdSkinClient;
import com.shiroha.mmdskin.fabric.config.MmdSkinConfig;
import com.shiroha.mmdskin.fabric.maid.MaidCompatMixinPlugin;
import com.shiroha.mmdskin.fabric.register.MmdSkinRegisterClient;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManager;
import com.shiroha.mmdskin.render.terrain.VisualTerrainCache;

/**
 * Fabric 客户端初始化
 */
public class MmdSkinFabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) ->
                dispatcher.register(ClientCommandManager.literal("mmd")
                        .then(ClientCommandManager.literal("reload").executes(context -> {
                            context.getSource().sendFeedback(MmdSkinClient.reloadLocalModels());
                            return 1;
                        }))
                        .then(com.shiroha.mmdskin.command.TouchMacroClientCommands.buildTouchBranch(
                                (source, msg) -> source.sendFeedback(msg)))));
        ResourceManagerHelper.get(PackType.CLIENT_RESOURCES).registerReloadListener(new SimpleSynchronousResourceReloadListener() {
            @Override public ResourceLocation getFabricId() { return new ResourceLocation("mmdskin", "visual_terrain"); }
            @Override public void onResourceManagerReload(ResourceManager manager) {
                VisualTerrainCache.clear();
                ClientRenderRuntime.clearToonShaders();
            }
        });
        MmdSkinConfig.init();
        MmdSkinClient.initClient();
        MmdSkinRegisterClient.Register();
        com.shiroha.mmdskin.fabric.network.ModelStateNetwork.registerClient();
    }
}
