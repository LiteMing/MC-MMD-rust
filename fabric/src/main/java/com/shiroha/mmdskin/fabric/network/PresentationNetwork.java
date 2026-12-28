package com.shiroha.mmdskin.fabric.network;

import com.shiroha.mmdskin.api.BodyPreview;
import com.shiroha.mmdskin.api.BodyPreviewServer;
import com.shiroha.mmdskin.MmdSkin;
import com.shiroha.mmdskin.api.BodyContactWatch;
import com.shiroha.mmdskin.api.BodyInteractionApi;
import com.shiroha.mmdskin.api.BodyManipulationApi;
import com.shiroha.mmdskin.api.BodyPullGuides;
import com.shiroha.mmdskin.api.MorphEdit;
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
    public static final ResourceLocation BODY = new ResourceLocation(MmdSkin.MOD_ID, "body_interaction_v5");
    public static final ResourceLocation PREVIEW = new ResourceLocation(MmdSkin.MOD_ID, "body_preview_v1");
    public static final ResourceLocation MORPH_EDIT = new ResourceLocation(MmdSkin.MOD_ID, "morph_edit_v1");
    public static final ResourceLocation BODY_WATCH = new ResourceLocation(MmdSkin.MOD_ID, "body_contact_watch");
    public static final ResourceLocation PULL_GUIDES = new ResourceLocation(MmdSkin.MOD_ID, "body_pull_guides_v5");
    public static final ResourceLocation CONTROL = new ResourceLocation(MmdSkin.MOD_ID, "presentation");
    public static final ResourceLocation ASSETS = new ResourceLocation(MmdSkin.MOD_ID, "presentation_assets");
    public static final ResourceLocation SCENE = new ResourceLocation(MmdSkin.MOD_ID, "scene_layout");

    private PresentationNetwork() {}

    public static void register() {
        BodyManipulationApi.bindInvalidation(PresentationNetwork::sendGuide);
        BodyPreviewServer.bind(net.fabricmc.fabric.api.networking.v1.PlayerLookup::tracking, (player, update) -> {
            if (player.connection == null || !player.connection.isAcceptingMessages()
                    || !ServerPlayNetworking.canSend(player, PREVIEW)) return;
            var out = PacketByteBufs.create();
            update.write(out);
            ServerPlayNetworking.send(player, PREVIEW, out);
        });
        ServerPlayNetworking.registerGlobalReceiver(PREVIEW, (server, player, handler, in, response) -> {
            var request = BodyPreview.Request.read(in);
            server.execute(() -> {
                if (handler.isAcceptingMessages() && ServerPlayNetworking.canSend(player, PREVIEW)) {
                    BodyPreviewServer.receive(player, request);
                }
            });
        });
        ServerPlayNetworking.registerGlobalReceiver(MORPH_EDIT, (server, player, handler, in, response) -> {
            var request = MorphEdit.Request.read(in);
            server.execute(() -> {
                if (!handler.isAcceptingMessages() || !ServerPlayNetworking.canSend(player, MORPH_EDIT)) return;
                var out = PacketByteBufs.create();
                MorphEdit.receive(player, request).write(out);
                ServerPlayNetworking.send(player, MORPH_EDIT, out);
            });
        });
        ServerPlayNetworking.registerGlobalReceiver(PULL_GUIDES, (server, player, handler, in, response) -> {
            var request = BodyPullGuides.Request.read(in);
            server.execute(() -> {
                if (!handler.isAcceptingMessages() || !ServerPlayNetworking.canSend(player, PULL_GUIDES)) return;
                var reply = BodyPullGuides.receive(player, request);
                if (reply != null) sendGuide(player, reply);
            });
        });
        ServerPlayNetworking.registerGlobalReceiver(BODY_WATCH, (server, player, handler, in, response) -> {
            var request = BodyContactWatch.Request.read(in);
            if (ServerPlayNetworking.canSend(player, BODY_WATCH)) {
                server.execute(() -> BodyInteractionApi.watch(player, request, decision -> {
                    var out = PacketByteBufs.create();
                    decision.write(out);
                    ServerPlayNetworking.send(player, BODY_WATCH, out);
                }));
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(BODY, (server, player, handler, in, response) -> {
            var sample = BodyInteractionApi.Sample.read(in);
            server.execute(() -> BodyInteractionApi.receive(player, sample, feedback -> {
                if (!handler.isAcceptingMessages() || !ServerPlayNetworking.canSend(player, BODY)) return;
                var out = PacketByteBufs.create();
                out.writeBoolean(false);
                feedback.write(out);
                ServerPlayNetworking.send(player, BODY, out);
            }, decision -> {
                if (!handler.isAcceptingMessages() || !ServerPlayNetworking.canSend(player, BODY)) return;
                var out = PacketByteBufs.create();
                out.writeBoolean(true);
                decision.write(out);
                ServerPlayNetworking.send(player, BODY, out);
            }));
        });
        ServerTickEvents.END_SERVER_TICK.register(com.shiroha.mmdskin.api.BodyInteractionApi::tick);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> com.shiroha.mmdskin.api.BodyInteractionApi.clear());
        ServerPlayNetworking.registerGlobalReceiver(SCENE, (server, player, handler, in, response) -> {
            var model = in.readUtf(240);
            server.execute(() -> com.shiroha.mmdskin.scene.ServerSceneLayout.update(player, model, PresentationNetwork::sendScene));
        });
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
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            send(handler.getPlayer(), PresentationAssetServer.hello());
            com.shiroha.mmdskin.scene.ServerSceneLayout.sync(handler.getPlayer(), PresentationNetwork::sendScene);
        });
        net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD
                .register((player, origin, destination) -> com.shiroha.mmdskin.scene.ServerSceneLayout.sync(player, PresentationNetwork::sendScene));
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

    private static void sendGuide(ServerPlayer player, BodyPullGuides.Reply reply) {
        if (player.connection == null || !player.connection.isAcceptingMessages()
                || !ServerPlayNetworking.canSend(player, PULL_GUIDES)) return;
        var out = PacketByteBufs.create();
        reply.write(out);
        ServerPlayNetworking.send(player, PULL_GUIDES, out);
    }

    private static void sendScene(ServerPlayer player, com.shiroha.mmdskin.scene.ScenePlacement placement) {
        if (!ServerPlayNetworking.canSend(player, SCENE)) return;
        var out = PacketByteBufs.create();
        placement.write(out);
        ServerPlayNetworking.send(player, SCENE, out);
    }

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
