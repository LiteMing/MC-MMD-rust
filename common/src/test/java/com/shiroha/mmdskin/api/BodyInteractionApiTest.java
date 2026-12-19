package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.api.BodyInteractionApi.PullFeedback;
import com.shiroha.mmdskin.api.BodyInteractionApi.Sample;
import io.netty.buffer.Unpooled;
import java.util.UUID;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BodyInteractionApiTest {
    private final UUID npc = UUID.randomUUID();
    private final UUID player = UUID.randomUUID();
    private final Point hat = new Point(1, 18, -1.5f);

    private Sample pull(String phase, Point from, Point to) {
        return new Sample(npc, "pull", phase, "Yuyuko", "Hat", "Head", "", 0, 0, from, to);
    }

    @Test void strokePublishesTheRestPointSeparatelyFromTheMovingPoint() {
        Point rest = new Point(1, 16, -0.5f);
        var sample = new Sample(npc,"stroke","update","model","skin","shoulder","",0,0,hat,hat,rest,9);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            sample.write(buffer);
            var copy = Sample.read(buffer);
            assertEquals(sample,copy);
            var data = BodyInteractionApi.event(player,copy,"update");
            assertEquals(rest.y(),data.get("restY"));
            assertEquals(9,data.get("materialIndex"));
            assertEquals(hat.y(),data.get("toY"));
        } finally {
            buffer.release();
        }
    }

    @Test void finalSampleRetainsContactIdentityAndSerializesTheObservedEndpoint() {
        var begin = pull("begin", hat, hat);
        var end = pull("end", hat, new Point(2, 17.75f, -1));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            end.write(buffer);
            assertEquals(end, Sample.read(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
        assertTrue(end.valid());
        assertTrue(BodyInteractionApi.sameContact(begin, end));
        assertFalse(BodyInteractionApi.sameContact(begin, pull("end", end.to(), hat)));
        var event = BodyInteractionApi.event(player, end, "end");
        assertEquals(player.toString(), event.get("player"));
        assertEquals(18f, event.get("fromY"));
        assertEquals(17.75f, event.get("toY"));
        assertThrows(UnsupportedOperationException.class, () -> event.put("bone", "Other"));
    }

    @Test void pullFeedbackRoundTripsWithItsOwnContactAttempt() {
        var begin = new Sample(npc, "pull", "begin", "Yuyuko", "Hat", "Head", "",
                0, 0, hat, hat, null, -1, new Point(0, 0, 0), 29);
        var update = new Sample(npc, "pull", "update", "Yuyuko", "Hat", "Head", "",
                0, 0, hat, hat, null, -1, new Point(0, 1.5f, 0), 29);
        var next = new Sample(npc, "pull", "begin", "Yuyuko", "Hat", "Head", "",
                0, 0, hat, hat, null, -1, new Point(0, 0, 0), 30);
        assertTrue(BodyInteractionApi.sameContact(begin, update));
        assertFalse(BodyInteractionApi.sameContact(begin, next));
        var progress = new PullFeedback(begin.attempt(), "Hidden", 0.75f);
        var clear = PullFeedback.clear(begin.attempt());
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            update.write(buffer);
            progress.write(buffer);
            clear.write(buffer);
            assertEquals(update, Sample.read(buffer));
            assertEquals(progress, PullFeedback.read(buffer));
            assertEquals(clear, PullFeedback.read(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
    }

    @Test void crossingActorsEndsTheOldGestureBeforeStartingTheNextEvenInOneServerTick() {
        var events = new java.util.ArrayList<java.util.Map<String, Object>>();
        BodyInteractionApi.register("test:actor-switch", events::add);
        try {
            var self = new Sample(player, "stroke", "begin", "same-pmx", "cloth", "arm", "", 0, 0, hat, hat);
            var other = new Sample(npc, "stroke", "begin", "same-pmx", "cloth", "arm", "", 0, 0, hat, hat);
            var releaseSelf = new Sample(player, "stroke", "end", "same-pmx", "cloth", "arm", "", 0, 0, hat, hat);
            BodyInteractionApi.receiveReachable(player, null, player, self, 50);
            BodyInteractionApi.receiveReachable(player, null, player, releaseSelf, 50);
            BodyInteractionApi.receiveReachable(player, null, npc, other, 50);
            BodyInteractionApi.receiveReachable(player, null, npc, other, 50);
            BodyInteractionApi.receiveReachable(player, null, player, releaseSelf, 51);
            assertEquals(java.util.List.of("begin", "end", "begin"),
                    events.stream().map(e -> e.get("phase")).toList());
            assertEquals(java.util.List.of(player.toString(), player.toString(), npc.toString()),
                    events.stream().map(e -> e.get("target")).toList());
            assertTrue(events.stream().allMatch(e -> e.get("target").equals(e.get("npc"))));
            assertEquals(events.get(0).get("gestureId"), events.get(1).get("gestureId"));
            assertNotEquals(events.get(1).get("gestureId"), events.get(2).get("gestureId"));
            assertEquals(1, BodyInteractionApi.contacts(npc.toString()).size());
            assertTrue(BodyInteractionApi.contacts(player.toString()).isEmpty());
        } finally {
            BodyInteractionApi.unregister("test:actor-switch");
            BodyInteractionApi.clear();
        }
    }

    @Test void deniedServerContactNeverBeginsAndRevocationEndsAnAcceptedContactOnce() {
        String id = "test:server-contact";
        var events = new java.util.ArrayList<java.util.Map<String, Object>>();
        var authorized = new java.util.HashSet<UUID>();
        var checked = new java.util.ArrayList<UUID>();
        BodyInteractionApi.register(id, events::add);
        BodyInteractionApi.registerServerContactGuard(id, (actor, target) -> {
            assertEquals(player, actor);
            checked.add(target);
            return authorized.contains(target);
        });
        try {
            var first = pull("begin", hat, hat);
            var second = new Sample(player, first.gesture(), "begin", first.model(), first.material(),
                    first.bone(), first.morph(), 0, 0, hat, hat);
            BodyInteractionApi.receiveReachable(player, null, npc, first, 10);
            assertTrue(events.isEmpty());
            authorized.add(npc);
            BodyInteractionApi.receiveReachable(player, null, npc, first, 11);
            BodyInteractionApi.receiveReachable(player, null, player, second, 11);
            assertEquals(java.util.List.of(npc, npc, player), checked);
            assertEquals(1, events.size());
            authorized.remove(npc);
            BodyInteractionApi.maintain(player, 12, true);
            BodyInteractionApi.receiveReachable(player, null, npc, pull("update", hat, hat), 13);
            BodyInteractionApi.receiveReachable(player, null, npc, pull("end", hat, hat), 13);
            BodyInteractionApi.maintain(player, 13, true);
            assertEquals(java.util.List.of("begin", "end"), events.stream().map(e -> e.get("phase")).toList());
            assertEquals(events.get(0).get("gestureId"), events.get(1).get("gestureId"));
            assertTrue(BodyInteractionApi.contacts(npc.toString()).isEmpty());
        } finally {
            BodyInteractionApi.unregister(id);
            BodyInteractionApi.unregisterServerContactGuard(id);
            BodyInteractionApi.clear();
        }
    }

    @Test void manipulationGuardOverridesOnlyItsOwnersContactGuardAndRechecksOnTick() {
        String id = "test:manipulation";
        var phases = new java.util.ArrayList<String>();
        BodyInteractionApi.register(id, event -> phases.add(event.get("gesture") + ":" + event.get("phase")));
        BodyInteractionApi.registerServerContactGuard(id, (actor, target) -> false);
        BodyInteractionApi.registerServerManipulationGuard(id, (actor, target) -> npc.equals(target));
        try {
            var stroke = new Sample(npc, "stroke", "begin", "Yuyuko", "Hat", "Head", "", 0, 0, hat, hat);
            BodyInteractionApi.receiveReachable(player, null, npc, stroke, 1);
            assertFalse(BodyInteractionApi.allowsServerItemUse(player, npc));
            assertFalse(BodyInteractionApi.allowsServerHeldPose(player, npc));
            BodyInteractionApi.receiveReachable(player, null, npc, pull("begin", hat, hat), 2);
            BodyInteractionApi.maintain(player, 3, true);
            BodyInteractionApi.registerServerContactGuard("test:other", (actor, target) -> false);
            BodyInteractionApi.maintain(player, 4, true);
            BodyInteractionApi.unregisterServerContactGuard("test:other");
            var adjust = new Sample(npc, "adjust", "begin", "Yuyuko", "Hat", "Head", "Bow", 0, 1, null, null);
            BodyInteractionApi.receiveReachable(player, null, npc, adjust, 5);
            BodyInteractionApi.unregisterServerManipulationGuard(id);
            BodyInteractionApi.maintain(player, 6, true);
            assertEquals(java.util.List.of("pull:begin", "pull:update", "pull:end", "adjust:begin", "adjust:end"), phases);
        } finally {
            BodyInteractionApi.unregisterServerManipulationGuard(id);
            BodyInteractionApi.unregisterServerContactGuard(id);
            BodyInteractionApi.unregisterServerContactGuard("test:other");
            BodyInteractionApi.unregister(id);
            BodyInteractionApi.clear();
        }
    }

    @Test void clientGuardsCanDenyWhileAwaitingApprovalAndMustCheckTheNewTarget() {
        String id = "test:client-contact";
        var authorized = new java.util.HashSet<UUID>();
        var checked = new java.util.ArrayList<UUID>();
        BodyInteractionApi.registerClientContactGuard(id, target -> {
            checked.add(target);
            return authorized.contains(target);
        });
        try {
            assertFalse(BodyInteractionApi.allowsClientContact(npc));
            authorized.add(npc);
            assertTrue(BodyInteractionApi.allowsClientContact(npc));
            assertFalse(BodyInteractionApi.allowsClientContact(player));
            authorized.remove(npc);
            assertFalse(BodyInteractionApi.allowsClientContact(npc));
            assertEquals(java.util.List.of(npc, npc, player, npc), checked);
        } finally {
            BodyInteractionApi.unregisterClientContactGuard(id);
        }
        assertTrue(BodyInteractionApi.allowsClientContact(npc));
    }

    @Test void physicalIneligibilityEndsTheContactBeforeAClientReleaseArrives() {
        String id = "test:physical-ineligibility";
        var events = new java.util.ArrayList<java.util.Map<String, Object>>();
        BodyInteractionApi.register(id, events::add);
        try {
            var begin = pull("begin", hat, hat);
            BodyInteractionApi.receiveReachable(player, null, npc, begin, 10);
            BodyInteractionApi.maintain(player, 11, false);
            BodyInteractionApi.receiveReachable(player, null, npc, pull("end", hat, hat), 12);
            BodyInteractionApi.maintain(player, 12, true);
            assertEquals(java.util.List.of("begin", "end"), events.stream().map(e -> e.get("phase")).toList());
            assertEquals(events.get(0).get("gestureId"), events.get(1).get("gestureId"));
        } finally {
            BodyInteractionApi.unregister(id);
            BodyInteractionApi.clear();
        }
    }

    @Test void interruptOnlyEndsTheMatchingPlayersTargetOnce() {
        var events = new java.util.ArrayList<java.util.Map<String,Object>>();
        String listener = "test:interrupt";
        UUID other = UUID.randomUUID();
        BodyInteractionApi.register(listener, events::add);
        try {
            var sample = pull("begin", hat, hat);
            BodyInteractionApi.receiveReachable(player, null, npc, sample, 10);
            BodyInteractionApi.receiveReachable(other, null, npc, sample, 10);
            BodyInteractionApi.interrupt(player, other);
            assertEquals(2, BodyInteractionApi.contacts(npc.toString()).size());
            BodyInteractionApi.interrupt(player, npc);
            BodyInteractionApi.interrupt(player, npc);
            assertEquals(java.util.List.of("begin", "begin", "end"), events.stream().map(e -> e.get("phase")).toList());
            assertEquals(other.toString(), BodyInteractionApi.contacts(npc.toString()).get(0).get("player"));
        } finally {
            BodyInteractionApi.unregister(listener);
            BodyInteractionApi.clear();
        }
    }

    @Test void contactDecisionsAreBoundToTheAttemptAndActualTarget() {
        var request = new BodyContactWatch.Request(321L, npc);
        var granted = new BodyContactWatch.Decision(321L, npc, true);
        var denied = new BodyContactWatch.Decision(321L, npc, false);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            request.write(buffer);
            denied.write(buffer);
            assertEquals(request, BodyContactWatch.Request.read(buffer));
            assertEquals(denied, BodyContactWatch.Decision.read(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
        assertTrue(request.matches(granted));
        assertTrue(request.matches(denied));
        assertFalse(request.matches(new BodyContactWatch.Decision(320L, npc, true)));
        assertFalse(request.matches(new BodyContactWatch.Decision(321L, player, true)));
        assertFalse(new BodyContactWatch.Request(321L, null).matches(granted));
    }

    @Test void pinchSamplesValidateRoundTripAndPublishSqueezeAndTwistFacts() {
        String id = "test:pinch-facts";
        var events = new java.util.ArrayList<java.util.Map<String, Object>>();
        BodyInteractionApi.register(id, events::add);
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            Point origin = new Point(0.5f, 14.5f, 1.0f);
            Point rest = new Point(0.5f, 14.5f, 1.0f);
            Sample begin = new Sample(npc, "pinch", "begin", "reimu", "顔", "頭", "", 0.0f, 0.1f, origin, origin, rest, 2, null, 0, java.util.List.of());
            Sample update = new Sample(npc, "pinch", "update", "reimu", "顔", "頭", "", 0.5f, 0.9f, origin, origin, rest, 2, null, 0, java.util.List.of());
            Sample end = new Sample(npc, "pinch", "end", "reimu", "顔", "頭", "", 0.5f, 0.9f, origin, origin, rest, 2, null, 0, java.util.List.of());
            assertTrue(begin.valid());
            assertTrue(update.valid());
            assertTrue(BodyInteractionApi.sameContact(begin, update));

            update.write(buf);
            Sample decoded = Sample.read(buf);
            assertEquals("pinch", decoded.gesture());
            assertEquals(0.5f, decoded.fromWeight(), 1e-6f);
            assertEquals(0.9f, decoded.weight(), 1e-6f);
            assertTrue(decoded.valid());

            BodyInteractionApi.receiveReachable(player, null, npc, begin, 10);
            BodyInteractionApi.receiveReachable(player, null, npc, decoded, 11);
            BodyInteractionApi.maintain(player, 11, true);
            BodyInteractionApi.receiveReachable(player, null, npc, end, 12);

            assertEquals(java.util.List.of("begin", "update", "end"), events.stream().map(e -> e.get("phase")).toList());
            assertEquals("pinch", events.get(1).get("gesture"));
            assertEquals(0.5f, (Float) events.get(1).get("fromWeight"), 1e-6f);
            assertEquals(0.9f, (Float) events.get(1).get("weight"), 1e-6f);
            assertEquals(events.get(0).get("gestureId"), events.get(2).get("gestureId"));
        } finally {
            buf.release();
            BodyInteractionApi.unregister(id);
            BodyInteractionApi.clear();
        }
    }

    @Test void absentOrStationaryPositionDoesNotAcquireAnEndpoint() {
        var absent = pull("end", null, null);
        assertTrue(absent.valid());
        assertFalse(BodyInteractionApi.event(player, absent, "end").containsKey("toY"));
        assertEquals(hat, pull("end", hat, hat).to());
        assertFalse(pull("end", null, hat).valid());
        assertFalse(pull("update", hat, new Point(Float.NaN, 0, 0)).valid());
    }

    @Test void sameTickActorChangesCanBurstAndThenRefillAtOneStartPerTick() {
        var window = new BodyInteractionApi.BeginWindow();
        for (int i = 0; i < 4; i++) assertTrue(window.take(12));
        assertFalse(window.take(12));
        assertTrue(window.take(13));
        assertFalse(window.take(13));
        for (int i = 0; i < 4; i++) assertTrue(window.take(100));
        assertFalse(window.take(100));
    }

    @Test void aStrokeCanCrossSurfacesInOneGestureAndSnapshotsDoNotConsumeTransitions() {
        var begin = new Sample(npc, "stroke", "begin", "Sanae", "Sode", "Sleeve", "", 0, 0, hat, hat);
        var hair = new Sample(npc, "stroke", "update", "Sanae", "Hair", "Bangs", "", 0, 0, hat, new Point(2, 19, 0));
        assertTrue(BodyInteractionApi.sameContact(begin, hair));
        var active = new BodyInteractionApi.Active(null, npc, begin, 10);
        var first = active.next(player, "begin", true);
        active.measure(hair, 11);
        assertEquals(true, active.describe(player, "update", false).get("partChanged"));
        var moved = active.next(player, "update", true);
        assertEquals(first.get("gestureId"), moved.get("gestureId"));
        assertEquals("Sleeve", moved.get("previousBone"));
        assertEquals("Hair", moved.get("material"));
        assertEquals(true, moved.get("partChanged"));
        var held = active.next(player, "update", false);
        assertEquals(false, held.get("fresh"));
        assertEquals(false, held.get("partChanged"));
        assertEquals(11, held.get("sampleTick"));
        assertEquals(first.get("gestureId"), active.next(player, "end", false).get("gestureId"));
        assertNotEquals(active.gestureId, new BodyInteractionApi.Active(null, npc, begin, 13).gestureId);
    }

    @Test void pullsAndMorphAdjustmentsStayOnTheirOriginalPart() {
        var pull = pull("begin", hat, hat);
        var other = new Sample(npc, "pull", "update", "Yuyuko", "Hair", "Bangs", "", 0, 0, hat, hat);
        assertFalse(BodyInteractionApi.sameContact(pull, other));
        var morph = new Sample(npc, "adjust", "begin", "M", "Hat", "", "Tilt", 0, 0, null, null);
        var changed = new Sample(npc, "adjust", "update", "M", "Hat", "", "Scale", 0, 1, null, null);
        assertFalse(BodyInteractionApi.sameContact(morph, changed));
    }

    @Test void aMorphCarriesItsOwnMeasuredWeightAndCanNeverContinueAPull() {
        var adjust = new Sample(npc, "adjust", "update", "Yuyuko", "Hat", "Head", "Tilt", .2f, .8f, null, null);
        assertTrue(adjust.valid());
        assertFalse(BodyInteractionApi.sameContact(pull("begin", hat, hat), adjust));
        assertEquals(.2f, BodyInteractionApi.event(player, adjust, "update").get("fromWeight"));
        assertEquals(.8f, BodyInteractionApi.event(player, adjust, "update").get("weight"));
        assertFalse(new Sample(npc, "adjust", "end", "M", "Hat", "", "", 0, 1, null, null).valid());
    }
}
