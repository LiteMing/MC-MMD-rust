package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.api.BodyPreview.*;
import com.shiroha.mmdskin.api.MorphEdit;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.LivingEntity;
import org.junit.jupiter.api.*;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BodyPreviewClientTest {
    private static final Point ZERO = new Point(0, 0, 0);
    private static final Point X = new Point(1, 0, 0);
    private static final Point Y = new Point(0, 1, 0);
    private final UUID subject = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();
    private final UUID peer = UUID.randomUUID();
    private final List<Request> sent = new ArrayList<>();
    private final Bridge api = new Bridge();
    private MockedStatic<NativeFunc> bridge;
    private LivingEntity entity;
    private long revision;

    private static final class Bridge extends NativeFunc {
        final List<Integer> slots = new ArrayList<>();
        final List<Integer> clears = new ArrayList<>();
        int pinches, ends, touches, releases;
        float twist;

        @Override public int[] GetMorphInputDependencies(long model, int index) { return new int[0]; }
        @Override public int GetBoneCount(long model) { return 1; }
        @Override public String GetBoneName(long model, int index) { return "bone"; }
        @Override public boolean GetBoneTransformByIndex(long model, int bone, float[] values) {
            new org.joml.Matrix4f().translation(2, 0, 0).get(values);
            return true;
        }
        @Override public float BeginBodyPinch(long model, int bone, float cx, float cy, float cz, float nx, float ny,
                                             float nz, float ax, float ay, float az, float maxSpan, float minSpan) {
            assertEquals(2, cx);
            pinches++;
            return minSpan;
        }
        @Override public void UpdateBodyPinch(long model, float squeeze, float angle, float span) { twist = angle; }
        @Override public void EndBodyPinch(long model, boolean smooth) { ends++; }
        @Override public void SetBodyInteractionGrab(long model, int slot, int bone, float dx, float dy, float dz,
                                                    float hx, float hy, float hz, float x, float y, float z, float radius) {
            slots.add(slot);
        }
        @Override public void ClearBodyInteractionGrab(long model, int slot, boolean smooth) { clears.add(slot); }
        @Override public void SetModelTouch(long model, int bone, float[] point, float[] ray, float radius) {
            if (bone == -1) releases++;
            else touches++;
        }
    }

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach void setup() {
        bridge = mockStatic(NativeFunc.class);
        bridge.when(NativeFunc::GetInst).thenReturn(api);
        BodyPreviewClient.bind(sent::add);
        entity = mock(LivingEntity.class);
        when(entity.getUUID()).thenReturn(subject);
        when(entity.getId()).thenReturn(10);
    }

    @AfterEach void cleanup() {
        BodyPreviewClient.clear(null);
        BodyPreviewClient.bind(request -> false);
        bridge.close();
    }

    private Update packet(UUID actor, String key, Frame frame) {
        return new Update(++revision, actor, 1, subject, 10, "model", key, .6f, frame, false);
    }

    @Test void ordinaryDragIsRateLimitedRenewedAndClosedOnce() {
        var target = new MorphEditClient.Target(1, subject, "model", MorphEditClient.Mode.SERVER);
        var selected = new ModelEntityTarget(10, subject, "actor", "model", true, false, 1);
        var hit = new MorphEdit.Surface("part", "bone", ZERO, 1);
        BodyPreviewClient.morph(target, selected, hit, 0, "A", .6f, .7f);
        assertEquals(1, sent.size());
        assertTrue(sent.get(0).valid());
        BodyPreviewClient.morph(target, selected, hit, 0, "A", .6f, 0);
        BodyPreviewClient.tick();
        assertEquals(1, sent.size());
        BodyPreviewClient.tick();
        assertEquals(new Weight(0), sent.get(1).frame());
        assertNull(sent.get(1).start());
        for (int i = 0; i < 8; i++) BodyPreviewClient.tick();
        assertEquals(3, sent.size());
        BodyPreviewClient.end();
        BodyPreviewClient.end();
        assertNull(sent.get(3).frame());
        assertEquals(4, sent.size());
    }

    @Test void zeroPreviewDoesNotEraseCommittedValuesOrResurfaceAfterEnd() {
        var weights = Map.of("A", .6f, "B", .6f);
        var old = packet(actor, "A", new Weight(0));
        BodyPreviewClient.accept(old, -1000);
        BodyPreviewClient.accept(packet(peer, "B", new Weight(.8f)), -1000);
        assertEquals(Map.of("A", 0f, "B", .8f), BodyPreviewClient.render(entity, 1, "model", weights));
        assertTrue(BodyPreviewClient.render(entity, 1, "other", weights).isEmpty());
        BodyPreviewClient.accept(packet(actor, "A", null), 0);
        BodyPreviewClient.accept(old, 0);
        assertEquals(Map.of("B", .8f), BodyPreviewClient.render(entity, 1, "model", weights));
        assertTrue(BodyPreviewClient.render(entity, 1, "model", Map.of("B", .3f)).isEmpty());
        for (int i = 0; i < 21; i++) BodyPreviewClient.tick();
        assertTrue(BodyPreviewClient.render(entity, 1, "model", weights).isEmpty());
        assertEquals(.6f, weights.get("A"));
    }

    @Test void remoteGrabsHaveIndependentPositiveSlotsAndReleaseBeforeHandleDeletion() {
        var grab = new Grab("bone", X, Y, ZERO, 1);
        BodyPreviewClient.accept(packet(actor, "", grab), 0);
        BodyPreviewClient.accept(packet(peer, "", grab), 0);
        BodyPreviewClient.render(entity, 1, "model", Map.of());
        BodyPreviewClient.yieldPhysical(subject);
        assertTrue(api.clears.isEmpty());
        assertEquals(2, api.slots.size());
        assertNotEquals(api.slots.get(0), api.slots.get(1));
        assertTrue(api.slots.stream().allMatch(slot -> slot > 0));
        BodyPreviewClient.accept(packet(actor, "", null), 0);
        assertEquals(1, api.clears.size());
        BodyPreviewClient.detach(1);
        BodyPreviewClient.clear(subject);
        assertEquals(2, api.clears.size());
        assertTrue(api.clears.containsAll(api.slots));
    }

    @Test void pinchUsesCurrentBonePoseSignedTwistAndSmoothInterpolation() {
        var pinch = new Pinch("bone", ZERO, Y, X, .05f, .5f, .6f, -.7f);
        var reverse = new Pinch("bone", ZERO, Y, X, .05f, .5f, .6f, .7f);
        assertEquals(0, ((Pinch) BodyPreviewPlayback.interpolate(pinch, reverse, .5f)).twist());
        BodyPreviewClient.accept(packet(actor, "", pinch), 0);
        BodyPreviewClient.render(entity, 1, "model", Map.of());
        BodyPreviewClient.render(entity, 1, "model", Map.of());
        assertEquals(1, api.pinches);
        assertEquals(-.7f, api.twist);
        BodyPreviewClient.render(entity, 1, "other", Map.of());
        assertEquals(1, api.ends);
        BodyPreviewClient.clear(subject);
        assertEquals(1, api.ends);
    }

    @Test void movingToMissingStrokeBoneReleasesPreviousTouchOnce() {
        BodyPreviewClient.accept(packet(actor, "", new Stroke("bone", ZERO, X, Y, 1)), 0);
        BodyPreviewClient.render(entity, 1, "model", Map.of());
        BodyPreviewClient.accept(packet(actor, "", new Stroke("missing", ZERO, X, Y, 1)), 1);
        BodyPreviewClient.render(entity, 1, "model", Map.of());
        BodyPreviewClient.clear(subject);
        assertEquals(1, api.touches);
        assertEquals(1, api.releases);
    }

    @Test void strokeStopsWhenTrackingEndsAndIgnoresReplacedEntity() {
        BodyPreviewClient.accept(packet(actor, "", new Stroke("bone", ZERO, X, Y, 1)), 0);
        BodyPreviewClient.render(entity, 1, "model", Map.of());
        assertEquals(1, api.touches);
        when(entity.getId()).thenReturn(11);
        BodyPreviewClient.render(entity, 1, "model", Map.of());
        BodyPreviewClient.clear(subject);
        assertEquals(1, api.touches);
        assertEquals(1, api.releases);
    }
}
