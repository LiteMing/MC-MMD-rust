package com.shiroha.mmdskin.forge.network;

import com.shiroha.mmdskin.MmdSkin;
import com.shiroha.mmdskin.api.DigitalHumanApi;
import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.api.BodyMorphTransitionApi;
import com.shiroha.mmdskin.api.SurfaceCanvasApi;
import com.shiroha.mmdskin.surface.SurfaceCanvasPacket;
import com.shiroha.mmdskin.render.shader.SurfaceCanvasClient;
import com.shiroha.mmdskin.render.pipeline.BodyMorphTransitionClient;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanAction;
import com.shiroha.mmdskin.digitalhuman.DigitalHumanClientController;
import com.shiroha.mmdskin.api.ModelStateApi.State;
import com.shiroha.mmdskin.command.MmdSkinCommandSuggestions;
import com.shiroha.mmdskin.entity.EntityTypeModelRuleService;
import com.shiroha.mmdskin.compat.cchat.NpcSpeechPresentationController;
import com.shiroha.mmdskin.model.runtime.ScriptedModelStateClient;
import com.shiroha.mmdskin.player.sync.EntityModelBindingRequestService;
import com.shiroha.mmdskin.render.pipeline.EyeTrackingHelper;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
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
    private static SimpleChannel bodyMorphs;
    private static SimpleChannel surfaceCanvas;
    private static final java.util.Map<LivingEntity, java.util.Set<ServerPlayer>> BODY_OBSERVERS =
            new java.util.WeakHashMap<>();

    private ModelStateNetwork() {}

    public static void register() {
        MmdSkinCommandSuggestions.register();
        channel = NetworkRegistry.newSimpleChannel(new ResourceLocation(MmdSkin.MOD_ID, "model_state"), () -> VERSION,
                NetworkRegistry.acceptMissingOr(VERSION), NetworkRegistry.acceptMissingOr(VERSION));
        channel.registerMessage(0, Snapshot.class, Snapshot::encode, Snapshot::decode, Snapshot::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        channel.registerMessage(1, DigitalHumanPacket.class, DigitalHumanPacket::encode, DigitalHumanPacket::decode,
                DigitalHumanPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        channel.registerMessage(2, EntityModelBindingRequest.class,
                EntityModelBindingRequest::encode, EntityModelBindingRequest::decode,
                EntityModelBindingRequest::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        bodyMorphs = NetworkRegistry.newSimpleChannel(new ResourceLocation(MmdSkin.MOD_ID, "body_morphs_v6"), () -> VERSION,
                NetworkRegistry.acceptMissingOr(VERSION), NetworkRegistry.acceptMissingOr(VERSION));
        bodyMorphs.registerMessage(0, BodyMorphTransitionApi.Snapshot.class, BodyMorphTransitionApi.Snapshot::write,
                BodyMorphTransitionApi.Snapshot::read, (snapshot, supplier) -> {
                    var context = supplier.get();
                    context.enqueueWork(() -> BodyMorphTransitionClient.receive(snapshot));
                    context.setPacketHandled(true);
                }, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        surfaceCanvas = NetworkRegistry.newSimpleChannel(new ResourceLocation(MmdSkin.MOD_ID, "surface_canvas_v1"), () -> VERSION,
                NetworkRegistry.acceptMissingOr(VERSION), NetworkRegistry.acceptMissingOr(VERSION));
        surfaceCanvas.registerMessage(0, SurfaceCanvasPacket.class, SurfaceCanvasPacket::encode, SurfaceCanvasPacket::decode,
                (packet, supplier) -> { var context = supplier.get(); context.enqueueWork(() -> SurfaceCanvasClient.receivePacket(packet)); context.setPacketHandled(true); },
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        EntityModelBindingRequestService.setSender(ModelStateNetwork::sendEntityModelBindingRequest);
        ModelStateApi.bindTransport(ModelStateNetwork::broadcast);
        DigitalHumanApi.bindTransport(ModelStateNetwork::broadcastDigitalHuman);
        BodyMorphTransitionApi.bindTransport(ModelStateNetwork::broadcastBodyMorphs);
        SurfaceCanvasApi.bindTransport(ModelStateNetwork::broadcastSurfaceCanvas);
        MinecraftForge.EVENT_BUS.addListener(ModelStateNetwork::entityJoined);
        MinecraftForge.EVENT_BUS.addListener(ModelStateNetwork::startTracking);
        MinecraftForge.EVENT_BUS.addListener(ModelStateNetwork::stopTracking);
        MinecraftForge.EVENT_BUS.addListener(ModelStateNetwork::entityLeft);
        MinecraftForge.EVENT_BUS.addListener(ModelStateNetwork::playerLoggedIn);
        MinecraftForge.EVENT_BUS.addListener(ModelStateNetwork::playerChangedDimension);
        MinecraftForge.EVENT_BUS.addListener(ModelStateNetwork::playerRespawn);
        MinecraftForge.EVENT_BUS.addListener(ModelStateNetwork::playerClone);
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.server.ServerStoppedEvent event) -> BODY_OBSERVERS.clear());
    }

    private static void entityJoined(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity() instanceof LivingEntity living) {
            EntityTypeModelRuleService.reconcile(living);
        }
    }

    private static void startTracking(PlayerEvent.StartTracking event) {
        if (event.getEntity() instanceof ServerPlayer player && event.getTarget() instanceof LivingEntity target) {
            EntityTypeModelRuleService.reconcile(target);
            State state = ModelStateApi.getState(target);
            if (state != null) send(player, new Snapshot(target.getUUID(), state));
            for (DigitalHumanAction action : DigitalHumanApi.snapshotForNewObserver(target)) {
                sendDigitalHuman(player, action);
            }
            if (player.connection != null && bodyMorphs.isRemotePresent(player.connection.connection)) {
                BODY_OBSERVERS.computeIfAbsent(target, entity -> new java.util.HashSet<>()).add(player);
                syncBodyMorphs(player, target);
            }
            for (String model : SurfaceCanvasApi.models(target)) sendSurfaceCanvas(player,target,
                    new SurfaceCanvasApi.Update(SurfaceCanvasApi.Update.FULL_SYNC,model,"*",SurfaceCanvasApi.snapshot(target,model),0,0,0,0,0));
        }
    }

    private static void stopTracking(PlayerEvent.StopTracking event) {
        var observers = BODY_OBSERVERS.get(event.getTarget());
        if (observers != null) observers.remove(event.getEntity());
        if (event.getEntity() instanceof ServerPlayer player && event.getTarget() instanceof LivingEntity target
                && ModelStateApi.getState(target) != null) {
            send(player, new Snapshot(target.getUUID(), null));
        }
    }

    private static void entityLeft(EntityLeaveLevelEvent event) {
        if (!(event.getEntity() instanceof LivingEntity entity)) return;
        if (event.getLevel().isClientSide()) {
            ScriptedModelStateClient.clear(entity.getUUID());
            SurfaceCanvasClient.remove(entity.getUUID());
            NpcSpeechPresentationController.removeEntity(entity.getUUID());
            EyeTrackingHelper.removeEntity(entity.getUUID());
        } else {
            BODY_OBSERVERS.remove(entity);
        }
    }

    private static void playerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            syncSelf(player);
        }
    }

    private static void playerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            syncSelf(player);
        }
    }

    private static void playerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            syncSelf(player);
        }
    }

    private static void playerClone(PlayerEvent.Clone event) {
        if (event.getOriginal() instanceof ServerPlayer from && event.getEntity() instanceof ServerPlayer to) {
            ModelStateApi.copyPersistentState(from, to);
        }
    }

    private static void syncSelf(ServerPlayer player) {
        syncBodyMorphs(player, player);
        State state = ModelStateApi.getState(player);
        if (state != null) {
            send(player, new Snapshot(player.getUUID(), state));
        }
        for (DigitalHumanAction action : DigitalHumanApi.snapshotForNewObserver(player)) {
            sendDigitalHuman(player, action);
        }
        for (String model : SurfaceCanvasApi.models(player)) sendSurfaceCanvas(player,player,
                new SurfaceCanvasApi.Update(SurfaceCanvasApi.Update.FULL_SYNC,model,"*",SurfaceCanvasApi.snapshot(player,model),0,0,0,0,0));
    }

    private static void syncBodyMorphs(ServerPlayer player, LivingEntity target) {
        for (var snapshot : BodyMorphTransitionApi.snapshots(target)) sendBodyMorphs(player, snapshot);
    }

    private static void broadcastBodyMorphs(LivingEntity entity, BodyMorphTransitionApi.Snapshot snapshot) {
        for (var player : BODY_OBSERVERS.getOrDefault(entity, java.util.Set.of())) sendBodyMorphs(player, snapshot);
        if (entity instanceof ServerPlayer player) sendBodyMorphs(player, snapshot);
    }

    private static void broadcastSurfaceCanvas(LivingEntity entity, SurfaceCanvasApi.Update update) {
        if (!(entity.level() instanceof ServerLevel level)) return;
        SurfaceCanvasPacket packet = canvasPacket(entity, update);
        for (ServerPlayer observer : level.getChunkSource().chunkMap.getPlayers(entity.chunkPosition(), false))
            sendSurfaceCanvas(observer, packet);
        if (entity instanceof ServerPlayer player) sendSurfaceCanvas(player, packet);
    }

    private static void sendSurfaceCanvas(ServerPlayer player, LivingEntity entity, SurfaceCanvasApi.Update update) {
        sendSurfaceCanvas(player, canvasPacket(entity, update));
    }

    private static SurfaceCanvasPacket canvasPacket(LivingEntity entity, SurfaceCanvasApi.Update update) {
        var data = update.snapshot() == null ? new net.minecraft.nbt.CompoundTag() : update.snapshot().copy();
        String material = update.material();
        if (update.kind() == SurfaceCanvasApi.Update.STROKE) {
            if (!data.contains("m")) {
                var strokes = data.getList("strokes", 10);
                data = strokes.isEmpty() ? new net.minecraft.nbt.CompoundTag() : strokes.getCompound(strokes.size() - 1).copy();
            }
        } else if (update.kind() == SurfaceCanvasApi.Update.CLEAR) {
            data = new net.minecraft.nbt.CompoundTag(); data.putInt("mask", (int) update.x());
        }
        return new SurfaceCanvasPacket(update.kind(), entity.getUUID(), update.model(), material, data,
                (float) update.x(), (float) update.y(), (float) update.z(), (float) update.radius(), (float) update.strength());
    }

    private static void sendSurfaceCanvas(ServerPlayer player, SurfaceCanvasPacket packet) {
        if (player.connection != null && surfaceCanvas.isRemotePresent(player.connection.connection))
            surfaceCanvas.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    private static void sendBodyMorphs(ServerPlayer player, BodyMorphTransitionApi.Snapshot snapshot) {
        if (player.connection != null && bodyMorphs.isRemotePresent(player.connection.connection))
            bodyMorphs.send(PacketDistributor.PLAYER.with(() -> player), snapshot);
    }

    private static void broadcast(LivingEntity entity, State state) {
        if (!(entity.level() instanceof ServerLevel level)) return;
        var snapshot = new Snapshot(entity.getUUID(), state);
        for (ServerPlayer observer : level.getChunkSource().chunkMap.getPlayers(entity.chunkPosition(), false)) {
            if (observer != entity) send(observer, snapshot);
        }
        if (entity instanceof ServerPlayer player) send(player, snapshot);
        BodyMorphTransitionApi.syncSleepBinding(entity);
    }

    private static void send(ServerPlayer player, Snapshot snapshot) {
        if (player.connection != null && channel.isRemotePresent(player.connection.connection)) {
            channel.send(PacketDistributor.PLAYER.with(() -> player), snapshot);
        }
    }

    private static boolean sendEntityModelBindingRequest(int entityId, UUID entityUuid, String modelName, boolean resetToDefault) {
        if (channel == null) return false;
        try {
            channel.sendToServer(new EntityModelBindingRequest(entityId, entityUuid, modelName, resetToDefault));
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static void applyEntityModelBindingRequest(ServerPlayer sender, EntityModelBindingRequest request) {
        if (sender == null || !sender.hasPermissions(2)
                || (!request.resetToDefault() && !ModelStateApi.isValidId(request.modelName()))) return;
        var target = sender.serverLevel().getEntity(request.entityId());
        if (!(target instanceof LivingEntity living) || !request.entityUuid().equals(living.getUUID())) return;
        if (request.resetToDefault()) ModelStateApi.resetToDefault(living);
        else ModelStateApi.setState(living, request.modelName(), "", true);
    }

    private static void broadcastDigitalHuman(LivingEntity entity, DigitalHumanAction action) {
        if (!(entity.level() instanceof ServerLevel level)) return;
        var packet = new DigitalHumanPacket(action);
        for (ServerPlayer observer : level.getChunkSource().chunkMap.getPlayers(entity.chunkPosition(), false)) {
            if (observer != entity) sendDigitalHumanPacket(observer, packet);
        }
        if (entity instanceof ServerPlayer player) sendDigitalHumanPacket(player, packet);
    }

    private static void sendDigitalHuman(ServerPlayer player, DigitalHumanAction action) {
        sendDigitalHumanPacket(player, new DigitalHumanPacket(action));
    }

    private static void sendDigitalHumanPacket(ServerPlayer player, DigitalHumanPacket packet) {
        if (player.connection != null && channel.isRemotePresent(player.connection.connection)) {
            channel.send(PacketDistributor.PLAYER.with(() -> player), packet);
        }
    }

    private record DigitalHumanPacket(DigitalHumanAction action) {
        void encode(FriendlyByteBuf out) {
            action.encode(out);
        }

        static DigitalHumanPacket decode(FriendlyByteBuf in) {
            return new DigitalHumanPacket(DigitalHumanAction.decode(in));
        }

        void handle(Supplier<NetworkEvent.Context> context) {
            var ctx = context.get();
            ctx.enqueueWork(() -> DigitalHumanClientController.receiveAction(action));
            ctx.setPacketHandled(true);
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

    private record EntityModelBindingRequest(int entityId, UUID entityUuid, String modelName, boolean resetToDefault) {
        void encode(FriendlyByteBuf out) {
            out.writeInt(entityId);
            out.writeUUID(entityUuid);
            out.writeBoolean(resetToDefault);
            if (!resetToDefault) out.writeUtf(modelName, ModelStateApi.MAX_ID_LENGTH);
        }

        static EntityModelBindingRequest decode(FriendlyByteBuf in) {
            int entityId = in.readInt();
            UUID entityUuid = in.readUUID();
            boolean resetToDefault = in.readBoolean();
            String modelName = resetToDefault ? "" : in.readUtf(ModelStateApi.MAX_ID_LENGTH);
            return new EntityModelBindingRequest(entityId, entityUuid, modelName, resetToDefault);
        }

        void handle(Supplier<NetworkEvent.Context> context) {
            NetworkEvent.Context ctx = context.get();
            ctx.enqueueWork(() -> applyEntityModelBindingRequest(ctx.getSender(), this));
            ctx.setPacketHandled(true);
        }
    }
}
