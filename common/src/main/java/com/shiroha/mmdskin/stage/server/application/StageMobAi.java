package com.shiroha.mmdskin.stage.server.application;

import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;

public final class StageMobAi {
    private static final Map<Mob, Boolean> ORIGINAL = new WeakHashMap<>();

    private StageMobAi() {}

    public static Runnable pause(ServerPlayer host, UUID entityId) {
        if (host == null || !(host.serverLevel().getEntity(entityId) instanceof Mob mob)
                || !mob.isAlive() || mob.distanceToSqr(host) > 32 * 32 || ORIGINAL.containsKey(mob)) return null;
        boolean wasNoAi = mob.isNoAi();
        ORIGINAL.put(mob, wasNoAi);
        mob.setNoAi(true);
        mob.getNavigation().stop();
        return () -> {
            ORIGINAL.remove(mob);
            mob.setNoAi(wasNoAi);
        };
    }

    public static void saveOriginalState(Entity entity, CompoundTag tag) {
        if (entity instanceof Mob mob && !mob.level().isClientSide && Boolean.FALSE.equals(ORIGINAL.get(mob))) {
            tag.remove("NoAI");
        }
    }
}
