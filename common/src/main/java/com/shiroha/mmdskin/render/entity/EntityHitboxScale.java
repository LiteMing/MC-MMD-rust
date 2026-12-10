package com.shiroha.mmdskin.render.entity;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;

/**
 * Scales an MMD model on a non-player entity by how its hitbox compares with the player's.
 *
 * <p>At the player hitbox a model keeps its own proportion (MMD models are a little taller or shorter than the
 * player, and that is intended). Entity types close to the player's height (villagers, maids, zombies) keep that
 * proportion too. Only clearly smaller or larger types (a chicken, {@code minecraft:giant}) scale by their standing
 * height over the player's, so the model fills roughly the same share of their hitbox. The type's standing height is
 * used, never the pose height, so crouching, swimming or sleeping never resizes the model; babies keep their own
 * half scale on top of this.</p>
 */
public final class EntityHitboxScale {
    public static final float PLAYER_HEIGHT = 1.8f;
    /** Ratios within [1 / (1 + BAND), 1 + BAND] of the player's height keep the model's own proportion. */
    public static final float BAND = 0.25f;
    public static final float MIN = 0.2f, MAX = 8f;

    private EntityHitboxScale() {}

    public static float of(Entity entity) {
        if (entity == null || entity instanceof Player) return 1f;
        EntityType<?> type = entity.getType();
        return type == null ? 1f : forHeight(type.getDimensions().height);
    }

    public static float forHeight(float height) {
        if (!(height > 0) || !Float.isFinite(height)) return 1f;
        float ratio = height / PLAYER_HEIGHT;
        if (ratio >= 1f / (1f + BAND) && ratio <= 1f + BAND) return 1f;
        return Math.max(MIN, Math.min(MAX, ratio));
    }
}
