package com.shiroha.mmdskin.fabric.network;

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
import java.util.UUID;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

public final class ModelStateNetwork {
    public static final ResourceLocation CHANNEL = new ResourceLocation(MmdSkin.MOD_ID, "model_state");
    public static final ResourceLocation DIGITAL_HUMAN_CHANNEL = new ResourceLocation(MmdSkin.MOD_ID, "digital_human");
    public static final ResourceLocation BIND_REQUEST_CHANNEL = new ResourceLocation(MmdSkin.MOD_ID, "model_state_bind_request");

    private static final ResourceLocation BODY_MORPHS = new ResourceLocation(MmdSkin.MOD_ID, "body_morphs_v6");
    private static final ResourceLocation SURFACE_CANVAS = new ResourceLocation(MmdSkin.MOD_ID, "surface_canvas_v1");

    private ModelStateNetwork() {}

    public static void registerServer() {
        MmdSkinCommandSuggestions.register();
        ModelStateApi.bindTransport(ModelStateNetwork::broadcast);
        DigitalHumanApi.bindTransport(ModelStateNetwork::broadcastDigitalHuman);
        BodyMorphTransitionApi.bindTransport(ModelStateNetwork::broadcastBodyMorphs);
        SurfaceCanvasApi.bindTransport(ModelStateNetwork::broadcastSurfaceCanvas);
        ServerPlayNetworking.registerGlobalReceiver(BIND_REQUEST_CHANNEL, (server, player, handler, buf, responseSender) -> {
            int entityId = buf.readInt();
            UUID entityUuid = buf.readUUID();
            boolean resetToDefault = buf.readBoolean();
            String modelName = resetToDefault ? "" : buf.readUtf(ModelStateApi.MAX_ID_LENGTH);
            server.execute(() -> applyEntityModelBindingRequest(player, entityId, entityUuid, modelName, resetToDefault));
        });

        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (entity instanceof LivingEntity living) {
                EntityTypeModelRuleService.reconcile(living);
            }
        });

        EntityTrackingEvents.START_TRACKING.register((tracked, player) -> {
            if (tracked instanceof LivingEntity living) {
                EntityTypeModelRuleService.reconcile(living);
                State state = ModelStateApi.getState(living);
                if (state != null) {
                    send(player, living.getUUID(), state);
                }
                for (DigitalHumanAction action : DigitalHumanApi.snapshotForNewObserver(living)) {
                    sendDigitalHuman(player, action);
                }
                syncBodyMorphs(player, living);
                for (String model : SurfaceCanvasApi.models(living)) sendSurfaceCanvas(player, living, new SurfaceCanvasApi.Update(
                        SurfaceCanvasApi.Update.FULL_SYNC, model, "*", SurfaceCanvasApi.snapshot(living, model), 0,0,0,0,0));
            }
        });

        EntityTrackingEvents.STOP_TRACKING.register((tracked, player) -> {
            if (tracked instanceof LivingEntity living && ModelStateApi.getState(living) != null) {
                send(player, living.getUUID(), null);
            }
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> syncSelf(handler.getPlayer()));
        ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register((player, origin, destination) -> syncSelf(player));
        ServerPlayerEvents.COPY_FROM.register((oldPlayer, newPlayer, alive) -> ModelStateApi.copyPersistentState(oldPlayer, newPlayer));
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> syncSelf(newPlayer));
    }

    @Environment(EnvType.CLIENT)
    public static void registerClient() {
        ClientPlayNetworking.registerGlobalReceiver(BODY_MORPHS, (client, handler, buf, responseSender) -> {
            var snapshot = BodyMorphTransitionApi.Snapshot.read(buf);
            client.execute(() -> BodyMorphTransitionClient.receive(snapshot));
        });
        ClientPlayNetworking.registerGlobalReceiver(SURFACE_CANVAS, (client, handler, buf, responseSender) -> {
            SurfaceCanvasPacket packet = SurfaceCanvasPacket.decode(buf);
            client.execute(() -> SurfaceCanvasClient.receivePacket(packet));
        });
        EntityModelBindingRequestService.setSender(ModelStateNetwork::sendEntityModelBindingRequest);
        ClientPlayNetworking.registerGlobalReceiver(CHANNEL, (client, handler, buf, responseSender) -> {
            UUID entityId = buf.readUUID();
            State state = buf.readBoolean()
                    ? new State(buf.readUtf(ModelStateApi.MAX_ID_LENGTH),
                            buf.readUtf(ModelStateApi.MAX_ID_LENGTH),
                            buf.readBoolean())
                    : null;
            client.execute(() -> ScriptedModelStateClient.receive(entityId, state));
        });

        ClientPlayNetworking.registerGlobalReceiver(DIGITAL_HUMAN_CHANNEL, (client, handler, buf, responseSender) -> {
            DigitalHumanAction action = DigitalHumanAction.decode(buf);
            client.execute(() -> DigitalHumanClientController.receiveAction(action));
        });

        ClientEntityEvents.ENTITY_UNLOAD.register((entity, world) -> {
            if (entity instanceof LivingEntity living) {
                ScriptedModelStateClient.clear(living.getUUID());
                NpcSpeechPresentationController.removeEntity(living.getUUID());
                EyeTrackingHelper.removeEntity(living.getUUID());
                SurfaceCanvasClient.remove(living.getUUID());
            }
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            ScriptedModelStateClient.clear();
            NpcSpeechPresentationController.clear();
            EyeTrackingHelper.clear();
            SurfaceCanvasClient.clear();
        }));
    }

    private static void broadcastSurfaceCanvas(LivingEntity entity, SurfaceCanvasApi.Update update) {
        for (ServerPlayer player : PlayerLookup.tracking(entity)) sendSurfaceCanvas(player,entity,update);
        if (entity instanceof ServerPlayer player) sendSurfaceCanvas(player,entity,update);
    }

    private static void sendSurfaceCanvas(ServerPlayer player, LivingEntity entity, SurfaceCanvasApi.Update update) {
        if (!ServerPlayNetworking.canSend(player, SURFACE_CANVAS)) return;
        var data = update.snapshot() == null ? new net.minecraft.nbt.CompoundTag() : update.snapshot().copy();
        if (update.kind() == SurfaceCanvasApi.Update.STROKE) {
            if (!data.contains("m")) {
                var strokes = data.getList("strokes", 10);
                data = strokes.isEmpty() ? new net.minecraft.nbt.CompoundTag() : strokes.getCompound(strokes.size() - 1).copy();
            }
        } else if (update.kind() == SurfaceCanvasApi.Update.CLEAR) {
            data = new net.minecraft.nbt.CompoundTag(); data.putInt("mask", (int) update.x());
        }
        SurfaceCanvasPacket packet = new SurfaceCanvasPacket(update.kind(), entity.getUUID(), update.model(), update.material(), data,
                (float) update.x(), (float) update.y(), (float) update.z(), (float) update.radius(), (float) update.strength());
        FriendlyByteBuf out=PacketByteBufs.create(); packet.encode(out); ServerPlayNetworking.send(player,SURFACE_CANVAS,out);
    }

    private static boolean sendEntityModelBindingRequest(int entityId, UUID entityUuid, String modelName, boolean resetToDefault) {
        if (!ClientPlayNetworking.canSend(BIND_REQUEST_CHANNEL)) return false;
        FriendlyByteBuf out = PacketByteBufs.create();
        out.writeInt(entityId);
        out.writeUUID(entityUuid);
        out.writeBoolean(resetToDefault);
        if (!resetToDefault) out.writeUtf(modelName, ModelStateApi.MAX_ID_LENGTH);
        ClientPlayNetworking.send(BIND_REQUEST_CHANNEL, out);
        return true;
    }

    private static void applyEntityModelBindingRequest(ServerPlayer sender, int entityId, UUID entityUuid,
                                                        String modelName, boolean resetToDefault) {
        if (sender == null || !sender.hasPermissions(2)
                || (!resetToDefault && !ModelStateApi.isValidId(modelName))) return;
        var target = sender.serverLevel().getEntity(entityId);
        if (!(target instanceof LivingEntity living) || !entityUuid.equals(living.getUUID())) return;
        if (resetToDefault) ModelStateApi.resetToDefault(living);
        else ModelStateApi.setState(living, modelName, "", true);
    }

    private static void syncSelf(ServerPlayer player) {
        syncBodyMorphs(player, player);
        State state = ModelStateApi.getState(player);
        if (state != null) {
            send(player, player.getUUID(), state);
        }
        for (DigitalHumanAction action : DigitalHumanApi.snapshotForNewObserver(player)) {
            sendDigitalHuman(player, action);
        }
        for (String model : SurfaceCanvasApi.models(player)) sendSurfaceCanvas(player, player,
                new SurfaceCanvasApi.Update(SurfaceCanvasApi.Update.FULL_SYNC, model, "*", SurfaceCanvasApi.snapshot(player,model),0,0,0,0,0));
    }

    private static void syncBodyMorphs(ServerPlayer player, LivingEntity target) {
        for (var snapshot : BodyMorphTransitionApi.snapshots(target)) sendBodyMorphs(player, snapshot);
    }

    private static void broadcastBodyMorphs(LivingEntity entity, BodyMorphTransitionApi.Snapshot snapshot) {
        for (ServerPlayer player : PlayerLookup.tracking(entity)) {
            if (player != entity) sendBodyMorphs(player, snapshot);
        }
        if (entity instanceof ServerPlayer player) sendBodyMorphs(player, snapshot);
    }

    private static void sendBodyMorphs(ServerPlayer player, BodyMorphTransitionApi.Snapshot snapshot) {
        if (!ServerPlayNetworking.canSend(player, BODY_MORPHS)) return;
        FriendlyByteBuf out = PacketByteBufs.create();
        snapshot.write(out);
        ServerPlayNetworking.send(player, BODY_MORPHS, out);
    }

    private static void broadcast(LivingEntity entity, State state) {
        for (ServerPlayer observer : PlayerLookup.tracking(entity)) {
            if (observer != entity) {
                send(observer, entity.getUUID(), state);
            }
        }
        if (entity instanceof ServerPlayer player) {
            send(player, player.getUUID(), state);
        }
        BodyMorphTransitionApi.syncSleepBinding(entity);
    }

    private static void send(ServerPlayer player, UUID entityId, State state) {
        if (!ServerPlayNetworking.canSend(player, CHANNEL)) {
            return;
        }
        FriendlyByteBuf out = PacketByteBufs.create();
        out.writeUUID(entityId);
        out.writeBoolean(state != null);
        if (state != null) {
            out.writeUtf(state.modelId(), ModelStateApi.MAX_ID_LENGTH);
            out.writeUtf(state.animationId(), ModelStateApi.MAX_ID_LENGTH);
            out.writeBoolean(state.loop());
        }
        ServerPlayNetworking.send(player, CHANNEL, out);
    }

    private static void broadcastDigitalHuman(LivingEntity entity, DigitalHumanAction action) {
        for (ServerPlayer observer : PlayerLookup.tracking(entity)) {
            if (observer != entity) {
                sendDigitalHuman(observer, action);
            }
        }
        if (entity instanceof ServerPlayer player) {
            sendDigitalHuman(player, action);
        }
    }

    private static void sendDigitalHuman(ServerPlayer player, DigitalHumanAction action) {
        if (!ServerPlayNetworking.canSend(player, DIGITAL_HUMAN_CHANNEL)) {
            return;
        }
        FriendlyByteBuf out = PacketByteBufs.create();
        action.encode(out);
        ServerPlayNetworking.send(player, DIGITAL_HUMAN_CHANNEL, out);
    }
}
