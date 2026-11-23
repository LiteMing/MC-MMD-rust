package com.shiroha.mmdskin.forge.network;

import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.api.ModelStateApi.State;
import com.shiroha.mmdskin.model.runtime.ScriptedModelStateClient;
import com.shiroha.mmdskin.MmdSkin;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

public final class ModelStateNetwork {
    private static final String VERSION = "1";
    private static SimpleChannel channel;

    private ModelStateNetwork() {}

    public static void register() {
        channel = NetworkRegistry.newSimpleChannel(new ResourceLocation(MmdSkin.MOD_ID, "model_state"), () -> VERSION,
                NetworkRegistry.acceptMissingOr(VERSION), NetworkRegistry.acceptMissingOr(VERSION));
        channel.registerMessage(0, Snapshot.class, Snapshot::encode, Snapshot::decode, Snapshot::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ModelStateApi.bindTransport(ModelStateNetwork::broadcast);
        MinecraftForge.EVENT_BUS.addListener(ModelStateNetwork::startTracking);
        MinecraftForge.EVENT_BUS.addListener(ModelStateNetwork::stopTracking);
        MinecraftForge.EVENT_BUS.addListener(ModelStateNetwork::entityLeft);
    }

    private static void startTracking(PlayerEvent.StartTracking event) {
        if (event.getEntity() instanceof ServerPlayer player && event.getTarget() instanceof LivingEntity target) {
            State state = ModelStateApi.getState(target);
            if (state != null) send(player, new Snapshot(target.getUUID(), state));
        }
    }

    private static void stopTracking(PlayerEvent.StopTracking event) {
        if (event.getEntity() instanceof ServerPlayer player && event.getTarget() instanceof LivingEntity target
                && ModelStateApi.getState(target) != null) {
            send(player, new Snapshot(target.getUUID(), null));
        }
    }

    private static void entityLeft(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide() && event.getEntity() instanceof LivingEntity entity) {
            ScriptedModelStateClient.receive(entity.getUUID(), null);
        }
    }

    private static void broadcast(LivingEntity entity, State state) {
        if (!(entity.level() instanceof ServerLevel level)) return;
        var snapshot = new Snapshot(entity.getUUID(), state);
        for (ServerPlayer observer : level.getChunkSource().chunkMap.getPlayers(entity.chunkPosition(), false)) {
            if (observer != entity) send(observer, snapshot);
        }
        if (entity instanceof ServerPlayer player) send(player, snapshot);
    }

    private static void send(ServerPlayer player, Snapshot snapshot) {
        if (player.connection != null && channel.isRemotePresent(player.connection.connection)) {
            channel.send(PacketDistributor.PLAYER.with(() -> player), snapshot);
        }
    }

    private record Snapshot(UUID entity, State state) {
        void encode(FriendlyByteBuf out) {
            out.writeUUID(entity);
            out.writeBoolean(state != null);
            if (state != null) {
                out.writeUtf(state.modelId(), ModelStateApi.MAX_ID_LENGTH);
                out.writeUtf(state.animationId(), ModelStateApi.MAX_ID_LENGTH);
                out.writeBoolean(state.loop());
            }
        }

        static Snapshot decode(FriendlyByteBuf in) {
            UUID entity = in.readUUID();
            State state = in.readBoolean() ? new State(in.readUtf(ModelStateApi.MAX_ID_LENGTH),
                    in.readUtf(ModelStateApi.MAX_ID_LENGTH), in.readBoolean()) : null;
            return new Snapshot(entity, state);
        }

        void handle(Supplier<NetworkEvent.Context> context) {
            var ctx = context.get();
            ctx.enqueueWork(() -> ScriptedModelStateClient.receive(entity, state));
            ctx.setPacketHandled(true);
        }
    }
}
