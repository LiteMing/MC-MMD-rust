package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.player.render.PlayerBoneRenderFrame;
import java.util.Optional;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;

/** Client-side queries for the evaluated PMX pose used to draw a player in the current world render pass. */
public final class PlayerBoneAttachmentApi {
    private PlayerBoneAttachmentApi() {}

    /**
     * Returns a caller-owned matrix mapping bone-local coordinates in the PMX runtime basis
     * to absolute Minecraft world coordinates. Call on the render thread, after this player
     * has been drawn and before the same world render pass ends. Use the selected model ID
     * and a bone name. Exact names take precedence over supported aliases for the same joint.
     * An unavailable draw, pose or bone returns empty.
     */
    public static Optional<Matrix4d> findWorldTransform(Player player, String modelId, String boneName) {
        return PlayerBoneRenderFrame.findWorldTransform(player, modelId, boneName);
    }

    /** Returns the absolute world position of the bone origin, with the same lifetime as the transform. */
    public static Optional<Vec3> findWorldPosition(Player player, String modelId, String boneName) {
        return findWorldTransform(player, modelId, boneName).map(matrix ->
                new Vec3(matrix.m30(), matrix.m31(), matrix.m32()));
    }
}
