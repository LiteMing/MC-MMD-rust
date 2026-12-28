package com.shiroha.mmdskin.api;

import com.google.gson.JsonParser;
import com.shiroha.mmdskin.api.BodyInteractionApi.GestureDecision;
import com.shiroha.mmdskin.api.BodyInteractionApi.GestureStatus;
import com.shiroha.mmdskin.api.BodyInteractionApi.Point;
import com.shiroha.mmdskin.api.BodyInteractionApi.Sample;
import com.shiroha.mmdskin.player.sync.ServerModelRegistry;
import com.shiroha.mmdskin.render.pipeline.BodyMorphTransitionClient;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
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
        when(server.getPlayerList()).thenReturn(mock(PlayerList.class));
        entity = entity(id);
        BodyMorphTransitionApi.bindTransport((target, snapshot) -> {
            assertSame(entity, target);
            sent.add(snapshot);
        });
    }

    @AfterEach
    void clearState() {
        BodyInteractionApi.clear();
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

    private ServerPlayer editor() {
        var player = mock(ServerPlayer.class);
        var level = (ServerLevel) entity.level();
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.isAlive()).thenReturn(true);
        when(player.level()).thenReturn(level);
        when(player.serverLevel()).thenReturn(level);
        when(player.getEyePosition()).thenReturn(Vec3.ZERO);
        when(player.hasLineOfSight(entity)).thenReturn(true);
        when(entity.getBoundingBox()).thenReturn(new AABB(0, 0, 0, 1, 1, 1));
        when(entity.isAlive()).thenReturn(true);
        when(level.getEntity(id)).thenReturn(entity);
        when(server.getPlayerList().getPlayer(player.getUUID())).thenReturn(player);
        assertTrue(ModelStateApi.applyTypeRuleState(entity, new ModelStateApi.State(MODEL, "", true), "test"));
        return player;
    }

    private MorphEdit.Request edit(long number, boolean surface, MorphEdit.Change... changes) {
        return new MorphEdit.Request(number, id, MODEL, List.of(changes), surface
                ? new MorphEdit.Surface("Hat", "Head", new Point(0, 1, 0), 7) : null);
    }

    @Test
    void manualPanelAndWorldEditsShareOneSnapshotAndClearWithoutFreezingAnimations() {
        var player = editor();
        var contacts = new ArrayList<Map<String, Object>>();
        BodyInteractionApi.register("test:edits", contacts::add);
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var world = edit(1, true, new MorphEdit.Change("Smile", 0, .65f, List.of("Corner")));
            world.write(buffer);
            var received = MorphEdit.Request.read(buffer);
            assertEquals(world, received);
            var first = MorphEdit.receive(player, received);
            first.write(buffer);
            assertEquals(first, MorphEdit.Reply.read(buffer));
            assertEquals(0, buffer.readableBytes());
            assertTrue(first.accepted());
            assertEquals(Map.of("Smile", .65f), first.state().weights());
            assertEquals(List.of("begin", "end"), contacts.stream().map(it -> it.get("phase")).toList());
            assertEquals(contacts.get(0).get("gestureId"), contacts.get(1).get("gestureId"));
            assertEquals("Hat", contacts.get(0).get("material"));
            var slider = edit(2, false, new MorphEdit.Change("Smile", .65f, .21f, List.of("Corner")));
            assertTrue(MorphEdit.receive(player, slider).accepted());
            assertEquals(2, contacts.size());
            assertEquals(Map.of("Smile", .21f), sent.get(1).weights());
            var stale = MorphEdit.receive(player, world);
            assertFalse(stale.accepted());
            assertEquals(.21f, stale.state().weights().get("Smile"));
            var clear = edit(3, false, new MorphEdit.Change("Smile", .21f, 0, List.of()));
            assertTrue(MorphEdit.receive(player, clear).accepted());
            assertEquals(3, sent.size());
            assertTrue(sent.get(2).weights().isEmpty());
            assertTrue(BodyMorphTransitionApi.snapshots(entity).isEmpty());
            sent.forEach(BodyMorphTransitionClient::receive);
            assertNull(BodyMorphTransitionClient.get(id, MODEL));
        } finally {
            buffer.release();
            BodyInteractionApi.unregister("test:edits");
            ModelStateApi.clearTypeRuleState(entity);
        }
    }

    private ServerPlayer self(ServerLevel level, UUID key) {
        var player = mock(ServerPlayer.class);
        when(player.getUUID()).thenReturn(key);
        when(player.isAlive()).thenReturn(true);
        when(player.level()).thenReturn(level);
        when(player.serverLevel()).thenReturn(level);
        when(player.getEyePosition()).thenReturn(Vec3.ZERO);
        when(player.getBoundingBox()).thenReturn(new AABB(0, 0, 0, 1, 2, 1));
        when(level.getEntity(key)).thenReturn(player);
        when(server.getPlayerList().getPlayer(key)).thenReturn(player);
        return player;
    }

    @Test
    void selfEditsSurvivePlayerReplacementAndReloadButNeverLeakToAnotherOwner() {
        var level = (ServerLevel) entity.level();
        var owner = self(level, id);
        var peer = self(level, UUID.randomUUID());
        ServerModelRegistry.updateModel(id, MODEL);
        ServerModelRegistry.updateModel(peer.getUUID(), MODEL);
        try {
            entity = owner;
            var write = edit(10, false, new MorphEdit.Change("Bow", 0, .48f, List.of()));
            assertTrue(MorphEdit.receive(owner, write).accepted());
            assertTrue(BodyMorphTransitionApi.snapshots(peer).isEmpty());
            assertEquals(Map.of("Bow", .48f), BodyMorphTransitionApi.snapshots(owner).get(0).weights());
            var data = new CompoundTag();
            BodyMorphTransitionApi.writeToTag(owner, data);
            var loaded = self(level, id);
            BodyMorphTransitionApi.readFromTag(loaded, data);
            var respawned = self(level, id);
            BodyMorphTransitionApi.copyPersistentState(loaded, respawned);
            entity = respawned;
            assertEquals(Map.of("Bow", .48f), BodyMorphTransitionApi.getMorphWeights(respawned, MODEL));
            assertFalse(MorphEdit.receive(respawned, write).accepted());
            var reset = edit(11, true, new MorphEdit.Change("Bow", .48f, 0, List.of()));
            assertTrue(MorphEdit.receive(respawned, reset).accepted());
            BodyMorphTransitionApi.writeToTag(respawned, data);
            assertTrue(data.isEmpty());
            assertEquals(2, sent.size());
            assertTrue(sent.get(1).weights().isEmpty());
            assertTrue(BodyMorphTransitionApi.snapshots(peer).isEmpty());
        } finally {
            ServerModelRegistry.onPlayerLeave(id);
            ServerModelRegistry.onPlayerLeave(peer.getUUID());
        }
    }

    @Test
    void batchesAreAtomicAndRespectGuardsGroupPermissionsAndLiveBinding() {
        var player = editor();
        var one = new MorphEdit.Change("A", 0, .8f, List.of());
        var two = new MorphEdit.Change("Group", 0, 1, List.of("B"));
        var batch = edit(2, false, one, two);
        try {
            BodyManipulationApi.setAltAllowed("test:story", player, entity, MODEL, "B", false);
            assertFalse(MorphEdit.receive(player, batch).accepted());
            assertFalse(MorphEdit.receive(player, edit(3, true, two)).accepted());
            BodyManipulationApi.setAltAllowed("test:story", player, entity, MODEL, "B", true);
            BodyInteractionApi.registerServerManipulationGuard("test:guard", (actor, subject) -> false);
            assertFalse(MorphEdit.receive(player, batch).accepted());
            BodyInteractionApi.unregisterServerManipulationGuard("test:guard");
            assertFalse(MorphEdit.receive(player, new MorphEdit.Request(3, id, "other model", List.of(one), null)).accepted());
            when(player.getEyePosition()).thenReturn(new Vec3(20, 0, 0));
            assertFalse(MorphEdit.receive(player, batch).accepted());
            when(player.getEyePosition()).thenReturn(Vec3.ZERO);
            assertTrue(sent.isEmpty());
            assertTrue(MorphEdit.receive(player, batch).accepted());
            assertEquals(1, sent.size());
            assertEquals(Map.of("A", .8f, "Group", 1f), sent.get(0).weights());
        } finally {
            BodyInteractionApi.unregisterServerManipulationGuard("test:guard");
            ModelStateApi.clearTypeRuleState(entity);
        }
    }

    @Test
    void neitherEditorCanBypassProfileTransitionsOrForgeAGroupReset() {
        var player = editor();
        var profiles = new BodyMorphProfiles();
        profiles.apply(Map.of(new ResourceLocation("test:hat"), JsonParser.parseString("""
                {"models":["test model"],"parts":{"hat":{"material":"Hat"}},"transitions":[
                  {"id":"test:fold","gesture":"alt","part":"hat","input_morph":"Fold","threshold":0.65,
                   "set_morph":{"name":"Fold"}},
                  {"id":"test:remove","gesture":"ctrl","part":"hat","direction":[0,1,0],"threshold":1,
                   "set_morph":{"name":"Hidden"}}]}
                """)), null, null);
        try {
            var fold = new MorphEdit.Change("Fold", 0, .7f, List.of());
            var force = new MorphEdit.Change("Hidden", 0, 1, List.of());
            assertFalse(MorphEdit.receive(player, edit(1, false, force)).accepted());
            assertFalse(MorphEdit.receive(player, edit(2, false, fold)).accepted());
            assertFalse(MorphEdit.receive(player, edit(3, true, new MorphEdit.Change("Fold", 0, .4f, List.of()))).accepted());
            var committed = MorphEdit.receive(player, edit(4, true, fold));
            assertTrue(committed.accepted());
            assertEquals(Map.of("Fold", 1f), committed.state().weights());
            when(server.getTickCount()).thenReturn(5);
            assertFalse(MorphEdit.receive(player, edit(5, false, new MorphEdit.Change("All", 0, 1, List.of("Hidden")))).accepted());
            assertFalse(MorphEdit.receive(player, edit(6, false, new MorphEdit.Change("Fold", 1, 0, List.of()),
                    new MorphEdit.Change("Smile", 0, .2f, List.of()))).accepted());
            assertEquals(1, sent.size());
        } finally {
            profiles.apply(Map.of(), null, null);
            ModelStateApi.clearTypeRuleState(entity);
        }
    }

    @Test
    void malformedManualRequestsAreRejectedBeforeMutation() {
        var good = new MorphEdit.Change("A", 0, 1f, List.of());
        assertFalse(edit(0, true, good).valid());
        assertFalse(edit(1, false).valid());
        assertFalse(edit(1, false, good, good).valid());
        assertFalse(edit(1, false, new MorphEdit.Change("A", Float.NaN, 1, List.of())).valid());
        assertFalse(edit(1, false, new MorphEdit.Change("A", 0, Float.POSITIVE_INFINITY, List.of())).valid());
        assertFalse(edit(1, false, new MorphEdit.Change("A", 0, 1.01f, List.of())).valid());
        assertFalse(edit(1, false, new MorphEdit.Change(" ", 0, 1, List.of())).valid());
        assertFalse(edit(1, false, new MorphEdit.Change("A", 0, 1, List.of("x".repeat(129)))).valid());
        assertFalse(edit(1, true, good, new MorphEdit.Change("B", 0, 1, List.of())).valid());
        assertFalse(new MorphEdit.Request(1, id, MODEL, List.of(good),
                new MorphEdit.Surface("m".repeat(129), "", null, -1)).valid());
    }

    @Test
    void largeResetUsesUtf8ByteBudgetAndIsNeverAppliedPartially() {
        var changes = new ArrayList<MorphEdit.Change>();
        for (int i = 0; i < 600; i++) changes.add(new MorphEdit.Change("表情グループ" + i, 1, 0, List.of("眉" + i)));
        var reset = new MorphEdit.Request(11, id, MODEL, changes, null);
        assertTrue(reset.valid() && reset.fitsPacket());
        var wire = new FriendlyByteBuf(Unpooled.buffer());
        try {
            reset.write(wire);
            assertTrue(wire.readableBytes() < 32767);
            assertEquals(reset, MorphEdit.Request.read(wire));
        } finally {
            wire.release();
        }
        for (int i = 0; i < 100; i++) changes.add(new MorphEdit.Change("髪".repeat(115) + i, 1, 0, List.of()));
        var tooLarge = new MorphEdit.Request(12, id, MODEL, changes, null);
        assertTrue(tooLarge.valid());
        assertFalse(tooLarge.fitsPacket());
        assertFalse(MorphEdit.receive(editor(), tooLarge).accepted());
        assertTrue(sent.isEmpty());
        ModelStateApi.clearTypeRuleState(entity);
    }

    @Test
    void itemUsePolicyReplacesOnlyItsOwnContactPolicy() {
        UUID player = UUID.randomUUID();
        BodyInteractionApi.registerServerContactGuard("test:touch", (actor, target) -> false);
        BodyInteractionApi.registerServerItemUseGuard("test:touch", (actor, target) -> id.equals(target));
        BodyInteractionApi.registerServerContactGuard("test:other", (actor, target) -> player.equals(actor));
        try {
            assertFalse(BodyInteractionApi.allowsServerContact(player, id));
            assertTrue(BodyInteractionApi.allowsServerItemUse(player, id));
            assertFalse(BodyInteractionApi.allowsServerItemUse(UUID.randomUUID(), id));
            assertFalse(BodyInteractionApi.allowsServerItemUse(player, UUID.randomUUID()));
            BodyInteractionApi.unregisterServerItemUseGuard("test:touch");
            assertFalse(BodyInteractionApi.allowsServerItemUse(player, id));
        } finally {
            BodyInteractionApi.unregisterServerContactGuard("test:touch");
            BodyInteractionApi.unregisterServerContactGuard("test:other");
            BodyInteractionApi.unregisterServerItemUseGuard("test:touch");
        }
    }

    @Test
    void proneItemUseReachesTheSurfaceAndAllowsOnlyEndpointCollisionTolerance() {
        var level = (ServerLevel) entity.level();
        var player = mock(ServerPlayer.class);
        var eye = new Vec3(0, 0, -1);
        var garment = new Vec3(1.3, 0, 0);
        var endpoints = new ArrayList<Vec3>();
        when(player.level()).thenReturn(level);
        when(player.serverLevel()).thenReturn(level);
        when(player.isAlive()).thenReturn(true);
        when(player.getEyePosition()).thenReturn(eye);
        when(entity.isAlive()).thenReturn(true);
        when(entity.getBoundingBox()).thenReturn(new AABB(-.1, 0, -.1, .1, .2, .1));
        when(level.clip(any(ClipContext.class))).thenAnswer(call -> {
            Vec3 end = call.<ClipContext>getArgument(0).getTo();
            endpoints.add(end);
            return BlockHitResult.miss(end, Direction.UP, BlockPos.ZERO);
        });
        assertFalse(BodyMorphTransitionApi.canReachItemSurface(player, entity, garment, false));
        assertTrue(BodyMorphTransitionApi.canReachItemSurface(player, entity, garment, true));
        assertEquals(.05, garment.distanceTo(endpoints.get(0)), 1e-9);
        assertEquals(eye.distanceTo(garment) - .05, eye.distanceTo(endpoints.get(0)), 1e-9);
        assertFalse(BodyMorphTransitionApi.canReachItemSurface(player, entity, new Vec3(1.7, 0, 0), true));
        when(player.getEyePosition()).thenReturn(new Vec3(0, 0, -4));
        assertFalse(BodyMorphTransitionApi.canReachItemSurface(player, entity, garment, true));
        when(player.getEyePosition()).thenReturn(eye);
        when(level.clip(any(ClipContext.class))).thenReturn(new BlockHitResult(Vec3.ZERO, Direction.NORTH, BlockPos.ZERO, false));
        assertFalse(BodyMorphTransitionApi.canReachItemSurface(player, entity, garment, true));
    }

    @Test
    void sleeveAuthorizationScopesPreviewAndRemovalAndCancelsRevokedAttempts() {
        final String model = "博麗霊夢 ver3.00 · 触摸与战损";
        final String loose = "衣装·左袖放宽", hide = "隐藏·左袖";
        final String profile = "rest:reimu_clothes", removal = "rest:reimu_remove_left_sleeve";
        final String owner = "test:story";
        var profiles = new BodyMorphProfiles();
        profiles.apply(Map.of(new ResourceLocation(profile), JsonParser.parseString("""
                {"models":["博麗霊夢 ver3.00 · 触摸与战损"],
                 "parts":{"left_sleeve":{"material":"袖２?|左袖·.*"},"right_sleeve":{"material":"右袖"}},
                 "transitions":[
                    {"id":"rest:reimu_loosen_left_sleeve","gesture":"alt","part":"left_sleeve",
                     "input_morph":"衣装·左袖放宽","threshold":0.65,"set_morph":{"name":"衣装·左袖放宽"}},
                    {"id":"rest:reimu_remove_left_sleeve","gesture":"ctrl","part":"left_sleeve",
                     "direction":[0,-1,0],"threshold":2,"requires_morphs":{"衣装·左袖放宽":1},
                     "set_morph":{"name":"隐藏·左袖"}},
                    {"id":"rest:reimu_remove_right_sleeve","gesture":"ctrl","part":"right_sleeve",
                     "direction":[0,-1,0],"threshold":2,"set_morph":{"name":"隐藏·右袖"}}]}
                """)), null, null);
        assertTrue(ModelStateApi.applyTypeRuleState(entity, new ModelStateApi.State(model, "", true), "test"));
        var actor = mock(net.minecraft.server.level.ServerPlayer.class);
        UUID actorId = UUID.randomUUID(), other = UUID.randomUUID();
        var level = (ServerLevel) entity.level();
        when(actor.getUUID()).thenReturn(actorId);
        when(actor.level()).thenReturn(level);
        when(actor.serverLevel()).thenReturn(level);
        var decisions = new ArrayList<GestureDecision>();
        var feedback = new ArrayList<BodyInteractionApi.PullFeedback>();
        var rewards = new ArrayList<Map<String, Object>>();
        BodyMorphTransitionApi.register("test:rewards", event -> {
            if (removal.equals(event.get("ruleId"))) rewards.add(event);
        });
        var origin = new Point(4, 12, 0);
        var pull = new Point(0,-3,0);
        var alt = new Sample(id,"adjust","begin",model,"袖","左腕",loose,0,0,null,null,null,-1,null,1);
        java.util.function.BiFunction<Long, String, Sample> ctrl = (attempt, phase) ->
                new Sample(id,"pull",phase,model,"袖","左腕","",0,0,origin,origin,origin,7,
                        "begin".equals(phase) ? null : pull,attempt);
        try {
            assertTrue(BodyManipulationApi.setAltAllowed(owner, actor, entity, model, loose, false));
            assertEquals(java.util.Set.of(loose), BodyManipulationApi.deniedAlt(actorId, id, model));
            assertTrue(BodyManipulationApi.deniedAlt(other, id, model).isEmpty());
            assertTrue(BodyManipulationApi.deniedAlt(actorId, UUID.randomUUID(), model).isEmpty());
            assertTrue(BodyManipulationApi.deniedAlt(actorId, id, "another model").isEmpty());
            BodyInteractionApi.receiveReachable(actorId, entity, id, alt, 10, feedback::add, decisions::add);
            assertEquals(new GestureDecision(1, GestureStatus.CANCELLED), decisions.get(0));
            assertTrue(BodyInteractionApi.contacts(id.toString()).isEmpty());

            assertTrue(BodyManipulationApi.setAltAllowed(owner, actor, entity, model, loose, true));
            var group = new Sample(id,"adjust","begin",model,"袖","左腕","Group",0,0,null,null,
                    null,-1,null,2,List.of("Group",loose));
            BodyInteractionApi.receiveReachable(actorId, entity, id, group, 11, feedback::add, decisions::add);
            assertEquals(new GestureDecision(2, GestureStatus.ADMITTED), decisions.get(1));
            assertTrue(BodyManipulationApi.setAltAllowed(owner, actor, entity, model, loose, false));
            assertEquals(new GestureDecision(2, GestureStatus.CANCELLED), decisions.get(2));
            assertTrue(BodyInteractionApi.contacts(id.toString()).isEmpty());
            assertTrue(BodyMorphTransitionApi.getMorphWeights(entity, model).isEmpty());
            assertEquals(loose, BodyMorphTransitionApi.pullRules(actorId, entity, model, 11).get(0).missingMorph());
            assertTrue(BodyMorphTransitionApi.setMorphWeight(entity, model, loose, 1));

            assertTrue(BodyManipulationApi.setPullAllowed(owner, actor, entity, model, profile, "left_sleeve", false));
            assertEquals(1, BodyManipulationApi.deniedPull(actorId,id,model).size());
            assertEquals(List.of("rest:reimu_remove_right_sleeve"), BodyMorphTransitionApi.pullRules(actorId, entity, model, 12)
                    .stream().map(candidate -> candidate.rule().id().toString()).toList());
            assertEquals(2, BodyMorphTransitionApi.pullRules(other, entity, model, 12).size());
            BodyInteractionApi.receiveReachable(actorId, entity, id, ctrl.apply(3L,"begin"), 12, feedback::add, decisions::add);
            assertEquals(new GestureDecision(3, GestureStatus.CANCELLED), decisions.get(3));

            assertTrue(BodyManipulationApi.setPullAllowed(owner, actor, entity, model, profile, "left_sleeve", true));
            assertTrue(BodyManipulationApi.setRemovalAllowed(owner, actor, entity, model, removal, false));
            BodyInteractionApi.receiveReachable(actorId, entity, id, ctrl.apply(4L,"begin"), 13, feedback::add, decisions::add);
            assertEquals(new GestureDecision(4, GestureStatus.ADMITTED), decisions.get(4));
            BodyInteractionApi.receiveReachable(actorId, entity, id, ctrl.apply(4L,"update"), 14, feedback::add, decisions::add);
            BodyInteractionApi.maintain(actorId, 14, true);
            assertTrue(feedback.isEmpty());
            BodyInteractionApi.receiveReachable(actorId, entity, id, ctrl.apply(4L,"release"), 15, feedback::add, decisions::add);
            assertEquals(new GestureDecision(4, GestureStatus.RELEASED), decisions.get(5));
            assertTrue(rewards.isEmpty());

            assertTrue(BodyManipulationApi.setRemovalAllowed(owner, actor, entity, model, removal, true));
            BodyInteractionApi.receiveReachable(actorId, entity, id, ctrl.apply(5L,"begin"), 16, feedback::add, decisions::add);
            BodyInteractionApi.receiveReachable(actorId, entity, id, ctrl.apply(5L,"update"), 17, feedback::add, decisions::add);
            BodyInteractionApi.maintain(actorId, 17, true);
            assertEquals(new BodyInteractionApi.PullFeedback(5, hide, 1), feedback.get(0));
            assertTrue(BodyManipulationApi.setRemovalAllowed(owner, actor, entity, model, removal, false));
            assertEquals(new GestureDecision(5, GestureStatus.CANCELLED), decisions.get(7));
            assertEquals(BodyInteractionApi.PullFeedback.clear(5), feedback.get(1));
            assertTrue(BodyManipulationApi.setRemovalAllowed(owner, actor, entity, model, removal, true));
            BodyInteractionApi.receiveReachable(actorId, entity, id, ctrl.apply(5L,"release"), 17, feedback::add, decisions::add);
            assertTrue(rewards.isEmpty());
            assertFalse(BodyMorphTransitionApi.getMorphWeights(entity, model).containsKey(hide));

            BodyInteractionApi.receiveReachable(actorId, entity, id, ctrl.apply(6L,"begin"), 18, feedback::add, decisions::add);
            BodyInteractionApi.receiveReachable(actorId, entity, id, ctrl.apply(6L,"release"), 19, feedback::add, decisions::add);
            BodyInteractionApi.receiveReachable(actorId, entity, id, ctrl.apply(6L,"release"), 19, feedback::add, decisions::add);
            assertEquals(1, rewards.size());
            assertEquals(actorId.toString(), rewards.get(0).get("player"));
            assertInstanceOf(CompoundTag.class, rewards.get(0).get("itemTag"));
            assertEquals(1f, BodyMorphTransitionApi.getMorphWeights(entity, model).get(hide));
        } finally {
            BodyMorphTransitionApi.unregister("test:rewards");
            ModelStateApi.clearTypeRuleState(entity);
            profiles.apply(Map.of(), null, null);
        }
    }

    @Test
    void pullGuidesFollowUnlocksHeldPoseOwnershipAndCommittedVisibility() {
        var profiles = new BodyMorphProfiles();
        var json = JsonParser.parseString("""
                {"models":["test model"],
                 "parts":{"arm":{"bone":"Arm"},"other_arm":{"bone":"OtherWrist"},"coat":{"material":"Coat","material_index":7,
                           "rest_min":[-2,10,-1],"rest_max":[2,15,1]}},
                 "transitions":[
                    {"id":"test:arm","gesture":"ctrl","part":"arm","direction":[0,1,0],"threshold":2,
                     "hold_pose":{"root":"Arm","middle":"Elbow","tip":"Wrist","ticks":25}},
                    {"id":"test:other_arm","gesture":"ctrl","part":"other_arm","direction":[0,1,0],"threshold":2,
                     "hold_pose":{"root":"OtherArm","middle":"OtherElbow","tip":"OtherWrist","ticks":40}},
                    {"id":"test:coat","gesture":"ctrl","part":"coat","direction":[0,1,0],"threshold":3,
                     "requires_morphs":{"Loose":1},"requires_any_pose":["test:arm","test:other_arm"],"set_morph":{"name":"Hide Coat"}}]}
                """);
        profiles.apply(Map.of(new ResourceLocation("test", "clothes"), json), null, null);
        assertTrue(ModelStateApi.applyTypeRuleState(entity, new ModelStateApi.State(MODEL, "", true), "test"));
        UUID actor = UUID.randomUUID(), other = UUID.randomUUID();
        var rules = BodyMorphProfiles.rules(MODEL);
        try {
            assertEquals("Loose", BodyMorphTransitionApi.pullRules(actor, entity, MODEL, 10).get(2).missingMorph());
            assertTrue(BodyMorphTransitionApi.setMorphWeight(entity, MODEL, "Loose", 1));
            assertTrue(BodyMorphTransitionApi.pullRules(actor, entity, MODEL, 10).get(2).missingPose());
            var lift = new Sample(id,"pull","release",MODEL,"Skin","Arm","",0,0,null,null,null,-1,new Point(0,2,0));
            var liftOther = new Sample(id,"pull","release",MODEL,"Skin","OtherWrist","",0,0,null,null,null,-1,new Point(0,2,0));
            BodyMorphTransitionApi.complete(actor, entity, UUID.randomUUID(), lift, 10, rules);
            assertFalse(BodyMorphTransitionApi.pullRules(actor, entity, MODEL, 11).get(2).missingPose());
            assertTrue(BodyMorphTransitionApi.pullRules(other, entity, MODEL, 11).get(1).missingPose());
            assertTrue(BodyMorphTransitionApi.pullRules(actor, entity, MODEL, 35).get(2).missingPose());
            UUID preview = UUID.randomUUID();
            BodyMorphTransitionApi.preview(actor, entity, preview, liftOther, 11, rules);
            assertEquals(List.of(true, false), sent.get(sent.size() - 1).arms().stream().map(BodyMorphTransitionApi.Arm::held).toList());
            BodyMorphTransitionApi.endPreview(actor, entity, preview);
            assertEquals(2, sent.get(sent.size() - 1).arms().size());
            assertEquals(1.0f, sent.get(sent.size() - 1).arms().get(1).weight());

            BodyMorphTransitionApi.complete(actor, entity, UUID.randomUUID(), liftOther, 12, rules);
            var snapshot = sent.get(sent.size() - 1);
            assertEquals(List.of("Arm", "OtherArm"), snapshot.arms().stream().map(BodyMorphTransitionApi.Arm::upper).toList());
            assertTrue(snapshot.arms().stream().allMatch(BodyMorphTransitionApi.Arm::held));
            UUID retry = UUID.randomUUID();
            BodyMorphTransitionApi.preview(actor, entity, retry, lift, 12, rules);
            assertEquals(List.of(false, true), sent.get(sent.size() - 1).arms().stream().map(BodyMorphTransitionApi.Arm::held).toList());
            BodyMorphTransitionApi.endPreview(actor, entity, retry);
            assertEquals(snapshot, sent.get(sent.size() - 1));
            var wire = new FriendlyByteBuf(Unpooled.buffer());
            try {
                snapshot.write(wire);
                assertEquals(snapshot, BodyMorphTransitionApi.Snapshot.read(wire));
                assertFalse(wire.isReadable());
            } finally {
                wire.release();
            }
            var coat = new Sample(id,"pull","release",MODEL,"Coat","","",0,0,null,null,new Point(0,12,0),7,new Point(0,3,0));
            BodyMorphTransitionApi.complete(actor, entity, UUID.randomUUID(), coat, 13, rules);
            assertEquals(List.of("OtherArm"), sent.get(sent.size() - 1).arms().stream().map(BodyMorphTransitionApi.Arm::upper).toList());
            assertEquals(2, BodyMorphTransitionApi.pullRules(actor, entity, MODEL, 14).size());
        } finally {
            ModelStateApi.clearTypeRuleState(entity);
            profiles.apply(Map.of(), null, null);
        }
    }

    @Test
    void reimuHandAndForearmHitsUseOneArmIkChainAndFadeOnRelease() {
        final String model = "Reimu";
        var profiles = new BodyMorphProfiles();
        var json = JsonParser.parseString("""
                {
                  "models": ["Reimu"],
                  "parts": {
                    "left_arm": {
                      "material": "肌|身体",
                      "bone": "(?:\\\\+)?左(?:腕.*|ひじ.*|手首.*|手捩.*|親指.*|人指.*|中指.*|薬指.*|小指.*)"
                    }
                  },
                  "transitions": [{
                    "id": "test:reimu_arm",
                    "gesture": "ctrl",
                    "part": "left_arm",
                    "direction": [0, 1, 0],
                    "threshold": 4.5,
                    "hold_pose": {"root": "左腕", "middle": "左ひじ", "tip": "左手首", "ticks": 200}
                  }]
                }
                """);
        profiles.apply(Map.of(new ResourceLocation("test", "reimu_clothes"), json), null, null);
        assertTrue(ModelStateApi.applyTypeRuleState(entity, new ModelStateApi.State(model, "", true), "test"));
        UUID actor = UUID.randomUUID(), gesture = UUID.randomUUID();
        var rules = BodyMorphProfiles.rules(model);
        try {
            for (var hit : List.of(
                    new String[]{"身体", "左腕"}, new String[]{"身体", "左腕捩"},
                    new String[]{"身体", "左ひじ"}, new String[]{"身体", "+左ひじ補助"},
                    new String[]{"身体", "左手捩2"}, new String[]{"身体", "左手首"},
                    new String[]{"身体", "左親指２"}, new String[]{"肌", "左人指３"})) {
                var sample = new Sample(id, "pull", "update", model, hit[0], hit[1], "", 0, 0,
                        null, null, null, -1, new Point(0, 1, 0));
                BodyMorphTransitionApi.preview(actor, entity, gesture, sample, 10, rules);
                var snapshot = sent.get(sent.size() - 1);
                assertEquals(1, snapshot.arms().size());
                assertEquals(List.of("左腕", "左ひじ", "左手首"), List.of(
                        snapshot.arms().get(0).upper(), snapshot.arms().get(0).elbow(), snapshot.arms().get(0).wrist()));
                assertEquals(hit[1], snapshot.arms().get(0).grip());
                assertEquals(1.0f, snapshot.arms().get(0).weight());
            }

            when(server.getTickCount()).thenReturn(20);
            BodyMorphTransitionApi.endPreview(actor, entity, gesture);
            assertEquals(1.0f, sent.get(sent.size() - 1).arms().get(0).weight());
            when(server.getTickCount()).thenReturn(24);
            assertEquals(0.5f, BodyMorphTransitionApi.snapshots(entity).get(0).arms().get(0).weight());
            var wire = new FriendlyByteBuf(Unpooled.buffer());
            try {
                var snapshot = BodyMorphTransitionApi.snapshots(entity).get(0);
                snapshot.write(wire);
                assertEquals(snapshot, BodyMorphTransitionApi.Snapshot.read(wire));
                assertFalse(wire.isReadable());
            } finally {
                wire.release();
            }
            when(server.getTickCount()).thenReturn(28);
            assertEquals(0.0f, BodyMorphTransitionApi.snapshots(entity).get(0).arms().get(0).weight());
        } finally {
            ModelStateApi.clearTypeRuleState(entity);
            profiles.apply(Map.of(), null, null);
        }
    }

    @Test
    void standingCoatConsumesOnlyBothHeldArms() { checkCoatAfterHoldingBothArms(false); }

    @Test
    void sleepTurnClearsThePosesAndCoatRemainsRemovableInTheNextPhase() { checkCoatAfterHoldingBothArms(true); }

    private void checkCoatAfterHoldingBothArms(boolean sleeping) {
        var profiles = new BodyMorphProfiles();
        var json = JsonParser.parseString("""
                {"models":["test model"],"phased_default_sleep":true,"parts":{
                   "left":{"bone":"LeftGrip"},"right":{"bone":"RightGrip"},"coat":{"material":"Coat"},"scarf":{"material":"Scarf"}},
                 "transitions":[
                    {"id":"test:left","gesture":"ctrl","part":"left","direction":[0,1,0],"threshold":2,
                     "requires_morphs":{"Hide Scarf":1},"hold_pose":{"root":"Left","middle":"LeftElbow","tip":"LeftWrist","ticks":25}},
                    {"id":"test:right","gesture":"ctrl","part":"right","direction":[0,1,0],"threshold":2,
                     "requires_morphs":{"Hide Scarf":1},"hold_pose":{"root":"Right","middle":"RightElbow","tip":"RightWrist","ticks":40}},
                    {"id":"test:scarf","gesture":"ctrl","part":"scarf","direction":[0,1,0],"threshold":2,
                     "guide_label":"Remove scarf","set_morph":{"name":"Hide Scarf"}},
                    {"id":"test:coat","gesture":"ctrl","part":"coat","direction":[0,1,0],"threshold":3,
                     "requires_morphs":{"Hide Scarf":1},"requires_all_poses":["test:left","test:right"],
                     "set_morph":{"name":"Hide Coat"}}]}
                """);
        profiles.apply(Map.of(new ResourceLocation("test", "clothes"), json), null, null);
        assertTrue(ModelStateApi.applyTypeRuleState(entity, new ModelStateApi.State(MODEL, "", true), "test"));
        UUID actor = UUID.randomUUID(), other = UUID.randomUUID();
        var rules = BodyMorphProfiles.rules(MODEL);
        var left = new Sample(id, "pull", "release", MODEL, "Skin", "LeftGrip", "", 0, 0,
                null, null, null, -1, new Point(0, 3, 0));
        var right = new Sample(id, "pull", "release", MODEL, "Skin", "RightGrip", "", 0, 0,
                null, null, null, -1, new Point(0, 3, 0));
        var coat = new Sample(id, "pull", "release", MODEL, "Coat", "", "", 0, 0,
                null, null, null, -1, new Point(0, 3, 0));
        var scarf = new Sample(id, "pull", "release", MODEL, "Scarf", "", "", 0, 0,
                null, null, null, -1, new Point(0, 3, 0));
        var dragging = new java.util.concurrent.atomic.AtomicBoolean(true);
        BodyInteractionApi.registerServerContactGuard("test:drag", (player, target) -> dragging.get());
        BodyInteractionApi.registerServerHeldPoseGuard("test:drag", (player, target) -> true);
        try {
            var locked = BodyMorphTransitionApi.pullRules(actor, entity, MODEL, 0).get(3);
            assertEquals("Remove scarf", locked.missingAction());
            assertTrue(locked.poseGuides().isEmpty());
            BodyMorphTransitionApi.complete(actor, entity, UUID.randomUUID(), left, 0, rules);
            assertTrue(sent.isEmpty());
            BodyMorphTransitionApi.complete(actor, entity, UUID.randomUUID(), scarf, 1, rules);
            var level = (ServerLevel) entity.level();
            var observer = mock(ServerPlayer.class);
            when(observer.serverLevel()).thenReturn(level);
            when(observer.level()).thenReturn(level);
            when(observer.getUUID()).thenReturn(actor);
            when(observer.isAlive()).thenReturn(true);
            when(observer.getEyePosition()).thenReturn(Vec3.ZERO);
            when(observer.hasLineOfSight(entity)).thenReturn(true);
            var players = mock(PlayerList.class);
            when(server.getPlayerList()).thenReturn(players);
            when(players.getPlayer(actor)).thenReturn(observer);
            when(level.getEntity(id)).thenReturn(entity);
            when(entity.isAlive()).thenReturn(true);
            when(entity.getBoundingBox()).thenReturn(new AABB(0, 0, 0, 1, 2, 1));
            when(entity.isSleeping()).thenReturn(sleeping);
            if (sleeping) BodyMorphTransitionApi.sleepChanged(entity);
            var request = new BodyPullGuides.Request(1, id, MODEL);
            var guides = BodyPullGuides.receive(observer, request).guides();
            assertEquals(List.of("Hide Coat"), guides.stream().map(BodyPullGuides.Guide::label).toList());
            assertEquals(List.of("LeftWrist", "RightWrist"), poseBones(guides));
            BodyMorphTransitionApi.complete(actor, entity, UUID.randomUUID(), left, 2, rules);
            dragging.set(false);
            BodyMorphTransitionApi.tick(server);
            assertEquals(1, BodyMorphTransitionApi.snapshots(entity).get(0).arms().size());
            assertEquals(List.of("RightWrist"), poseBones(BodyPullGuides.receive(observer, request).guides()));
            assertTrue(BodyManipulationApi.setPullAllowed("test:story", observer, entity, MODEL, "test:clothes", "right", false));
            assertTrue(poseBones(BodyPullGuides.receive(observer, request).guides()).isEmpty());
            assertTrue(BodyManipulationApi.setPullAllowed("test:story", observer, entity, MODEL, "test:clothes", "right", true));
            UUID preview = UUID.randomUUID();
            BodyMorphTransitionApi.preview(actor, entity, preview, right, 3, rules);
            BodyMorphTransitionApi.complete(actor, entity, UUID.randomUUID(), coat, 3, rules);
            assertFalse(BodyMorphTransitionApi.getMorphWeights(entity, MODEL).containsKey("Hide Coat"));
            BodyMorphTransitionApi.endPreview(actor, entity, preview);
            BodyMorphTransitionApi.complete(other, entity, UUID.randomUUID(), right, 4, rules);
            BodyMorphTransitionApi.complete(actor, entity, UUID.randomUUID(), coat, 5, rules);
            assertFalse(BodyMorphTransitionApi.getMorphWeights(entity, MODEL).containsKey("Hide Coat"));
            BodyMorphTransitionApi.releaseArm(other, id);
            BodyMorphTransitionApi.complete(actor, entity, UUID.randomUUID(), right, 6, rules);
            BodyMorphTransitionApi.tick(server);
            assertTrue(poseBones(BodyPullGuides.receive(observer, request).guides()).isEmpty());
            when(server.getTickCount()).thenReturn(27);
            assertEquals(List.of("LeftWrist"), poseBones(BodyPullGuides.receive(observer, request).guides()));
            BodyMorphTransitionApi.complete(actor, entity, UUID.randomUUID(), left, 27, rules);
            if (sleeping) {
                assertEquals(0, BodyMorphTransitionApi.snapshots(entity).get(0).sleepStart());
                dragging.set(true);
                var decisions = new ArrayList<GestureDecision>();
                var points = new Point(0, 3, 0);
                var begin = new Sample(id, "pull", "begin", MODEL, "Coat", "", "", 0, 0,
                        null, null, null, -1, null, 1);
                var release = new Sample(id, "pull", "release", MODEL, "Coat", "", "", 0, 0,
                        null, null, null, -1, points, 1);
                when(level.getGameTime()).thenReturn(238L);
                BodyInteractionApi.receiveReachable(actor, entity, id, begin, 27, null, decisions::add);
                assertEquals(List.of(new GestureDecision(1, GestureStatus.ADMITTED)), decisions);
                when(level.getGameTime()).thenReturn(240L);
                BodyInteractionApi.receiveReachable(actor, entity, id, release, 28, null, decisions::add);
                assertEquals(new GestureDecision(1, GestureStatus.CANCELLED), decisions.get(1));
                BodyMorphTransitionApi.tick(server);
                assertTrue(BodyMorphTransitionApi.snapshots(entity).get(0).arms().isEmpty());
                assertFalse(BodyMorphTransitionApi.getMorphWeights(entity, MODEL).containsKey("Hide Coat"));
                assertTrue(BodyInteractionApi.contacts(id.toString()).isEmpty());
                assertTrue(BodyPullGuides.receive(observer, request).guides().isEmpty());
                when(level.getGameTime()).thenReturn(260L);
                assertEquals(List.of("LeftWrist", "RightWrist"), poseBones(BodyPullGuides.receive(observer, request).guides()));
                BodyMorphTransitionApi.complete(actor, entity, UUID.randomUUID(), left, 27, rules);
                BodyMorphTransitionApi.complete(actor, entity, UUID.randomUUID(), right, 27, rules);
            }
            dragging.set(true);
            BodyMorphTransitionApi.complete(actor, entity, UUID.randomUUID(), coat, 28, rules);
            assertEquals(1f, BodyMorphTransitionApi.getMorphWeights(entity, MODEL).get("Hide Coat"));
            assertTrue(sent.get(sent.size() - 1).arms().isEmpty());
            assertTrue(BodyPullGuides.receive(observer, request).guides().isEmpty());
        } finally {
            BodyInteractionApi.unregisterServerContactGuard("test:drag");
            BodyInteractionApi.unregisterServerHeldPoseGuard("test:drag");
            ModelStateApi.clearTypeRuleState(entity);
            profiles.apply(Map.of(), null, null);
        }
    }

    private static List<String> poseBones(List<BodyPullGuides.Guide> guides) {
        return guides.stream().flatMap(guide -> guide.poseGuides().stream()).map(BodyPullGuides.PoseGuide::bone).toList();
    }

    @Test
    void anEmptyPoseUpdateKeepsTheSharedSleepClockUntilWake() {
        var arm = new BodyMorphTransitionApi.Arm(UUID.randomUUID(), "Upper", "Elbow", "Wrist", "Grip",
                new Point(0, 5, 0), true);
        BodyMorphTransitionClient.receive(new BodyMorphTransitionApi.Snapshot(id, MODEL, Map.of(), List.of(arm),
                100, true, -1));
        BodyMorphTransitionClient.receive(new BodyMorphTransitionApi.Snapshot(id, MODEL, Map.of(), List.of(),
                100, true, -1));
        assertNull(BodyMorphTransitionClient.get(id, MODEL));
        assertEquals(new BodyMorphTransitionClient.Sleep(100, MODEL), BodyMorphTransitionClient.sleep(id));
        BodyMorphTransitionClient.receive(new BodyMorphTransitionApi.Snapshot(id, MODEL, Map.of(), List.of(),
                -1, false, -1));
        assertNull(BodyMorphTransitionClient.sleep(id));
    }

    @Test
    void pullGuidePacketPreservesTheRuleSelectorsAndAuthoredDirection() {
        var request = new BodyPullGuides.Request(42, id, MODEL);
        var guide = new BodyPullGuides.Guide("Sleeve", "Sleeve.*", "Arm", 2,
                new Point(-1, 0, -1), new Point(1, 2, 1), new Point(0, -1, 0), 2f, "", "", true,
                List.of(new BodyPullGuides.PoseGuide("RightWrist", new Point(0, 1, 0), 4.5f)));
        assertFalse(guide.ready());
        var reply = new BodyPullGuides.Reply(request, List.of(guide), java.util.Set.of("Locked"),
                List.of(new BodyPullGuides.PartMask("Sleeve", "", 5, null, null)));
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            reply.write(buffer);
            assertEquals(reply, BodyPullGuides.Reply.read(buffer));
            assertFalse(buffer.isReadable());
        } finally {
            buffer.release();
        }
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

    @Test
    void hiddenMaterialsPersistCopySnapshotAndRemainOnMorphFreeClients() {
        assertTrue(BodyMorphTransitionApi.setMaterialHidden(entity, MODEL, "coat", true));
        assertEquals(Set.of("coat"), BodyMorphTransitionApi.getHiddenMaterials(entity, MODEL));
        assertEquals(Set.of("coat"), sent.get(0).hiddenMaterials());
        var tag = new CompoundTag();
        BodyMorphTransitionApi.writeToTag(entity, tag);
        assertTrue(tag.contains("MmdSkinHiddenMaterials"));
        var restored = entity(id);
        BodyMorphTransitionApi.readFromTag(restored, tag);
        assertEquals(Set.of("coat"), BodyMorphTransitionApi.getHiddenMaterials(restored, MODEL));
        BodyMorphTransitionApi.copyPersistentState(restored, entity);
        assertEquals(Set.of("coat"), BodyMorphTransitionApi.getHiddenMaterials(entity, MODEL));
        var snapshots = BodyMorphTransitionApi.snapshots(restored);
        assertEquals(1, snapshots.size());
        assertTrue(snapshots.get(0).weights().isEmpty());
        assertEquals(Set.of("coat"), snapshots.get(0).hiddenMaterials());
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            snapshots.get(0).write(buffer);
            var decoded = BodyMorphTransitionApi.Snapshot.read(buffer);
            assertEquals(snapshots.get(0), decoded);
            BodyMorphTransitionClient.receive(decoded);
            assertEquals(Set.of("coat"), BodyMorphTransitionClient.get(id, MODEL).hiddenMaterials());
        } finally { buffer.release(); }
        assertTrue(BodyMorphTransitionApi.clearHiddenMaterials(entity, MODEL));
        assertTrue(BodyMorphTransitionApi.getHiddenMaterials(entity, MODEL).isEmpty());
    }

    @Test
    void hiddenMaterialBatchValidationIsAtomicAndSnapshotsAreCappedAtSixtyFour() {
        var initial = new LinkedHashMap<String, Boolean>();
        for (int i = 0; i < BodyMorphTransitionApi.MAX_HIDDEN_MATERIALS; i++) initial.put("m" + i, true);
        assertTrue(BodyMorphTransitionApi.setMaterialsHidden(entity, MODEL, initial));
        assertEquals(64, BodyMorphTransitionApi.getHiddenMaterials(entity, MODEL).size());
        var overLimit = new LinkedHashMap<String, Boolean>();
        overLimit.put("extra", true); overLimit.put("extra2", true); overLimit.put("m0", false);
        assertFalse(BodyMorphTransitionApi.setMaterialsHidden(entity, MODEL, overLimit));
        assertEquals(64, BodyMorphTransitionApi.getHiddenMaterials(entity, MODEL).size());
        assertFalse(BodyMorphTransitionApi.setMaterialsHidden(entity, MODEL, Map.of("bad\nname", true)));
        assertFalse(BodyMorphTransitionApi.setMaterialsHidden(entity, MODEL, Map.of(" ", true)));
        assertEquals(1, sent.size());
        var tooMany = new java.util.LinkedHashSet<String>();
        for (int i = 0; i <= BodyMorphTransitionApi.MAX_HIDDEN_MATERIALS; i++) tooMany.add("x" + i);
        assertThrows(IllegalArgumentException.class, () -> new BodyMorphTransitionApi.Snapshot(id, MODEL,
                Map.of(), List.of(), -1, false, -1, tooMany));
        assertTrue(BodyMorphTransitionApi.setMaterialHidden(entity, MODEL, "m0", false));
        var tag = new CompoundTag(); BodyMorphTransitionApi.writeToTag(entity, tag);
        var restored = entity(id); BodyMorphTransitionApi.readFromTag(restored, tag);
        assertFalse(BodyMorphTransitionApi.getHiddenMaterials(restored, MODEL).contains("m0"));
    }

    @Test
    void materialRulesReportPrerequisitesHonorRemovalPermissionAndPublishListenerFacts() {
        var profiles = new BodyMorphProfiles();
        var profileId = new ResourceLocation("test", "layers");
        var json = JsonParser.parseString("""
                {"models":["test model"],"parts":{"coat":{"material":"Coat"},"lining":{"material":"Lining"}},
                 "transitions":[
                   {"id":"test:hide_coat","gesture":"ctrl","part":"coat","direction":[0,1,0],"threshold":2,
                    "guide_label":"Remove coat","set_materials":{"hide":["coat"]}},
                   {"id":"test:wear_lining","gesture":"ctrl","part":"lining","direction":[0,1,0],"threshold":2,
                    "requires_hidden_materials":["coat"],"requires_visible_materials":["lining"],
                    "set_materials":{"hide":["lining"]}}]}
                """).getAsJsonObject();
        profiles.apply(Map.of(profileId, json), null, null);
        assertTrue(ModelStateApi.applyTypeRuleState(entity, new ModelStateApi.State(MODEL, "", true), "test"));
        UUID actorId = UUID.randomUUID();
        var actor = mock(ServerPlayer.class);
        var level = (ServerLevel) entity.level();
        when(actor.getUUID()).thenReturn(actorId);
        when(actor.level()).thenReturn(level);
        when(actor.serverLevel()).thenReturn(level);
        try {
            var rules = BodyMorphProfiles.rules(MODEL);
            var removeLining = rules.stream().filter(rule -> rule.id().toString().equals("test:wear_lining")).findFirst().orElseThrow();
            var candidate = BodyMorphTransitionApi.pullRules(actorId, entity, MODEL, 0).stream()
                    .filter(item -> item.rule().equals(removeLining)).findFirst().orElseThrow();
            assertEquals("material:coat", candidate.missingMorph());
            assertEquals("Remove coat", candidate.missingAction());
            assertTrue(BodyManipulationApi.setRemovalAllowed("test:story", actor, entity, MODEL, "test:wear_lining", false));
            assertFalse(BodyManipulationApi.allowsRule(actorId, id, MODEL, removeLining));
            assertTrue(BodyManipulationApi.setRemovalAllowed("test:story", actor, entity, MODEL, "test:wear_lining", true));

            var facts = new ArrayList<Map<String, Object>>();
            BodyMorphTransitionApi.register("test:material-facts", facts::add);
            var part = new Sample(id, "pull", "release", MODEL, "Coat", "", "", 0, 0,
                    null, null, null, -1, new Point(0, 2, 0));
            BodyMorphTransitionApi.complete(actorId, entity, UUID.randomUUID(), part, 1, rules);
            assertEquals(Set.of("coat"), BodyMorphTransitionApi.getHiddenMaterials(entity, MODEL));
            assertEquals("", facts.get(0).get("morph"));
            assertEquals(List.of("coat"), facts.get(0).get("hideMaterials"));
            assertEquals(List.of(), facts.get(0).get("showMaterials"));
            assertEquals("hide", facts.get(0).get("materialAction"));
            BodyMorphTransitionApi.unregister("test:material-facts");
        } finally {
            BodyMorphTransitionApi.unregister("test:material-facts");
            BodyManipulationApi.clear();
            ModelStateApi.clearTypeRuleState(entity);
            profiles.apply(Map.of(), null, null);
        }
    }
}
