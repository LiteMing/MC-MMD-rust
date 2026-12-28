package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.api.ModelStateApi.State;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;

/** A clear sent to the selecting player may also acknowledge their new local preference. */
public record ModelStateSnapshot(UUID entity, State state, String selection) {
    public ModelStateSnapshot(UUID entity, State state) {
        this(entity, state, null);
    }

    public void encode(FriendlyByteBuf out) {
        out.writeUUID(entity);
        out.writeBoolean(state != null);
        if (state != null) {
            out.writeUtf(state.modelId(), ModelStateApi.MAX_ID_LENGTH);
            out.writeUtf(state.animationId(), ModelStateApi.MAX_ID_LENGTH);
            out.writeBoolean(state.loop());
        } else if (selection != null) {
            out.writeUtf(selection, ModelStateApi.MAX_ID_LENGTH);
        }
    }

    public static ModelStateSnapshot decode(FriendlyByteBuf in) {
        UUID entity = in.readUUID();
        State state = in.readBoolean() ? new State(in.readUtf(ModelStateApi.MAX_ID_LENGTH),
                in.readUtf(ModelStateApi.MAX_ID_LENGTH), in.readBoolean()) : null;
        String selection = state == null && in.isReadable() ? in.readUtf(ModelStateApi.MAX_ID_LENGTH) : null;
        return new ModelStateSnapshot(entity, state, selection);
    }
}
