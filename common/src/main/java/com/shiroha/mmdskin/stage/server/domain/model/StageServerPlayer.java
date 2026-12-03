package com.shiroha.mmdskin.stage.server.domain.model;

import java.util.UUID;

public final class StageServerPlayer {
    private final UUID uuid;
    private final String name;
    private final boolean canAssignStageEntities;

    public StageServerPlayer(UUID uuid, String name) {
        this(uuid, name, false);
    }

    public StageServerPlayer(UUID uuid, String name, boolean canAssignStageEntities) {
        this.uuid = uuid;
        this.name = name;
        this.canAssignStageEntities = canAssignStageEntities;
    }

    public UUID getUuid() {
        return uuid;
    }

    public String getName() {
        return name;
    }

    public boolean canAssignStageEntities() {
        return canAssignStageEntities;
    }
}
