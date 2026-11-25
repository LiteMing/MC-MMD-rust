package com.shiroha.mmdskin.forge.network;

import com.shiroha.mmdskin.MmdSkin;
import com.shiroha.mmdskin.player.sync.PresentationAssetPacket;
import com.shiroha.mmdskin.player.sync.PresentationAssetServer;
import com.shiroha.mmdskin.player.sync.PresentationClient;
import com.shiroha.mmdskin.player.sync.PresentationPacket;
import com.shiroha.mmdskin.player.sync.ServerModelRegistry;
import java.util.Optional;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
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
    private static final SimpleChannel CONTROL = channel("presentation");
    private static final SimpleChannel ASSETS = channel("presentation_assets");
    private record AssetToClient(PresentationAssetPacket packet) {}
    private record SignalToClient(PresentationPacket packet) {}

    private PresentationNetwork() {}

    private static SimpleChannel channel(String name) {
        return NetworkRegistry.newSimpleChannel(new ResourceLocation(MmdSkin.MOD_ID, name), () -> "1",
                NetworkRegistry.acceptMissingOr("1"), NetworkRegistry.acceptMissingOr("1"));
    }

    public static void register() {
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
        bus.addListener((ServerStartedEvent event) -> PresentationAssetServer.start(event.getServer(), PresentationNetwork::sendAsset));
        bus.addListener((ServerStoppedEvent event) -> ServerModelRegistry.clear());
        bus.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) send(player, PresentationAssetServer.hello());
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
        PresentationClient.bind(CONTROL::sendToServer, ASSETS::sendToServer);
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
