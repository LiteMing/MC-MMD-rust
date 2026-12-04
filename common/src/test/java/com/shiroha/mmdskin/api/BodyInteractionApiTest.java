package com.shiroha.mmdskin.api;

import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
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

    @Test void absentOrStationaryPositionDoesNotAcquireAnEndpoint() {
        var absent = pull("end", null, null);
        assertTrue(absent.valid());
        assertFalse(BodyInteractionApi.event(player, absent, "end").containsKey("toY"));
        assertEquals(hat, pull("end", hat, hat).to());
        assertFalse(pull("end", null, hat).valid());
        assertFalse(pull("update", hat, new Point(Float.NaN, 0, 0)).valid());
    }

    @Test void aStrokeCanCrossSurfacesInOneGestureAndSnapshotsDoNotConsumeTransitions() {
        var begin = new Sample(npc, "stroke", "begin", "Sanae", "Sode", "Sleeve", "", 0, 0, hat, hat);
        var hair = new Sample(npc, "stroke", "update", "Sanae", "Hair", "Bangs", "", 0, 0, hat, new Point(2, 19, 0));
        assertTrue(BodyInteractionApi.sameContact(begin, hair));
        var active = new BodyInteractionApi.Active(null, begin, 10);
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
        assertNotEquals(active.gestureId, new BodyInteractionApi.Active(null, begin, 13).gestureId);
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
