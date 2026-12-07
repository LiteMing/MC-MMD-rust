package com.shiroha.mmdskin.player.render;

import com.shiroha.mmdskin.bridge.runtime.NativeRuntimeBridgeHolder;
import com.shiroha.mmdskin.bridge.runtime.NativeRuntimePort;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import java.util.Map;
import java.util.Optional;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlayerBoneRenderFrameTest {
    @Test
    void composesEvaluatedBoneWithRenderedRootAndRemovesCameraView() {
        double cameraX = 28_000_000.375;
        double cameraY = 64.125;
        double cameraZ = -27_000_000.625;
        Matrix4f view = new Matrix4f().rotateX(0.34f).rotateY(-0.68f).rotateZ(0.12f);
        Matrix4f rendered = new Matrix4f(view)
                .translate(2f, -0.125f, 4f)
                .translate(0.3f, 0.125f + 0.4f, -0.2f)
                .scale(1.2f)
                .rotateY((float) (-Math.PI / 2))
                .translate(0f, 0.25f, 0f)
                .scale(0.1f);
        Matrix4d worldFromModel = PlayerBoneRenderFrame.worldFromView(view, cameraX, cameraY, cameraZ)
                .mul(rendered);
        var pose = new PlayerBoneRenderFrame.RenderedPose(42L, 7L, worldFromModel);
        Matrix4d bone = pose.worldTransform(42L, 7L, "emitter", (handle, name, out) -> {
            assertEquals(42L, handle);
            assertEquals("emitter", name);
            new Matrix4f().translation(1f, 2f, 3f).rotateZ((float) (Math.PI / 2)).get(out);
            return true;
        }, name -> fail("An exact hit must not resolve aliases"), new float[16]).orElseThrow();

        assertEquals(cameraX + 1.94, bone.m30(), 1e-5);
        assertEquals(cameraY + 0.94, bone.m31(), 1e-5);
        assertEquals(cameraZ + 3.92, bone.m32(), 1e-5);
        Vector3d offset = bone.transformDirection(new Vector3d(1, 0, 0));
        assertEquals(0, offset.x, 1e-5);
        assertEquals(0.12, offset.y, 1e-5);
        assertEquals(0, offset.z, 1e-5);
    }

    @Test
    void missingBoneReturnsEmptyEvenWhenOutputContainsAnOldMatrix() {
        var pose = new PlayerBoneRenderFrame.RenderedPose(42L, 7L, new Matrix4d());
        float[] previousBone = new Matrix4f().translation(9f, 8f, 7f).get(new float[16]);

        assertTrue(pose.worldTransform(42L, 7L, "missing",
                (handle, name, out) -> false, name -> null, previousBone).isEmpty());
        assertTrue(pose.worldTransform(42L, 7L, "頭",
                (handle, name, out) -> false, name -> "Head", previousBone).isEmpty());
    }

    @Test
    void rejectsUnloadedReplacedUnevaluatedOrChangedModelsBeforeReadingNativePose() {
        Matrix4d root = new Matrix4d();
        var sampled = new PlayerBoneRenderFrame.RenderedPose(42L, 7L, root);
        var unevaluated = new PlayerBoneRenderFrame.RenderedPose(42L, 0L, root);
        var unavailable = new PlayerBoneRenderFrame.RenderedPose(0L, 7L, root);
        PlayerBoneRenderFrame.BoneMatrixReader reader = (handle, name, out) ->
                fail("An invalid frame pose must not read the native model");
        java.util.function.Function<String, String> resolver = name ->
                fail("An invalid frame pose must not resolve aliases");

        assertTrue(sampled.worldTransform(0L, 7L, "emitter", reader, resolver, new float[16]).isEmpty());
        assertTrue(sampled.worldTransform(43L, 7L, "emitter", reader, resolver, new float[16]).isEmpty());
        assertTrue(sampled.worldTransform(42L, 8L, "emitter", reader, resolver, new float[16]).isEmpty());
        assertTrue(unevaluated.worldTransform(42L, 0L, "emitter", reader, resolver, new float[16]).isEmpty());
        assertTrue(unavailable.worldTransform(0L, 7L, "emitter", reader, resolver, new float[16]).isEmpty());
    }

    @Test
    void exactJapaneseAndDBonesWinWithoutEnumeratingNames() {
        NativeRuntimePort bridge = mock(NativeRuntimePort.class);
        BaseModelInstance model = mock(BaseModelInstance.class, CALLS_REAL_METHODS);
        when(model.getModelHandle()).thenReturn(42L);
        var pose = new PlayerBoneRenderFrame.RenderedPose(42L, 7L, new Matrix4d().translation(10, 0, 0));
        var reader = boneReader(Map.of("左足", 1f, "左足D", 2f));

        NativeRuntimePort original = NativeRuntimeBridgeHolder.get();
        try {
            NativeRuntimeBridgeHolder.set(bridge);
            assertEquals(11.0, lookup(pose, model, "左足", reader).orElseThrow().m30());
            assertEquals(12.0, lookup(pose, model, "左足D", reader).orElseThrow().m30());
            verifyNoInteractions(bridge);
        } finally {
            NativeRuntimeBridgeHolder.set(original);
        }
    }

    @Test
    void lazilyCachesAliasesAcrossDrawsAndReloadsThemForAReplacementHandle() {
        NativeRuntimePort bridge = mock(NativeRuntimePort.class);
        when(bridge.getBoneNames(42L)).thenReturn("[\"左足D\",\"左足首\",\"上半身\",\"Neck\",\"Rig\\tail\"]");
        when(bridge.getBoneNames(43L)).thenReturn("[\"Bip001 L Thigh\"]");
        BaseModelInstance model = mock(BaseModelInstance.class, CALLS_REAL_METHODS);
        when(model.getModelHandle()).thenReturn(42L);
        var pose = new PlayerBoneRenderFrame.RenderedPose(42L, 7L, new Matrix4d().translation(10, 0, 0));
        var nextPose = new PlayerBoneRenderFrame.RenderedPose(42L, 8L, new Matrix4d().translation(20, 0, 0));
        var replacement = new PlayerBoneRenderFrame.RenderedPose(43L, 9L, new Matrix4d());
        var reader = boneReader(Map.of("左足D", 2f, "左足首", 3f, "上半身", 4f, "Neck", 5f));

        NativeRuntimePort original = NativeRuntimeBridgeHolder.get();
        try {
            NativeRuntimeBridgeHolder.set(bridge);
            assertEquals(12.0, lookup(pose, model, "左足", reader).orElseThrow().m30());
            assertEquals(15.0, lookup(pose, model, "首", reader).orElseThrow().m30());
            assertEquals(22.0, lookup(nextPose, model, "LeftUpperLeg", reader).orElseThrow().m30());
            assertTrue(lookup(nextPose, model, "上半身2", reader).isEmpty());
            assertTrue(lookup(nextPose, model, "左ひざ", reader).isEmpty());
            assertTrue(lookup(nextPose, model, "頭", reader).isEmpty());
            verify(bridge).getBoneNames(42L);

            when(model.getModelHandle()).thenReturn(43L);
            assertTrue(lookup(pose, model, "左足", reader).isEmpty());
            assertEquals(6.0, lookup(replacement, model, "左足", boneReader(Map.of("Bip001 L Thigh", 6f)))
                    .orElseThrow().m30());
            assertTrue(lookup(replacement, model, "首", reader).isEmpty());
            verify(bridge).getBoneNames(43L);
            verifyNoMoreInteractions(bridge);
        } finally {
            NativeRuntimeBridgeHolder.set(original);
        }
    }

    private static Optional<Matrix4d> lookup(PlayerBoneRenderFrame.RenderedPose pose, BaseModelInstance model,
                                              String name, PlayerBoneRenderFrame.BoneMatrixReader reader) {
        return pose.worldTransform(model.getModelHandle(), pose.revision(), name, reader,
                model::findHumanoidBoneAlias, new float[16]);
    }

    private static PlayerBoneRenderFrame.BoneMatrixReader boneReader(Map<String, Float> positions) {
        return (handle, name, out) -> {
            Float x = positions.get(name);
            if (x == null) return false;
            new Matrix4f().translation(x, 0f, 0f).get(out);
            return true;
        };
    }
}
