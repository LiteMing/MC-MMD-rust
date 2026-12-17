package com.shiroha.mmdskin.forge;

import com.shiroha.mmdskin.MmdSkin;
import com.shiroha.mmdskin.MmdSkinClient;
import com.shiroha.mmdskin.forge.config.MmdSkinConfig;
import com.shiroha.mmdskin.forge.entity.MobReplacementRenderEventHandler;
import com.shiroha.mmdskin.forge.maid.MaidRenderEventHandler;
import com.shiroha.mmdskin.forge.register.MmdSkinRegisterClient;
import com.shiroha.mmdskin.compat.cchat.NpcSpeechPresentationController;
import com.shiroha.mmdskin.model.runtime.ScriptedModelStateClient;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.pipeline.EyeTrackingHelper;
import com.shiroha.mmdskin.render.shader.SurfaceCanvasClient;
import com.shiroha.mmdskin.render.shader.SurfaceCanvasStamper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraft.commands.Commands;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import com.shiroha.mmdskin.render.terrain.VisualTerrainCache;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraftforge.client.model.data.ModelData;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

/** Forge 客户端初始化入口。 */
@Mod.EventBusSubscriber(value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD, modid = MmdSkin.MOD_ID)
public class MmdSkinForgeClient {

    @SubscribeEvent
    public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        MmdSkinRegisterClient.onRegisterKeyMappings(event);
    }

    @SubscribeEvent
    public static void onRegisterEntityRenderers(EntityRenderersEvent.RegisterRenderers event) {
        MmdSkinRegisterClient.onRegisterEntityRenderers(event);
    }

    @SubscribeEvent
    public static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) manager -> {
            VisualTerrainCache.clear();
            ClientRenderRuntime.clearToonShaders();
        });
    }

    @SubscribeEvent
    public static void clientSetup(FMLClientSetupEvent event) {
        SurfaceCanvasStamper.setLiquidSpriteLookup(id -> {
            var key = ResourceLocation.tryParse(id);
            var fluid = key == null ? null : ForgeRegistries.FLUIDS.getValue(key);
            if (fluid == null) return null;
            var texture = IClientFluidTypeExtensions.of(fluid).getStillTexture();
            return texture == null ? null : Minecraft.getInstance().getTextureAtlas(TextureAtlas.LOCATION_BLOCKS).apply(texture);
        });
        VisualTerrainCache.setQuadSource((model, state, side, random) ->
                model.getQuads(state, side, random, ModelData.EMPTY, null));
        MmdSkinConfig.init();
        MmdSkinClient.initClient();
        MinecraftForge.EVENT_BUS.addListener((RegisterClientCommandsEvent commands) ->
                commands.getDispatcher().register(Commands.literal("mmd")
                        .then(Commands.literal("reload").executes(context -> {
                            var message = MmdSkinClient.reloadLocalModels();
                            context.getSource().sendSuccess(() -> message, false);
                            return 1;
                        }))
                        .then(com.shiroha.mmdskin.command.TouchMacroClientCommands.buildTouchBranch(
                                (source, msg) -> source.sendSuccess(() -> msg, false)))));
        MmdSkinRegisterClient.Register();
        MinecraftForge.EVENT_BUS.register(new MobReplacementRenderEventHandler());
        MinecraftForge.EVENT_BUS.register(new MaidRenderEventHandler());
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> {
            com.shiroha.mmdskin.ui.selector.TouchMacroManager.stopAll();
            ScriptedModelStateClient.clear();
            SurfaceCanvasClient.clear();
            NpcSpeechPresentationController.clear();
            EyeTrackingHelper.clear();
        });
    }
}
