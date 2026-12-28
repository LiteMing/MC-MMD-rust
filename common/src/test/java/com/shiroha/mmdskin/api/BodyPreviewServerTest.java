package com.shiroha.mmdskin.api;

import com.google.gson.JsonParser;
import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.api.BodyPreview.*;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BodyPreviewServerTest {
    private static final String MODEL = "model";
    private static final Point ORIGIN = new Point(0, 0, 0);
    private static final Point X = new Point(1, 0, 0);
    private static final Point Y = new Point(0, 1, 0);
    private static final MorphEdit.Surface HIT = new MorphEdit.Surface("cloth", "arm", ORIGIN, 0);
    private static final Grab GRAB = new Grab("arm", X, Y, ORIGIN, 1);
    private static final Pinch PINCH = new Pinch("arm", ORIGIN, Y, X, .05f, .6f, .5f, -.7f);
    private static final Stroke STROKE = new Stroke("arm", ORIGIN, ORIGIN, X, 1);
    private final List<Update> seen = new ArrayList<>();
    private final List<Update> conflicts = new ArrayList<>();
    private final List<Update> owner = new ArrayList<>();
    private final List<String> order = new ArrayList<>();
    private ServerPlayer actor, peer, target, viewer;
    private ServerLevel level;
    private PlayerList players;
    private MinecraftServer server;
    private UUID subject;
    private int tick;

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach void setup() {
        server = mock(MinecraftServer.class);
        level = mock(ServerLevel.class);
        players = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(players);
        when(server.isSameThread()).thenReturn(true);
        when(server.getTickCount()).thenAnswer(ignored -> tick);
        when(level.getServer()).thenReturn(server);
        target = player();
        subject = target.getUUID();
        when(target.getId()).thenReturn(42);
        when(level.getEntity(42)).thenReturn(target);
        when(level.getEntity(subject)).thenReturn(target);
        ModelStateApi.bindTransport((entity, state) -> {});
        assertTrue(ModelStateApi.assignModel(target, MODEL));
        viewer = player();
        actor = player();
        peer = player();
        watch(actor);
        watch(peer);
        watch(target);
        BodyPreviewServer.bind(entity -> List.of(viewer, actor, target), (recipient, update) -> {
            if (recipient == peer && update.conflict()) conflicts.add(update);
            if (recipient == viewer) {
                seen.add(update);
                order.add(update.frame() == null ? "end" : "preview");
            }
            if (recipient == target) owner.add(update);
        });
        BodyMorphTransitionApi.bindTransport((entity, state) -> order.add("snapshot"));
    }

    private ServerPlayer player() {
        var p = mock(ServerPlayer.class);
        UUID id = UUID.randomUUID();
        when(p.getUUID()).thenReturn(id);
        when(players.getPlayer(id)).thenReturn(p);
        when(p.serverLevel()).thenReturn(level);
        when(p.level()).thenReturn(level);
        when(p.isAlive()).thenReturn(true);
        when(p.getBoundingBox()).thenReturn(new AABB(0, 0, 0, 1, 1, 1));
        when(p.getEyePosition()).thenReturn(Vec3.ZERO);
        if (target != null) when(p.hasLineOfSight(target)).thenReturn(true);
        return p;
    }

    private void watch(ServerPlayer player) {
        var decisions = new ArrayList<BodyContactWatch.Decision>();
        BodyInteractionApi.watch(player, new BodyContactWatch.Request(1, subject), decisions::add);
        assertEquals(List.of(new BodyContactWatch.Decision(1, subject, true)), decisions);
    }

    @AfterEach void reset() {
        BodyInteractionApi.unregisterServerContactGuard("test");
        BodyInteractionApi.unregisterServerManipulationGuard("test");
        BodyInteractionApi.clear();
        ModelStateApi.bindTransport(null);
        BodyMorphTransitionApi.bindTransport((entity, state) -> {});
        BodyPreviewServer.bind(entity -> List.of(), (player, update) -> {});
    }

    private Request morph(long id, String name) {
        var key = new MorphEdit.Change(name, 0, .6f, List.of("child"));
        return new Request(id, 0, new Start(subject, 42, MODEL, key, HIT), new Weight(.6f));
    }

    private Request physical(long id, Frame frame) {
        return new Request(id, 0, new Start(subject, 42, MODEL, null, null), frame);
    }

    private void contact(ServerPlayer player, String gesture, String phase) {
        BodyInteractionApi.receive(player, new BodyInteractionApi.Sample(subject, gesture, phase, MODEL, "cloth",
                "arm", "", 0, 0, ORIGIN, ORIGIN, ORIGIN, 0, null, gesture.equals("pull") ? 1 : 0));
    }

    private void advance(int now) {
        tick = now;
        BodyPreviewServer.tick(server);
    }

    @Test void previewIsTransientAndCommitsBeforeObserverCleanup() {
        var start = morph(1, "Smile");
        BodyPreviewServer.receive(actor, start);
        assertEquals(1, seen.size());
        assertEquals(seen, owner);
        assertTrue(BodyInteractionApi.contacts(subject.toString()).isEmpty());
        var data = new CompoundTag();
        BodyMorphTransitionApi.writeToTag(target, data);
        assertTrue(data.isEmpty());
        var edit = new MorphEdit.Request(2, subject, MODEL, List.of(start.start().key()), HIT);
        assertFalse(MorphEdit.receive(peer, edit).accepted());
        assertTrue(MorphEdit.receive(actor, edit).accepted());
        assertEquals(List.of("preview", "snapshot", "end"), order);
        assertEquals(Map.of("Smile", .6f), BodyMorphTransitionApi.getMorphWeights(target, MODEL));
        BodyPreviewServer.receive(actor, new Request(1, 1, null, new Weight(.9f)));
        advance(2);
        assertEquals(2, seen.size());
    }

    @Test void multipleOperatorsShareDifferentKeysAndOnlyLatestUpdateIsRelayed() {
        BodyPreviewServer.receive(actor, morph(1, "A"));
        BodyPreviewServer.receive(peer, morph(1, "A"));
        assertEquals(1, conflicts.size());
        assertEquals(1, seen.size());
        BodyPreviewServer.receive(peer, morph(2, "B"));
        assertEquals(2, seen.size());
        BodyPreviewServer.receive(actor, new Request(1, 2, null, new Weight(0)));
        BodyPreviewServer.receive(actor, new Request(1, 1, null, new Weight(.9f)));
        advance(1);
        assertEquals(2, seen.size());
        advance(2);
        assertEquals(new Weight(0), seen.get(2).frame());
        BodyPreviewServer.receive(peer, new Request(2, 1, null, null));
        assertEquals("B", seen.get(3).key());
        BodyPreviewServer.tracking(viewer, target, false);
        assertNull(seen.get(4).frame());
        BodyPreviewServer.tracking(viewer, target, true);
        assertEquals(new Weight(0), seen.get(5).frame());
        advance(21);
        assertNull(seen.get(6).frame());
        BodyPreviewServer.receive(actor, morph(1, "A"));
        assertEquals(7, seen.size());
    }

    @Test void scriptWritesImmediatelyEndOnlyTheAffectedPreview() {
        BodyPreviewServer.receive(actor, morph(1, "A"));
        BodyPreviewServer.receive(peer, morph(1, "B"));
        BodyMorphTransitionApi.setMorphWeights(target, MODEL, Map.of("A", .5f));
        assertEquals(List.of("preview", "preview", "snapshot", "end"), order);
        assertEquals("A", seen.get(2).key());
        BodyPreviewServer.tracking(viewer, target, true);
        assertEquals("B", seen.get(3).key());
    }

    @Test void targetSelectingSelfReceivesOnlyOneCopy() {
        BodyPreviewServer.receive(target, morph(1, "self"));
        assertEquals(1, owner.size());
        assertEquals(owner, seen);
        BodyInteractionApi.interrupt(subject, subject);
        assertEquals(2, owner.size());
        assertNull(owner.get(1).frame());
    }

    @Test void reachModelIdentityAndLiveGuardAreAuthoritative() {
        var start = morph(1, "A");
        when(actor.hasLineOfSight(target)).thenReturn(false);
        BodyPreviewServer.receive(actor, start);
        when(actor.hasLineOfSight(target)).thenReturn(true);
        BodyInteractionApi.registerServerManipulationGuard("test", (a, b) -> false);
        BodyPreviewServer.receive(actor, morph(2, "A"));
        BodyInteractionApi.unregisterServerManipulationGuard("test");
        BodyPreviewServer.receive(actor, new Request(3, 0, new Start(subject, 42, "wrong", start.start().key(), HIT), start.frame()));
        assertTrue(seen.isEmpty());
        BodyPreviewServer.receive(actor, morph(4, "A"));
        assertEquals(1, seen.size());
        BodyManipulationApi.setAltAllowed("test", actor, target, MODEL, "child", false);
        advance(1);
        assertNull(seen.get(1).frame());
        BodyPreviewServer.receive(actor, morph(5, "A"));
        assertEquals(2, seen.size());
        BodyManipulationApi.setAltAllowed("test", actor, target, MODEL, "child", true);
        advance(2);
        BodyPreviewServer.receive(actor, morph(6, "A"));
        var replacement = player();
        when(replacement.getUUID()).thenReturn(subject);
        when(level.getEntity(42)).thenReturn(replacement);
        advance(3);
        assertNull(seen.get(3).frame());
    }

    @Test void interruptInsideGuardCannotOpenOrRepublishAPreview() {
        BodyInteractionApi.registerServerManipulationGuard("test", (player, npc) -> {
            BodyInteractionApi.interrupt(player, npc);
            return true;
        });
        BodyPreviewServer.receive(actor, morph(1, "A"));
        assertTrue(seen.isEmpty());
    }

    @Test void interruptDuringPendingUpdateSendsOnlyTheEnd() {
        BodyPreviewServer.receive(actor, morph(1, "A"));
        BodyPreviewServer.receive(actor, new Request(1, 1, null, new Weight(.8f)));
        BodyInteractionApi.registerServerManipulationGuard("test", (player, npc) -> {
            BodyInteractionApi.interrupt(player, npc);
            return true;
        });
        advance(2);
        assertEquals(List.of("preview", "end"), order);
        assertEquals(seen, owner);
    }

    @Test void replacementPlayerMustOpenItsOwnWatchAndOldPlayerCannotCommit() {
        var replacement = player();
        UUID id = actor.getUUID();
        when(replacement.getUUID()).thenReturn(id);
        when(players.getPlayer(id)).thenReturn(replacement);
        var start = morph(1, "A");
        var edit = new MorphEdit.Request(1, subject, MODEL, List.of(start.start().key()), HIT);
        assertFalse(MorphEdit.receive(actor, edit).accepted());
        BodyPreviewServer.receive(replacement, start);
        assertTrue(seen.isEmpty());
        watch(replacement);
        BodyInteractionApi.watch(actor, new BodyContactWatch.Request(1, null), ignored -> {});
        BodyPreviewServer.receive(replacement, morph(2, "A"));
        assertEquals(1, seen.size());
        assertTrue(MorphEdit.receive(replacement, edit).accepted());
    }

    @Test void interruptedPhysicalReleaseCannotPublishAnotherContactEnd() {
        var phases = new ArrayList<String>();
        BodyInteractionApi.register("test:interrupt", event -> phases.add(event.get("phase").toString()));
        try {
            contact(actor, "pull", "begin");
            BodyPreviewServer.receive(actor, physical(1, GRAB));
            BodyInteractionApi.registerServerManipulationGuard("test", (player, npc) -> {
                BodyInteractionApi.interrupt(player, npc);
                return true;
            });
            contact(actor, "pull", "release");
            assertEquals(List.of("begin", "end"), phases);
            assertEquals(List.of("preview", "end"), order);
        } finally {
            BodyInteractionApi.unregister("test:interrupt");
        }
    }

    @Test void trackingReplayIgnoresDisconnectedActorBeforeNextTick() {
        BodyPreviewServer.receive(actor, morph(1, "A"));
        when(players.getPlayer(actor.getUUID())).thenReturn(null);
        BodyPreviewServer.tracking(viewer, target, true);
        assertEquals(1, seen.size());
        advance(1);
        assertEquals(List.of("preview", "end"), order);
    }

    @Test void reservedKeysAndDependenciesCannotPreviewProfileTransitions() {
        var profiles = new BodyMorphProfiles();
        profiles.apply(Map.of(new ResourceLocation("test:hat"), JsonParser.parseString("""
                {"models":["model"],"parts":{"hat":{"material":"cloth"}},"transitions":[
                  {"id":"test:fold","gesture":"alt","part":"hat","input_morph":"Fold","threshold":0.65,
                   "set_morph":{"name":"Hidden"}}]}
                """)), null, null);
        try {
            BodyPreviewServer.receive(actor, morph(1, "Fold"));
            BodyPreviewServer.receive(actor, morph(2, "Hidden"));
            var group = new MorphEdit.Change("group", 0, .6f, List.of("Hidden"));
            BodyPreviewServer.receive(actor, new Request(3, 0, new Start(subject, 42, MODEL, group, HIT), new Weight(.6f)));
            assertTrue(seen.isEmpty());
        } finally {
            profiles.apply(Map.of(), null, null);
        }
    }

    @Test void physicalEffectsRequireMatchingLiveContactAndEndOnReleaseOrRevocation() {
        BodyPreviewServer.receive(actor, physical(1, GRAB));
        contact(actor, "pull", "begin");
        BodyPreviewServer.receive(actor, physical(2, PINCH));
        assertTrue(seen.isEmpty());
        BodyPreviewServer.receive(actor, physical(3, GRAB));
        assertEquals(GRAB, seen.get(0).frame());
        contact(actor, "pull", "end");
        assertNull(seen.get(1).frame());
        contact(actor, "pinch", "begin");
        BodyPreviewServer.receive(actor, physical(4, PINCH));
        contact(peer, "pinch", "begin");
        BodyPreviewServer.receive(peer, physical(1, PINCH));
        assertEquals(3, seen.size());
        assertEquals(PINCH, seen.get(2).frame());
        BodyInteractionApi.registerServerContactGuard("test", (a, b) -> false);
        advance(1);
        assertNull(seen.get(3).frame());
        BodyInteractionApi.unregisterServerContactGuard("test");
        contact(actor, "pinch", "end");
        contact(actor, "stroke", "begin");
        BodyPreviewServer.receive(actor, physical(5, STROKE));
        assertEquals(STROKE, seen.get(4).frame());
        ModelStateApi.assignModel(target, "other");
        advance(2);
        assertNull(seen.get(5).frame());
    }

    @Test void strokePreviewFollowsOnlyTheCurrentContactBone() {
        contact(actor, "stroke", "begin");
        var mismatch = new Stroke("other", ORIGIN, ORIGIN, X, 1);
        BodyPreviewServer.receive(actor, physical(1, mismatch));
        assertTrue(seen.isEmpty());
        BodyPreviewServer.receive(actor, physical(2, STROKE));
        BodyPreviewServer.receive(actor, new Request(2, 1, null, mismatch));
        advance(2);
        assertEquals(1, seen.size());
        assertEquals(STROKE, seen.get(0).frame());
    }

    @Test void codecsRetainSignedTwistAndRejectInvalidGeometry() {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (var packet : List.of(physical(1, GRAB), physical(2, PINCH), physical(3, STROKE), morph(4, "A"),
                    new Request(4, 1, null, new Weight(0)), new Request(4, 2, null, null))) {
                assertTrue(packet.valid());
                packet.write(buf);
                assertEquals(packet, Request.read(buf));
                var update = new Update(1, actor.getUUID(), 1, subject, 42, MODEL, "", 0, packet.frame(), false);
                update.write(buf);
                assertEquals(update, Update.read(buf));
                assertFalse(buf.isReadable());
            }
        } finally {
            buf.release();
        }
        assertFalse(new Weight(Float.NaN).valid());
        assertFalse(new Grab("arm", new Point(50, 0, 0), X, Y, 1).valid());
        assertFalse(new Pinch("arm", ORIGIN, X, X, .1f, .8f, 1, 0).valid());
        assertFalse(new Stroke("arm", X, Y, ORIGIN, 1).valid());
    }
}
