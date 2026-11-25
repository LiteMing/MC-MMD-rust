package com.shiroha.mmdskin.fabric.network;

import com.shiroha.mmdskin.MmdSkin;
import com.shiroha.mmdskin.player.sync.PresentationAssetPacket;
import com.shiroha.mmdskin.player.sync.PresentationAssetServer;
import com.shiroha.mmdskin.player.sync.PresentationPacket;
import com.shiroha.mmdskin.player.sync.ServerModelRegistry;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

public final class PresentationNetwork {
    public static final ResourceLocation CONTROL = new ResourceLocation(MmdSkin.MOD_ID, "presentation");
    public static final ResourceLocation ASSETS = new ResourceLocation(MmdSkin.MOD_ID, "presentation_assets");

    private PresentationNetwork() {}

    public static void register() {
        ServerPlayNetworking.registerGlobalReceiver(CONTROL, (server, player, handler, in, response) -> {
            var packet = PresentationPacket.read(in);
            server.execute(() -> ServerModelRegistry.declare(player, packet, PresentationNetwork::send));
        });
        ServerPlayNetworking.registerGlobalReceiver(ASSETS, (server, player, handler, in, response) -> {
            var packet = PresentationAssetPacket.read(in);
            PresentationAssetServer.enqueue(player, packet);
        });
        ServerLifecycleEvents.SERVER_STARTED.register(server -> PresentationAssetServer.start(server, PresentationNetwork::sendAsset));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> ServerModelRegistry.clear());
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> send(handler.getPlayer(), PresentationAssetServer.hello()));
        EntityTrackingEvents.START_TRACKING.register((entity, observer) -> {
            if (entity instanceof ServerPlayer owner) {
                ServerModelRegistry.tracking(observer, owner, true, PresentationNetwork::send);
                com.shiroha.mmdskin.fabric.stage.FabricStageSessionRegistry.getInstance()
                        .onTracking(observer.getServer(), observer, owner);
            }
        });
        EntityTrackingEvents.STOP_TRACKING.register((entity, observer) -> {
            if (entity instanceof ServerPlayer owner) ServerModelRegistry.tracking(observer, owner, false, PresentationNetwork::send);
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> PresentationAssetServer.tick(server, PresentationNetwork::sendAsset));
    }

    public static boolean supports(ServerPlayer player) { return ServerPlayNetworking.canSend(player, CONTROL); }

    private static void send(ServerPlayer player, PresentationPacket packet) {
        if (!supports(player)) return;
        var out = PacketByteBufs.create();
        packet.write(out);
        ServerPlayNetworking.send(player, CONTROL, out);
    }

    private static void sendAsset(ServerPlayer player, PresentationAssetPacket packet) {
        if (!ServerPlayNetworking.canSend(player, ASSETS)) return;
        var out = PacketByteBufs.create();
        packet.write(out);
        ServerPlayNetworking.send(player, ASSETS, out);
    }
}
