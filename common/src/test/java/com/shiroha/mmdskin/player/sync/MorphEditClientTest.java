package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.api.BodyInteractionApi;
import com.shiroha.mmdskin.api.BodyMorphTransitionApi.Snapshot;
import com.shiroha.mmdskin.api.MorphEdit;
import com.shiroha.mmdskin.config.ModelConfigData;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.expression.ModelMorphCatalog;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.model.runtime.ModelSubjectKind;
import com.shiroha.mmdskin.player.sync.MorphEditClient.Mode;
import com.shiroha.mmdskin.render.pipeline.BodyMorphTransitionClient;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MorphEditClientTest {
    private final UUID id = UUID.randomUUID();
    private final ModelRequestKey key = new ModelRequestKey(ModelSubjectKind.PLAYER, id.toString(), "model", "");
    private final List<MorphEdit.Request> sent = new ArrayList<>();
    private final List<Map<String, Float>> receipts = new ArrayList<>();
    private final Map<String, ModelConfigData> disk = new HashMap<>();
    private Mode mode = Mode.LOCAL;
    private long revision;
    private MockedStatic<NativeFunc> bridge;
    private MockedStatic<ModelMorphCatalog> catalogs;
    private MockedStatic<ModelConfigManager> config;
    private record Write(long model, int index, float weight) {}

    private static final class FakeNative extends NativeFunc {
        final List<Write> writes = new ArrayList<>();

        @Override public int[] GetMorphInputDependencies(long model, int index) {
            return index == 0 ? new int[] {0, 1} : new int[] {1};
        }

        @Override public String GetMorphName(long model, int index) {
            return index == 0 ? "Hat" : "Ribbon";
        }

        @Override public void SetModelMorphDragPreview(long model, int index, float weight) {}

        @Override public void SetModelMorphOverride(long model, int index, float weight) {
            writes.add(new Write(model, index, weight));
        }
    }

    private final FakeNative api = new FakeNative();

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach void install() throws Exception {
        var catalog = mock(ModelMorphCatalog.class);
        when(catalog.entries()).thenReturn(List.of(new ModelMorphCatalog.MorphEntry(0, "Hat", "hat", List.of()),
                new ModelMorphCatalog.MorphEntry(1, "Ribbon", "ribbon", List.of())));
        bridge = mockStatic(NativeFunc.class);
        bridge.when(NativeFunc::GetInst).thenReturn(api);
        catalogs = mockStatic(ModelMorphCatalog.class);
        catalogs.when(() -> ModelMorphCatalog.getOrCreate(anyLong())).thenReturn(catalog);
        config = mockStatic(ModelConfigManager.class);
        config.when(ModelConfigManager::morphRevision).thenAnswer(invocation -> revision);
        config.when(() -> ModelConfigManager.getConfig(anyString())).thenAnswer(call ->
                disk.computeIfAbsent(call.getArgument(0), name -> new ModelConfigData()).copy());
        config.when(() -> ModelConfigManager.saveMorphWeights(anyString(), anyMap())).thenAnswer(call -> {
            var values = disk.get(call.<String>getArgument(0)).morphWeights;
            call.<Map<String, Float>>getArgument(1).forEach((name, value) -> {
                if (value == 0) values.remove(name); else values.put(name, value);
            });
            revision++;
            return null;
        });
        MorphEditClient.bind(() -> mode, sent::add);
    }

    @AfterEach void reset() {
        MorphEditClient.detach(77);
        MorphEditClient.detach(78);
        MorphEditClient.bind(() -> Mode.LOCAL, request -> false);
        BodyMorphTransitionClient.clear();
        bridge.close();
        catalogs.close();
        config.close();
    }

    private Snapshot state(Map<String, Float> weights) {
        return new Snapshot(id, "model", weights, List.of(), Snapshot.NO_SLEEP_UPDATE, false, -1);
    }

    @Test void offlineSurfaceAndPanelPersistIdenticallyAndOtherActorsDoNotInherit() {
        MorphEditClient.attach(77, key);
        var local = MorphEditClient.target(77);
        assertTrue(BodyInteractionApi.isClientOnly());
        MorphEditClient.submit(local, Map.of("Hat", 0f), Map.of("Hat", .6f),
                new MorphEdit.Surface("Hat", "", null, -1), receipts::add);
        assertEquals(Map.of("Hat", .6f), MorphEditClient.weights(local));
        assertEquals(1, java.util.Collections.frequency(api.writes, new Write(77, 0, .6f)));
        MorphEditClient.detach(77);
        MorphEditClient.attach(77, key);
        assertFalse(MorphEditClient.current(local));
        local = MorphEditClient.target(77);
        assertEquals(Map.of("Hat", .6f), MorphEditClient.weights(local));
        MorphEditClient.attach(78, new ModelRequestKey(ModelSubjectKind.PLAYER, UUID.randomUUID().toString(), "model", ""));
        assertTrue(MorphEditClient.weights(MorphEditClient.target(78)).isEmpty());
        MorphEditClient.submit(local, Map.of("Hat", .6f), Map.of("Hat", 0f), null, receipts::add);
        assertEquals(List.of(Map.of("Hat", .6f), Map.of()), receipts);
        assertEquals(1, java.util.Collections.frequency(api.writes, new Write(77, 0, 0f)));
        assertTrue(sent.isEmpty());
    }

    @Test void localPlayerKeepsTheExistingModelConfigAndSiblingHandlesFollowIt() {
        disk.computeIfAbsent("model", unused -> new ModelConfigData()).morphWeights.put("Hat", .31f);
        MorphEditClient.attach(77, key, id);
        MorphEditClient.attach(78, key, id);
        var target = MorphEditClient.target(77);
        var sibling = MorphEditClient.target(78);
        assertEquals("model", target.model());
        assertEquals(Map.of("Hat", .31f), MorphEditClient.weights(target));
        MorphEditClient.submit(target, Map.of("Hat", .31f), Map.of("Hat", .67f), null, receipts::add);
        assertEquals(Map.of("Hat", .67f), MorphEditClient.weights(sibling));
        assertEquals(1, java.util.Collections.frequency(api.writes, new Write(78, 0, .67f)));
        assertEquals(1, disk.size());
        assertTrue(sent.isEmpty());
    }

    @Test void unavailableTransportUnlocksThePanelWithoutWritingLocally() {
        mode = Mode.SERVER;
        MorphEditClient.bind(() -> mode, request -> false);
        MorphEditClient.attach(77, key);
        var target = MorphEditClient.target(77);
        MorphEditClient.submit(target, Map.of("Hat", 0f), Map.of("Hat", .2f), null, receipts::add);
        assertFalse(MorphEditClient.busy(target));
        assertTrue(receipts.isEmpty());
        assertTrue(disk.isEmpty());
    }

    @Test void handshakeDropsLocalOverridesAndServerIsSoleWriterEvenWhenTheSnapshotIsEmpty() {
        MorphEditClient.attach(77, key);
        var old = MorphEditClient.target(77);
        MorphEditClient.submit(old, Map.of("Hat", 0f), Map.of("Hat", .65f), null, receipts::add);
        mode = Mode.SERVER;
        assertFalse(BodyInteractionApi.isClientOnly());
        var remote = MorphEditClient.target(77);
        assertFalse(MorphEditClient.current(old));
        assertEquals(1, java.util.Collections.frequency(api.writes, new Write(77, 0, 0f)));
        assertTrue(MorphEditClient.weights(remote).isEmpty());
        var server = state(Map.of("Hat", .23f, "Ribbon", .4f));
        BodyMorphTransitionClient.receive(server);
        assertEquals(server.weights(), MorphEditClient.weights(remote));
        MorphEditClient.submit(remote, Map.of("Hat", .23f), Map.of("Hat", .8f), null, receipts::add);
        assertTrue(MorphEditClient.busy(remote));
        assertEquals(List.of(new MorphEdit.Change("Hat", .23f, .8f, List.of("Ribbon"))), sent.get(0).changes());
        assertEquals(server.weights(), MorphEditClient.weights(remote));
        MorphEditClient.receive(new MorphEdit.Reply(sent.get(0).id(), true, state(Map.of("Hat", 1f))));
        assertFalse(MorphEditClient.busy(remote));
        assertEquals(Map.of("Hat", 1f), receipts.get(1));
        assertFalse(api.writes.contains(new Write(77, 0, .8f)));
        BodyMorphTransitionClient.receive(state(Map.of()));
        assertTrue(MorphEditClient.weights(remote).isEmpty());
        assertEquals(1, revision);
        mode = Mode.LOCAL;
        assertEquals(Map.of("Hat", .65f), MorphEditClient.weights(MorphEditClient.target(77)));
    }

    @Test void rejectedExpiredAndUnloadedEditsCannotCommitOrFallBackToDisk() {
        mode = Mode.SERVER;
        MorphEditClient.attach(77, key);
        var subject = MorphEditClient.target(77);
        Runnable send = () -> MorphEditClient.submit(subject, Map.of("Hat", 0f), Map.of("Hat", .5f), null, receipts::add);
        send.run();
        send.run();
        assertEquals(1, sent.size());
        MorphEditClient.receive(new MorphEdit.Reply(sent.get(0).id(), false, state(Map.of("Hat", .25f))));
        assertEquals(.25f, MorphEditClient.weights(subject).get("Hat"));
        send.run();
        assertEquals(1, sent.size());
        BodyMorphTransitionClient.receive(state(Map.of()));
        send.run();
        MorphEditClient.tick(Long.MAX_VALUE);
        assertFalse(MorphEditClient.busy(subject));
        MorphEditClient.receive(new MorphEdit.Reply(sent.get(1).id(), true, state(Map.of("Hat", .5f))));
        assertTrue(MorphEditClient.weights(subject).isEmpty());
        send.run();
        BodyMorphTransitionClient.clear(id);
        MorphEditClient.receive(new MorphEdit.Reply(sent.get(2).id(), true, state(Map.of("Hat", .5f))));
        assertFalse(MorphEditClient.current(subject));
        assertNull(BodyMorphTransitionClient.get(id, "model"));
        assertTrue(receipts.isEmpty());
        assertTrue(disk.isEmpty());
    }

    @Test void legacyServerNeverCreatesAParallelLocalOverride() {
        mode = Mode.READ_ONLY;
        MorphEditClient.attach(77, key);
        var target = MorphEditClient.target(77);
        MorphEditClient.submit(target, Map.of("Hat", 0f), Map.of("Hat", .8f), null, receipts::add);
        assertTrue(sent.isEmpty());
        assertTrue(disk.isEmpty());
        assertFalse(BodyInteractionApi.isClientOnly());
    }
}
