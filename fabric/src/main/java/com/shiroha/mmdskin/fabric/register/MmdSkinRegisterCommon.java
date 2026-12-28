package com.shiroha.mmdskin.fabric.register;

import com.shiroha.mmdskin.MmdSkin;
import com.shiroha.mmdskin.api.BodyMorphProfiles;
import com.shiroha.mmdskin.fabric.stage.FabricStageSessionRegistry;
import com.shiroha.mmdskin.player.sync.ServerModelRegistry;
import com.shiroha.mmdskin.player.sync.PlayerRelayBudget;
import com.shiroha.mmdskin.ui.network.NetworkOpCode;

import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.resource.IdentifiableResourceReloadListener;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.PackType;
import net.minecraft.world.entity.Entity;
import java.util.Collection;

import java.util.UUID;

/**
 * Fabric 服务端网络注册
 */
public class MmdSkinRegisterCommon {
    private static final PlayerRelayBudget RELAY_BUDGET = new PlayerRelayBudget();

    public static ResourceLocation SKIN_C2S = new ResourceLocation("3d-skin", "network_c2s");
    public static ResourceLocation SKIN_S2C = new ResourceLocation("3d-skin", "network_s2c");

    public static void Register() {
        ResourceManagerHelper.get(PackType.SERVER_DATA).registerReloadListener(new FabricBodyMorphProfiles());
        com.shiroha.mmdskin.fabric.network.PresentationNetwork.register();
        com.shiroha.mmdskin.fabric.network.ModelStateNetwork.registerServer();
        net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> com.shiroha.mmdskin.command.MmdSkinCommands.register(dispatcher));
        ServerPlayNetworking.registerGlobalReceiver(SKIN_C2S, (server, player, handler, buf, responseSender) -> {
            int opCode = buf.readInt();
            UUID claimedUUID = buf.readUUID();

            UUID realUUID = player.getUUID();
            if (!realUUID.equals(claimedUUID)) {
                return;
            }

            String strData = null;
            byte[] binaryData = null;
            int entityId = 0;
            int intArg = 0;

            if (opCode == NetworkOpCode.BONE_SYNC) {
                binaryData = buf.readByteArray(64 * 1024);
            } else if (NetworkOpCode.isStringPayload(opCode)) {
                strData = buf.readUtf();
            } else if (NetworkOpCode.isEntityStringPayload(opCode)) {
                entityId = buf.readInt();
                strData = buf.readUtf();
            } else {
                intArg = buf.readInt();
            }

            final String text = strData;
            final byte[] bytes = binaryData;
            final int targetId = entityId;
            final int number = intArg;
            server.execute(() -> {
                if (!RELAY_BUDGET.allow(realUUID, opCode, server.getTickCount())) return;
                if (opCode == NetworkOpCode.REQUEST_ALL_MODELS) {
                    ServerModelRegistry.sendAllTo((modelOwnerUUID, modelName) -> {
                        FriendlyByteBuf replyBuf = PacketByteBufs.create();
                        replyBuf.writeInt(NetworkOpCode.MODEL_SELECT);
                        replyBuf.writeUUID(modelOwnerUUID);
                        replyBuf.writeUtf(modelName);
                        ServerPlayNetworking.send(player, SKIN_S2C, replyBuf);
                    });
                    return;
                }
                if (opCode == NetworkOpCode.STAGE_MULTI) {
                    FabricStageSessionRegistry.getInstance().handlePacket(server, player, text);
                    return;
                }
                Collection<ServerPlayer> recipients;
                if (opCode == NetworkOpCode.MODEL_SELECT) {
                    if (!ServerModelRegistry.acceptLegacySelection(player, text)) return;
                    recipients = PlayerLookup.all(server);
                } else if (NetworkOpCode.isEntityStringPayload(opCode)) {
                    Entity target = player.level().getEntity(targetId);
                    if (target == null || player.distanceToSqr(target) > 32 * 32) return;
                    recipients = PlayerLookup.tracking(target);
                } else {
                    recipients = PlayerLookup.tracking(player);
                }
                for (ServerPlayer recipient : recipients) {
                    if (!recipient.equals(player) && ServerPlayNetworking.canSend(recipient, SKIN_S2C)) {
                        FriendlyByteBuf packet = PacketByteBufs.create();
                        packet.writeInt(opCode);
                        packet.writeUUID(realUUID);
                        if (opCode == NetworkOpCode.BONE_SYNC) {
                            packet.writeByteArray(bytes);
                        } else if (NetworkOpCode.isStringPayload(opCode)) {
                            packet.writeUtf(text);
                        } else if (NetworkOpCode.isEntityStringPayload(opCode)) {
                            packet.writeInt(targetId);
                            packet.writeUtf(text);
                        } else {
                            packet.writeInt(number);
                        }
                        ServerPlayNetworking.send(recipient, SKIN_S2C, packet);
                    }
                }
            });
        });

        net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.DISCONNECT.register(
                (handler, server) -> {
                    ServerModelRegistry.onPlayerLeave(handler.getPlayer().getUUID());
                    RELAY_BUDGET.remove(handler.getPlayer().getUUID());
                    FabricStageSessionRegistry.getInstance().onPlayerDisconnect(server, handler.getPlayer());
                });
    }

    private static final class FabricBodyMorphProfiles extends BodyMorphProfiles implements IdentifiableResourceReloadListener {
        @Override
        public ResourceLocation getFabricId() {
            return new ResourceLocation(MmdSkin.MOD_ID, "body_morph_profiles");
        }
    }
}
