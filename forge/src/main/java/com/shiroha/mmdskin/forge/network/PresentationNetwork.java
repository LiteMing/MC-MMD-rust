package com.shiroha.mmdskin.forge.network;

import com.shiroha.mmdskin.api.BodyPreview;
import com.shiroha.mmdskin.api.BodyPreviewServer;
import com.shiroha.mmdskin.player.sync.BodyPreviewClient;
import com.shiroha.mmdskin.MmdSkin;
import com.shiroha.mmdskin.api.BodyContactWatch;
import com.shiroha.mmdskin.api.BodyInteractionApi;
import com.shiroha.mmdskin.api.BodyInteractionApi.GestureDecision;
import com.shiroha.mmdskin.api.BodyInteractionApi.PullFeedback;
import com.shiroha.mmdskin.api.BodyManipulationApi;
import com.shiroha.mmdskin.api.BodyPullGuides;
import com.shiroha.mmdskin.api.MorphEdit;
import com.shiroha.mmdskin.player.sync.MorphEditClient;
import com.shiroha.mmdskin.player.sync.PresentationAssetPacket;
import com.shiroha.mmdskin.player.sync.PresentationAssetServer;
import com.shiroha.mmdskin.player.sync.PresentationClient;
import com.shiroha.mmdskin.player.sync.PresentationPacket;
import com.shiroha.mmdskin.player.sync.ServerModelRegistry;
import java.util.Optional;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

public final class PresentationNetwork {
    private static final SimpleChannel BODY = channel("body_interaction_v5");
    private static final SimpleChannel PREVIEW = channel("body_preview_v1");
    private static final SimpleChannel MORPH_EDIT = channel("morph_edit_v1");
    private static final SimpleChannel BODY_WATCH = channel("body_contact_watch");
    private static final SimpleChannel PULL_GUIDES = channel("body_pull_guides_v5");
    private static final SimpleChannel CONTROL = channel("presentation");
    private static final SimpleChannel ASSETS = channel("presentation_assets");
    private static final SimpleChannel SCENE = channel("scene_layout");
    private record SceneEdit(String model) {}
    private record AssetToClient(PresentationAssetPacket packet) {}
    private record SignalToClient(PresentationPacket packet) {}

    private PresentationNetwork() {}

    private static SimpleChannel channel(String name) {
        return NetworkRegistry.newSimpleChannel(new ResourceLocation(MmdSkin.MOD_ID, name), () -> "1",
                NetworkRegistry.acceptMissingOr("1"), NetworkRegistry.acceptMissingOr("1"));
    }

    public static void register() {
        BodyInteractionApi.configureEntityReach(Player::getEntityReach);
        BodyManipulationApi.bindInvalidation(PresentationNetwork::sendGuide);
        BodyPreviewServer.bind(ModelStateNetwork::bodyObservers, (player, update) -> {
            if (player.connection != null && player.connection.connection.isConnected()
                    && PREVIEW.isRemotePresent(player.connection.connection)) {
                PREVIEW.send(PacketDistributor.PLAYER.with(() -> player), update);
            }
        });
        PREVIEW.registerMessage(0, BodyPreview.Request.class, BodyPreview.Request::write, BodyPreview.Request::read,
                (request, supplier) -> {
                    var ctx = supplier.get();
                    ctx.enqueueWork(() -> {
                        var sender = ctx.getSender();
                        if (sender == null || sender.connection == null || !sender.connection.connection.isConnected()
                                || !PREVIEW.isRemotePresent(sender.connection.connection)) return;
                        BodyPreviewServer.receive(sender, request);
                    });
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        PREVIEW.registerMessage(1, BodyPreview.Update.class, BodyPreview.Update::write, BodyPreview.Update::read,
                (update, supplier) -> {
                    var ctx = supplier.get();
                    ctx.enqueueWork(() -> BodyPreviewClient.receive(update));
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        MORPH_EDIT.registerMessage(0, MorphEdit.Request.class, MorphEdit.Request::write, MorphEdit.Request::read,
                (request, supplier) -> {
                    var ctx = supplier.get();
                    var sender = ctx.getSender();
                    ctx.enqueueWork(() -> {
                        if (sender == null || sender.connection == null || !sender.connection.connection.isConnected()
                                || !MORPH_EDIT.isRemotePresent(sender.connection.connection)) return;
                        MORPH_EDIT.send(PacketDistributor.PLAYER.with(() -> sender), MorphEdit.receive(sender, request));
                    });
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        MORPH_EDIT.registerMessage(1, MorphEdit.Reply.class, MorphEdit.Reply::write, MorphEdit.Reply::read,
                (reply, supplier) -> {
                    var ctx = supplier.get();
                    ctx.enqueueWork(() -> MorphEditClient.receive(reply));
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        PULL_GUIDES.registerMessage(0, BodyPullGuides.Request.class, BodyPullGuides.Request::write,
                BodyPullGuides.Request::read, (request, supplier) -> {
                    var ctx = supplier.get();
                    var sender = ctx.getSender();
                    ctx.enqueueWork(() -> {
                        var reply = BodyPullGuides.receive(sender, request);
                        if (reply != null) sendGuide(sender, reply);
                    });
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        PULL_GUIDES.registerMessage(1, BodyPullGuides.Reply.class, BodyPullGuides.Reply::write,
                BodyPullGuides.Reply::read, (reply, supplier) -> {
                    var ctx = supplier.get();
                    ctx.enqueueWork(() -> com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.receivePullGuides(reply));
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        BODY_WATCH.registerMessage(0, BodyContactWatch.Request.class, BodyContactWatch.Request::write,
                BodyContactWatch.Request::read, (request, supplier) -> {
                    var ctx = supplier.get();
                    var sender = ctx.getSender();
                    ctx.enqueueWork(() -> BodyInteractionApi.watch(sender, request, decision ->
                            BODY_WATCH.send(PacketDistributor.PLAYER.with(() -> sender), decision)));
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        BODY_WATCH.registerMessage(1, BodyContactWatch.Decision.class, BodyContactWatch.Decision::write,
                BodyContactWatch.Decision::read, (decision, supplier) -> {
                    var ctx = supplier.get();
                    ctx.enqueueWork(() -> com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.receiveContactWatch(decision));
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        BODY.registerMessage(0, com.shiroha.mmdskin.api.BodyInteractionApi.Sample.class,
                com.shiroha.mmdskin.api.BodyInteractionApi.Sample::write, com.shiroha.mmdskin.api.BodyInteractionApi.Sample::read,
                (sample, supplier) -> {
                    var ctx = supplier.get();
                    var sender = ctx.getSender();
                    ctx.enqueueWork(() -> BodyInteractionApi.receive(sender, sample,
                            feedback -> sendBody(sender, feedback), decision -> sendBody(sender, decision)));
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        BODY.registerMessage(1, PullFeedback.class, PullFeedback::write, PullFeedback::read, (feedback, supplier) -> {
            var ctx = supplier.get();
            ctx.enqueueWork(() -> com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.receivePullFeedback(feedback));
            ctx.setPacketHandled(true);
        }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        BODY.registerMessage(2, GestureDecision.class, GestureDecision::write, GestureDecision::read, (decision, supplier) -> {
            var ctx = supplier.get();
            ctx.enqueueWork(() -> com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.receiveGestureDecision(decision));
            ctx.setPacketHandled(true);
        }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        SCENE.registerMessage(0, SceneEdit.class, (edit, out) -> out.writeUtf(edit.model(), 240),
                in -> new SceneEdit(in.readUtf(240)), (edit, supplier) -> {
                    var ctx = supplier.get();
                    ctx.enqueueWork(() -> com.shiroha.mmdskin.scene.ServerSceneLayout.update(ctx.getSender(), edit.model(),
                            PresentationNetwork::sendScene));
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        SCENE.registerMessage(1, com.shiroha.mmdskin.scene.ScenePlacement.class,
                com.shiroha.mmdskin.scene.ScenePlacement::write, com.shiroha.mmdskin.scene.ScenePlacement::read,
                (layout, supplier) -> {
                    var ctx = supplier.get();
                    ctx.enqueueWork(() -> com.shiroha.mmdskin.scene.client.SceneModelManager.getInstance().receive(layout));
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CONTROL.registerMessage(0, PresentationPacket.class, PresentationPacket::write, PresentationPacket::read,
                (message, supplier) -> {
                    var ctx = supplier.get();
                    ctx.enqueueWork(() -> ServerModelRegistry.declare(ctx.getSender(), message, PresentationNetwork::send));
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CONTROL.registerMessage(1, SignalToClient.class, (message, out) -> message.packet.write(out),
                in -> new SignalToClient(PresentationPacket.read(in)), (message, supplier) -> {
                    var ctx = supplier.get();
                    ctx.enqueueWork(() -> PresentationClient.receive(message.packet));
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ASSETS.registerMessage(0, PresentationAssetPacket.class, PresentationAssetPacket::write, PresentationAssetPacket::read,
                (message, supplier) -> {
                    var ctx = supplier.get();
                    PresentationAssetServer.enqueue(ctx.getSender(), message);
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ASSETS.registerMessage(1, AssetToClient.class, (message, out) -> message.packet.write(out),
                in -> new AssetToClient(PresentationAssetPacket.read(in)), (message, supplier) -> {
                    var ctx = supplier.get();
                    ctx.enqueueWork(() -> PresentationClient.receive(message.packet));
                    ctx.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        var bus = MinecraftForge.EVENT_BUS;
        bus.addListener((TickEvent.ServerTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END) com.shiroha.mmdskin.api.BodyInteractionApi.tick(event.getServer());
        });
        bus.addListener((ServerStoppedEvent event) -> com.shiroha.mmdskin.api.BodyInteractionApi.clear());
        bus.addListener((ServerStartedEvent event) -> PresentationAssetServer.start(event.getServer(), PresentationNetwork::sendAsset));
        bus.addListener((ServerStoppedEvent event) -> ServerModelRegistry.clear());
        bus.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                send(player, PresentationAssetServer.hello());
                com.shiroha.mmdskin.scene.ServerSceneLayout.sync(player, PresentationNetwork::sendScene);
            }
        });
        bus.addListener((PlayerEvent.PlayerChangedDimensionEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player)
                com.shiroha.mmdskin.scene.ServerSceneLayout.sync(player, PresentationNetwork::sendScene);
        });
        bus.addListener((PlayerEvent.StartTracking event) -> {
            if (event.getEntity() instanceof ServerPlayer observer && event.getTarget() instanceof ServerPlayer owner) {
                ServerModelRegistry.tracking(observer, owner, true, PresentationNetwork::send);
                com.shiroha.mmdskin.forge.stage.ForgeStageSessionRegistry.getInstance()
                        .onTracking(observer.getServer(), observer, owner);
            }
        });
        bus.addListener((PlayerEvent.StopTracking event) -> {
            if (event.getEntity() instanceof ServerPlayer observer && event.getTarget() instanceof ServerPlayer owner) {
                ServerModelRegistry.tracking(observer, owner, false, PresentationNetwork::send);
            }
        });
        bus.addListener((TickEvent.ServerTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END) PresentationAssetServer.tick(event.getServer(), PresentationNetwork::sendAsset);
        });
    }

    public static void bindClient() {
        BodyPreviewClient.bind(request -> {
            var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
            if (connection == null || !PREVIEW.isRemotePresent(connection.getConnection())) return false;
            PREVIEW.sendToServer(request);
            return true;
        });
        MorphEditClient.bind(() -> {
            var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
            if (connection == null) return MorphEditClient.Mode.LOCAL;
            if (MORPH_EDIT.isRemotePresent(connection.getConnection())) return MorphEditClient.Mode.SERVER;
            return BODY.isRemotePresent(connection.getConnection()) || CONTROL.isRemotePresent(connection.getConnection())
                    ? MorphEditClient.Mode.READ_ONLY : MorphEditClient.Mode.LOCAL;
        }, request -> {
            var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
            if (connection == null || !MORPH_EDIT.isRemotePresent(connection.getConnection())) return false;
            MORPH_EDIT.sendToServer(request);
            return true;
        });
        com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.bindPullGuides(request -> {
            var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
            if (connection == null || !PULL_GUIDES.isRemotePresent(connection.getConnection())) return false;
            PULL_GUIDES.sendToServer(request);
            return true;
        });
        com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.bindContactWatch(request -> {
            var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
            if (connection == null || !BODY_WATCH.isRemotePresent(connection.getConnection())) return false;
            BODY_WATCH.sendToServer(request);
            return true;
        });
        com.shiroha.mmdskin.ui.selector.BodyInteractionScreen.bindTransport(sample -> {
            var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
            if (connection != null && BODY.isRemotePresent(connection.getConnection())) BODY.sendToServer(sample);
        });
        PresentationClient.bind(CONTROL::sendToServer, ASSETS::sendToServer);
        com.shiroha.mmdskin.scene.client.SceneModelManager.bindNetwork(model -> {
            var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
            if (connection == null || !SCENE.isRemotePresent(connection.getConnection())) return false;
            SCENE.sendToServer(new SceneEdit(model));
            return true;
        });
    }

    private static void sendScene(ServerPlayer player, com.shiroha.mmdskin.scene.ScenePlacement placement) {
        if (player.connection != null && SCENE.isRemotePresent(player.connection.connection))
            SCENE.send(PacketDistributor.PLAYER.with(() -> player), placement);
    }

    private static void sendGuide(ServerPlayer player, BodyPullGuides.Reply reply) {
        if (player.connection != null && player.connection.connection.isConnected()
                && PULL_GUIDES.isRemotePresent(player.connection.connection))
            PULL_GUIDES.send(PacketDistributor.PLAYER.with(() -> player), reply);
    }

    private static void sendBody(ServerPlayer player, Object message) {
        if (player.connection != null && player.connection.connection.isConnected())
            BODY.send(PacketDistributor.PLAYER.with(() -> player), message);
    }

    public static boolean supports(ServerPlayer player) {
        return player.connection != null && CONTROL.isRemotePresent(player.connection.connection);
    }

    private static void send(ServerPlayer player, PresentationPacket packet) {
        if (supports(player)) CONTROL.send(PacketDistributor.PLAYER.with(() -> player), new SignalToClient(packet));
    }

    private static void sendAsset(ServerPlayer player, PresentationAssetPacket packet) {
        if (player.connection != null && ASSETS.isRemotePresent(player.connection.connection)) {
            ASSETS.send(PacketDistributor.PLAYER.with(() -> player), new AssetToClient(packet));
        }
    }
}
