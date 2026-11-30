package com.shiroha.mmdskin.scene;

import com.shiroha.mmdskin.asset.catalog.ModelContent;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.saveddata.SavedData;

/** Stores and broadcasts the placed scene per server dimension. */
public final class ServerSceneLayout extends SavedData {
    private String model = "";
    private UUID owner;
    private double x, y, z;
    private float yaw;

    public static void update(ServerPlayer player, String model, BiConsumer<ServerPlayer, ScenePlacement> send) {
        if (player == null) return;
        var data = layout(player);
        if ((!model.isEmpty() && (!ModelContent.validRelativePath(model) || model.contains("/")))
                || (data.owner != null && !data.owner.equals(player.getUUID()) && !player.hasPermissions(2))) {
            data.sendTo(player, send);
            return;
        }
        data.model = model;
        data.owner = model.isEmpty() ? null : player.getUUID();
        data.x = player.getX();
        data.y = player.getY();
        data.z = player.getZ();
        data.yaw = player.getYRot();
        data.setDirty();
        for (ServerPlayer observer : player.serverLevel().players()) data.sendTo(observer, send);
    }

    public static void sync(ServerPlayer player, BiConsumer<ServerPlayer, ScenePlacement> send) {
        layout(player).sendTo(player, send);
    }

    private static ServerSceneLayout layout(ServerPlayer player) {
        return player.serverLevel().getDataStorage().computeIfAbsent(
                ServerSceneLayout::load, ServerSceneLayout::new, "mmdskin_scene");
    }

    private void sendTo(ServerPlayer player, BiConsumer<ServerPlayer, ScenePlacement> send) {
        send.accept(player, new ScenePlacement(player.level().dimension().location(), model, x, y, z, yaw));
    }

    private static ServerSceneLayout load(CompoundTag tag) {
        var result = new ServerSceneLayout();
        result.model = tag.getString("Model");
        result.owner = tag.hasUUID("Owner") ? tag.getUUID("Owner") : null;
        result.x = tag.getDouble("X");
        result.y = tag.getDouble("Y");
        result.z = tag.getDouble("Z");
        result.yaw = tag.getFloat("Yaw");
        return result;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        tag.putString("Model", model);
        if (owner != null) tag.putUUID("Owner", owner);
        tag.putDouble("X", x);
        tag.putDouble("Y", y);
        tag.putDouble("Z", z);
        tag.putFloat("Yaw", yaw);
        return tag;
    }
}
