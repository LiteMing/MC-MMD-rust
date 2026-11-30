package com.shiroha.mmdskin.scene;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;

/** Position and asset name of the scene placed in a dimension. */
public record ScenePlacement(ResourceLocation dimension, String model, double x, double y, double z, float yaw) {
    public void write(FriendlyByteBuf out) {
        out.writeResourceLocation(dimension);
        out.writeUtf(model, 240);
        out.writeDouble(x);
        out.writeDouble(y);
        out.writeDouble(z);
        out.writeFloat(yaw);
    }

    public static ScenePlacement read(FriendlyByteBuf in) {
        return new ScenePlacement(in.readResourceLocation(), in.readUtf(240),
                in.readDouble(), in.readDouble(), in.readDouble(), in.readFloat());
    }
}
