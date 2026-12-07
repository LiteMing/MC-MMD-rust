package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.render.pipeline.BodyMorphTransitionClient;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BodyMorphTransitionApiTest {
    private static final String MODEL = "test model";
    private static final String DAMAGE = "战损·1 破损";
    private static final String HEAVY = "战损·2 重损";
    private static final String SLEEVE = "隐藏·左袖";
    private final UUID id = UUID.randomUUID();
    private final List<BodyMorphTransitionApi.Snapshot> sent = new ArrayList<>();
    private LivingEntity entity;
    private MinecraftServer server;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void bindTransport() {
        server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        entity = entity(id);
        BodyMorphTransitionApi.bindTransport((target, snapshot) -> {
            assertSame(entity, target);
            sent.add(snapshot);
        });
    }

    @AfterEach
    void clearState() {
        BodyMorphTransitionApi.clear();
        BodyMorphTransitionApi.bindTransport((target, snapshot) -> {});
        BodyMorphTransitionClient.clear();
    }

    private LivingEntity entity(UUID uuid) {
        var level = mock(ServerLevel.class);
        when(level.getServer()).thenReturn(server);
        var target = mock(LivingEntity.class);
        when(target.level()).thenReturn(level);
        when(target.getUUID()).thenReturn(uuid);
        return target;
    }

    @Test
    void persistsAndBroadcastsAtomicBatchesAndExplicitZeroForNewTrackers() {
        assertTrue(BodyMorphTransitionApi.setMorphWeight(entity, MODEL, DAMAGE, 0.75f));
        assertTrue(BodyMorphTransitionApi.setMorphWeight(entity, MODEL, SLEEVE, 1));
        var before = BodyMorphTransitionApi.getMorphWeights(entity, MODEL);
        assertTrue(BodyMorphTransitionApi.setMorphWeights(entity, MODEL, Map.of(DAMAGE, 0f, HEAVY, 1f)));
        var expected = Map.of(DAMAGE, 0f, HEAVY, 1f, SLEEVE, 1f);
        assertEquals(3, sent.size());
        assertEquals(expected, sent.get(2).weights());
        assertEquals(0.75f, before.get(DAMAGE));
        assertThrows(UnsupportedOperationException.class, () -> before.put(HEAVY, 1f));

        var tag = new CompoundTag();
        BodyMorphTransitionApi.writeToTag(entity, tag);
        var restored = entity(id);
        BodyMorphTransitionApi.readFromTag(restored, tag);
        assertEquals(expected, BodyMorphTransitionApi.getMorphWeights(restored, MODEL));
        var tracking = BodyMorphTransitionApi.snapshots(restored);
        assertEquals(List.of(sent.get(2)), tracking);

        var wire = new FriendlyByteBuf(Unpooled.buffer());
        try {
            tracking.get(0).write(wire);
            BodyMorphTransitionClient.receive(BodyMorphTransitionApi.Snapshot.read(wire));
            assertEquals(expected, BodyMorphTransitionClient.get(id, MODEL).weights());
        } finally {
            wire.release();
        }
    }

    @Test
    void clearSendsReplacementSnapshotAndRemovesTheEmptyNbtEntry() {
        assertTrue(BodyMorphTransitionApi.setMorphWeights(entity, MODEL, Map.of(DAMAGE, 1f, SLEEVE, 1f)));
        BodyMorphTransitionClient.receive(sent.get(0));
        assertTrue(BodyMorphTransitionApi.clearMorphWeight(entity, MODEL, DAMAGE));
        BodyMorphTransitionClient.receive(sent.get(1));
        assertEquals(Map.of(SLEEVE, 1f), BodyMorphTransitionClient.get(id, MODEL).weights());
        assertTrue(BodyMorphTransitionApi.clearMorphWeight(entity, MODEL, SLEEVE));
        assertEquals(Map.of(), sent.get(2).weights());
        BodyMorphTransitionClient.receive(sent.get(2));
        assertNull(BodyMorphTransitionClient.get(id, MODEL));
        assertTrue(BodyMorphTransitionApi.snapshots(entity).isEmpty());
        var tag = new CompoundTag();
        BodyMorphTransitionApi.writeToTag(entity, tag);
        assertTrue(tag.isEmpty());
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void rejectsEntireInvalidBatchAndAcceptsRhinoNumericValues() {
        assertTrue(BodyMorphTransitionApi.setMorphWeight(entity, MODEL, SLEEVE, 1));
        var invalid = new LinkedHashMap<String, Float>();
        invalid.put(DAMAGE, 1f);
        invalid.put(HEAVY, Float.NaN);
        assertFalse(BodyMorphTransitionApi.setMorphWeights(entity, MODEL, invalid));
        assertFalse(BodyMorphTransitionApi.setMorphWeight(entity, "../invalid", DAMAGE, 1));
        assertFalse(BodyMorphTransitionApi.setMorphWeight(entity, MODEL, " ", 1));
        assertFalse(BodyMorphTransitionApi.setMorphWeight(entity, MODEL, DAMAGE, Float.POSITIVE_INFINITY));
        assertEquals(1, sent.size());
        assertEquals(Map.of(SLEEVE, 1f), BodyMorphTransitionApi.getMorphWeights(entity, MODEL));

        Map script = Map.of(DAMAGE, 0.625d, HEAVY, 2, SLEEVE, -1);
        assertTrue(BodyMorphTransitionApi.setMorphWeights(entity, MODEL, script));
        assertEquals(Map.of(DAMAGE, 0.625f, HEAVY, 1f, SLEEVE, 0f), sent.get(1).weights());
        when(server.isSameThread()).thenReturn(false);
        assertFalse(BodyMorphTransitionApi.setMorphWeight(entity, MODEL, DAMAGE, 0));
        assertFalse(BodyMorphTransitionApi.clearMorphWeight(entity, MODEL, DAMAGE));
        assertTrue(BodyMorphTransitionApi.getMorphWeights(entity, MODEL).isEmpty());
        assertEquals(2, sent.size());
    }
}
