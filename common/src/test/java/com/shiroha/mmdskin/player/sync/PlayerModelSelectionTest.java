package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.api.ModelStateApi;
import com.shiroha.mmdskin.config.UIConstants;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlayerModelSelectionTest {
    private final UUID id = UUID.randomUUID();
    private final List<String> confirmed = new ArrayList<>();
    private ServerPlayer player;
    private ServerLevel level;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void setup() {
        var server = mock(MinecraftServer.class);
        var players = mock(PlayerList.class);
        level = mock(ServerLevel.class);
        player = mock(ServerPlayer.class);
        when(server.isSameThread()).thenReturn(true);
        when(server.getPlayerList()).thenReturn(players);
        when(players.getPlayer(id)).thenReturn(player);
        when(level.getServer()).thenReturn(server);
        when(level.getEntity(7)).thenReturn(player);
        when(player.getUUID()).thenReturn(id);
        when(player.level()).thenReturn(level);
        when(player.serverLevel()).thenReturn(level);
        when(player.getServer()).thenReturn(server);
        when(player.hasPermissions(2)).thenReturn(true);
        ModelStateApi.bindTransport((entity, state) -> {});
    }

    @AfterEach
    void cleanup() {
        ModelStateApi.bindTransport(null);
        ServerModelRegistry.clear();
    }

    private void legacy(String animation) {
        var root = new CompoundTag();
        root.put(ModelStateApi.NBT_KEY, ModelStateApi.encodeState(new ModelStateApi.State("old", animation, true)));
        ModelStateApi.readFromTag(player, root);
    }

    private void select(String name) {
        EntityModelBindingRequestService.apply(player, 7, id, name, name.isEmpty(), confirmed::add);
    }

    private void declare() {
        String hash = "a".repeat(64);
        var state = new PlayerPresentationState("personal", hash, hash, "wave", 0, false, "",
                null, null, "", "", hash);
        ServerModelRegistry.declare(player, PresentationPacket.declare(state), (viewer, packet) -> {});
    }

    @Test
    void legacyOrdinaryBindingSurvivesLoginUntilExplicitChoice() {
        legacy("");
        assertTrue(ServerModelRegistry.acceptLegacySelection(player, "personal"));
        declare();
        assertEquals("old", ModelStateApi.getState(player).modelId());
        EntityModelBindingRequestService.apply(player, 7, UUID.randomUUID(), "wrong", false, confirmed::add);
        select("../invalid");
        assertTrue(confirmed.isEmpty());
        assertTrue(ModelStateApi.isBound(player));
        select("new");
        assertNull(ModelStateApi.getState(player));
        assertTrue(ModelStateApi.assignModel(player, "again"));
        select("");
        assertEquals(List.of("new", UIConstants.DEFAULT_MODEL_NAME), confirmed);
        var tag = new CompoundTag();
        ModelStateApi.writeToTag(player, tag);
        assertFalse(tag.contains(ModelStateApi.NBT_KEY));
    }

    @Test
    void noPermissionCannotChangeAssignedModelOrPublishPersonalAssets() {
        legacy("");
        when(player.hasPermissions(2)).thenReturn(false);
        select("new");
        select("");
        assertFalse(ServerModelRegistry.acceptLegacySelection(player, "personal"));
        assertEquals("", ServerModelRegistry.modelName(id));
        declare();
        assertTrue(confirmed.isEmpty());
        assertEquals("old", ModelStateApi.getState(player).modelId());
        var presentation = ServerModelRegistry.state(id);
        assertEquals("", presentation.modelName());
        assertEquals("", presentation.contentHash());
        assertEquals("", presentation.relayHash());
        assertEquals("wave", presentation.activeCustomAnim());
    }

    @Test
    void forcedStateSurvivesAnimationChangesSaveAndClone() {
        legacy("scene");
        assertTrue(ModelStateApi.isForced(player));
        assertTrue(ModelStateApi.clearAnimation(player));
        select("");
        assertTrue(confirmed.isEmpty());
        assertTrue(ModelStateApi.setState(player, "story", "", true));
        assertFalse(ModelStateApi.assignModel(player, "ordinary"));
        var tag = new CompoundTag();
        ModelStateApi.writeToTag(player, tag);
        ModelStateApi.clearState(player);
        ModelStateApi.readFromTag(player, tag);
        select("new");
        assertTrue(confirmed.isEmpty());
        var clone = mock(ServerPlayer.class);
        when(clone.level()).thenReturn(level);
        ModelStateApi.copyPersistentState(player, clone);
        assertTrue(ModelStateApi.isForced(clone));
        ModelStateApi.clearState(player);
        select("new");
        assertEquals(List.of("new"), confirmed);
    }

    @Test
    void ordinaryAssignmentStaysOrdinaryWithAnimationAndRespawn() {
        var admin = mock(ServerPlayer.class);
        when(admin.hasPermissions(2)).thenReturn(true);
        when(admin.serverLevel()).thenReturn(level);
        EntityModelBindingRequestService.apply(admin, 7, id, "assigned", false, confirmed::add);
        assertTrue(confirmed.isEmpty());
        assertTrue(ModelStateApi.setAnimation(player, "wave", true));
        var tag = new CompoundTag();
        ModelStateApi.writeToTag(player, tag);
        ModelStateApi.readFromTag(player, tag);
        assertFalse(ModelStateApi.isForced(player));
        var clone = mock(ServerPlayer.class);
        when(clone.level()).thenReturn(level);
        ModelStateApi.copyPersistentState(player, clone);
        assertFalse(ModelStateApi.isForced(clone));
        assertEquals("assigned", ModelStateApi.getState(clone).modelId());
    }

    @Test
    void wireDistinguishesOrdinaryClearsFromSelectionConfirmations() {
        for (var snapshot : List.of(new ModelStateSnapshot(id, null), new ModelStateSnapshot(id, null, "new"),
                new ModelStateSnapshot(id, new ModelStateApi.State("bound", "", true)))) {
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                snapshot.encode(buf);
                assertEquals(snapshot, ModelStateSnapshot.decode(buf));
                assertFalse(buf.isReadable());
            } finally {
                buf.release();
            }
        }
    }
}
