package com.shiroha.mmdskin.entity;

import java.util.UUID;

public record ModelEntityTarget(
        int entityId,
        UUID uuid,
        String displayName,
        String modelName,
        boolean player,
        boolean localPlayer,
        double distanceSquared) {
}
