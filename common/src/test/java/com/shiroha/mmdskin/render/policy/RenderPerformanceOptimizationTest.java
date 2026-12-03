package com.shiroha.mmdskin.render.policy;

import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.config.FirstPersonCameraMode;
import com.shiroha.mmdskin.model.runtime.VmdPoseOrientation;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.render.terrain.WorldClothTerrain;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderPerformanceOptimizationTest {

    @Test
    void physicsFpsCapKeepsLocalAndNearModelsUncappedAndCapsDistantNpcs() {
        assertEquals(0.0f, RenderPriorityService.resolvePhysicsFpsCap(true, 0.0d));
        assertEquals(0.0f, RenderPriorityService.resolvePhysicsFpsCap(true, 400.0d));
        assertEquals(0.0f, RenderPriorityService.resolvePhysicsFpsCap(false, 64.0d));
        assertEquals(60.0f, RenderPriorityService.resolvePhysicsFpsCap(false, 64.01d));
        assertEquals(60.0f, RenderPriorityService.resolvePhysicsFpsCap(false, 256.0d));
    }

    @Test
    void defaultBatchUpdateDelegatesSeriallyUpToCount() {
        List<String> calls = new ArrayList<>();
        NativeRenderBackendPort port = (NativeRenderBackendPort) Proxy.newProxyInstance(
                NativeRenderBackendPort.class.getClassLoader(),
                new Class<?>[]{NativeRenderBackendPort.class},
                (proxy, method, args) -> {
                    if ("updateAnimationOnly".equals(method.getName())) {
                        calls.add(args[0] + ":" + args[1]);
                        return null;
                    }
                    if ("batchUpdateAnimationOnly".equals(method.getName())) {
                        return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                    }
                    return null;
                });

        port.batchUpdateAnimationOnly(
                new long[]{101L, 202L, 303L},
                new float[]{0.016f, 0.032f, 0.050f},
                new float[]{0.0f, 60.0f, 60.0f},
                2);

        assertEquals(List.of("101:0.016", "202:0.032"), calls);
    }

    @Test
    void defaultBatchUpdateModelsDispatchesCpuAndGpuSkinningSeparately() {
        List<String> calls = new ArrayList<>();
        NativeRenderBackendPort port = (NativeRenderBackendPort) Proxy.newProxyInstance(
                NativeRenderBackendPort.class.getClassLoader(),
                new Class<?>[]{NativeRenderBackendPort.class},
                (proxy, method, args) -> {
                    if ("updateModel".equals(method.getName())) {
                        calls.add("cpu:" + args[0] + ":" + args[1]);
                        return null;
                    }
                    if ("updateAnimationOnly".equals(method.getName())) {
                        calls.add("gpu:" + args[0] + ":" + args[1]);
                        return null;
                    }
                    if ("batchUpdateModels".equals(method.getName())) {
                        return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                    }
                    return null;
                });

        port.batchUpdateModels(
                new long[]{11L, 22L, 33L},
                new float[]{0.016f, 0.020f, 0.033f},
                new float[]{0.0f, 60.0f, 60.0f},
                new byte[]{1, 0, 1},
                3);

        assertEquals(List.of("cpu:11:0.016", "gpu:22:0.02", "cpu:33:0.033"), calls);
    }

    @Test
    void firstPersonEyeTransformMatchesModelRenderPoseStackDuringSwimmingAndGliding() {
        float[] eyeBone = {0.35f, 5.2f, -1.1f};
        float innerScale = 0.09f * 1.15f;
        float outerScale = 1.25f;
        Vector3f translation = new Vector3f(0.05f, -0.35f, 0.42f);
        float bodyPitchDeg = 38.5f;
        float bodyYawDeg = 127.0f;

        Vec3 actual = FirstPersonManager.transformEyePositionToWorldOffset(
                eyeBone, innerScale, outerScale, translation, bodyPitchDeg, null, bodyYawDeg);

        Matrix4f expectedMatrix = new Matrix4f()
                .scale(outerScale, outerScale, outerScale)
                .rotate(new Quaternionf().rotateY(-bodyYawDeg * Mth.DEG_TO_RAD))
                .rotate(new Quaternionf().rotateX(bodyPitchDeg * Mth.DEG_TO_RAD))
                .translate(translation.x, translation.y, translation.z)
                .scale(innerScale, innerScale, innerScale);
        Vector3f expected = expectedMatrix.transformPosition(new Vector3f(eyeBone[0], eyeBone[1], eyeBone[2]));

        assertEquals(expected.x, actual.x, 1e-5);
        assertEquals(expected.y, actual.y, 1e-5);
        assertEquals(expected.z, actual.z, 1e-5);

        Quaternionf glide = new Quaternionf().rotationX(65.0f * Mth.DEG_TO_RAD).rotateY(-18.0f * Mth.DEG_TO_RAD);
        Vec3 actualGlide = FirstPersonManager.transformEyePositionToWorldOffset(
                eyeBone, innerScale, outerScale, translation, 0.0f, glide, bodyYawDeg);
        Matrix4f expectedGlideMatrix = new Matrix4f()
                .scale(outerScale, outerScale, outerScale)
                .rotate(new Quaternionf().rotateY(-bodyYawDeg * Mth.DEG_TO_RAD))
                .translate(0.0f, 0.86f, 0.0f)
                .rotate(new Quaternionf(glide))
                .translate(0.0f, -0.86f, 0.0f)
                .translate(translation.x, translation.y, translation.z)
                .scale(innerScale, innerScale, innerScale);
        Vector3f expectedGlide = expectedGlideMatrix.transformPosition(new Vector3f(eyeBone[0], eyeBone[1], eyeBone[2]));

        assertEquals(expectedGlide.x, actualGlide.x, 1e-5);
        assertEquals(expectedGlide.y, actualGlide.y, 1e-5);
        assertEquals(expectedGlide.z, actualGlide.z, 1e-5);
    }

    @Test
    void irisEntityMaterialShaderClampsOutputsForDeferredUnorm8Packers() throws IOException {
        Path shader = Path.of("src/main/resources/assets/mmdskin/shader/iris_entity_material.glsl");
        String glsl = Files.readString(shader, StandardCharsets.UTF_8);
        assertTrue(glsl.contains("vec3 base = clamp(color.rgb * mmdTint, 0.0, 1.0);"),
                "mmdApplyMaterial must clamp base color to [0, 1]");
        assertTrue(glsl.contains("shaded = clamp(base + clearcoat * (1.0 - 0.55 * base), 0.0, 1.0);"),
                "mmdApplyMaterial must clamp rain clearcoat contribution to [0, 1]");
        assertTrue(glsl.contains("return clamp(mix(base, max(base, target), amount), 0.0, 1.0);"),
                "mmdWetSmoothness must clamp smoothness to [0, 1]");
    }

    @Test
    void firstPersonModelShiftAlignsAnimatedEyeBoneToVanillaCameraAcrossAllPoses() {
        Vec3 playerOrigin = new Vec3(120.5, 64.0, -48.25);
        Vec3 forward = new Vec3(0.0, 0.0, 1.0);
        Vec3 up = new Vec3(0.0, 1.0, 0.0);
        float innerScale = 0.09f * 1.10f;
        float outerScale = 1.05f;

        // 1. 站立 + 潜行 (含 PlayerRenderer.getRenderOffset = (0, -0.125, 0) 与用户前后/上下偏移)
        Vec3 crouchCam = playerOrigin.add(0.0, 1.27, 0.0);
        Vec3 crouchRenderOffset = new Vec3(0.0, -0.125, 0.0);
        float[] crouchEye = {0.1f, 13.5f, 0.4f};
        double forwardOffset = 0.12;
        double verticalOffset = -0.05;
        Vec3 crouchShift = FirstPersonManager.computeFirstPersonModelShift(
                crouchCam, playerOrigin, crouchRenderOffset, crouchEye,
                innerScale, outerScale, new Vector3f(), 0.0f, null, 35.0f,
                forward, up, forwardOffset, verticalOffset);
        Vector3f renderedCrouchEye = new Matrix4f()
                .translate((float) (playerOrigin.x + crouchRenderOffset.x + crouchShift.x),
                        (float) (playerOrigin.y + crouchRenderOffset.y + crouchShift.y),
                        (float) (playerOrigin.z + crouchRenderOffset.z + crouchShift.z))
                .scale(outerScale, outerScale, outerScale)
                .rotate(new Quaternionf().rotateY(-35.0f * Mth.DEG_TO_RAD))
                .scale(innerScale, innerScale, innerScale)
                .transformPosition(new Vector3f(crouchEye[0], crouchEye[1], crouchEye[2]));
        Vec3 expectedCrouchEye = crouchCam.subtract(forward.scale(forwardOffset)).subtract(up.scale(verticalOffset));
        assertEquals(expectedCrouchEye.x, renderedCrouchEye.x, 1e-4);
        assertEquals(expectedCrouchEye.y, renderedCrouchEye.y, 1e-4);
        assertEquals(expectedCrouchEye.z, renderedCrouchEye.z, 1e-4);

        // 2. 游泳（俯仰 + swimmingTrans + bodyYaw）
        Vec3 swimCam = playerOrigin.add(0.0, 0.4, 0.0);
        float[] swimEye = {0.2f, 4.8f, 11.2f};
        Vector3f swimTrans = new Vector3f(0.0f, -0.35f, 0.3f);
        float swimPitch = 52.0f;
        float swimYaw = -115.0f;
        Vec3 swimShift = FirstPersonManager.computeFirstPersonModelShift(
                swimCam, playerOrigin, Vec3.ZERO, swimEye,
                innerScale, outerScale, swimTrans, swimPitch, null, swimYaw,
                forward, up, 0.0, 0.0);
        Vector3f renderedSwimEye = new Matrix4f()
                .translate((float) (playerOrigin.x + swimShift.x),
                        (float) (playerOrigin.y + swimShift.y),
                        (float) (playerOrigin.z + swimShift.z))
                .scale(outerScale, outerScale, outerScale)
                .rotate(new Quaternionf().rotateY(-swimYaw * Mth.DEG_TO_RAD))
                .rotate(new Quaternionf().rotateX(swimPitch * Mth.DEG_TO_RAD))
                .translate(swimTrans.x, swimTrans.y, swimTrans.z)
                .scale(innerScale, innerScale, innerScale)
                .transformPosition(new Vector3f(swimEye[0], swimEye[1], swimEye[2]));
        assertEquals(swimCam.x, renderedSwimEye.x, 1e-4);
        assertEquals(swimCam.y, renderedSwimEye.y, 1e-4);
        assertEquals(swimCam.z, renderedSwimEye.z, 1e-4);

        // 3. 鞘翅滑翔（glideRotation 俯仰 + 滚转 + flyingTrans）
        Vec3 glideCam = playerOrigin.add(0.0, 0.4, 0.0);
        float[] glideEye = {-0.15f, 15.8f, 0.8f};
        Vector3f glideTrans = new Vector3f(0.0f, -0.25f, 0.15f);
        float glideYaw = 210.0f;
        Quaternionf glideRot = new Quaternionf()
                .rotationX(78.0f * Mth.DEG_TO_RAD)
                .rotateY(24.0f * Mth.DEG_TO_RAD);
        Vec3 glideShift = FirstPersonManager.computeFirstPersonModelShift(
                glideCam, playerOrigin, Vec3.ZERO, glideEye,
                innerScale, outerScale, glideTrans, 0.0f, glideRot, glideYaw,
                forward, up, 0.0, 0.0);
        Vector3f renderedGlideEye = new Matrix4f()
                .translate((float) (playerOrigin.x + glideShift.x),
                        (float) (playerOrigin.y + glideShift.y),
                        (float) (playerOrigin.z + glideShift.z))
                .scale(outerScale, outerScale, outerScale)
                .rotate(new Quaternionf().rotateY(-glideYaw * Mth.DEG_TO_RAD))
                .translate(0.0f, 0.86f, 0.0f)
                .rotate(new Quaternionf(glideRot))
                .translate(0.0f, -0.86f, 0.0f)
                .translate(glideTrans.x, glideTrans.y, glideTrans.z)
                .scale(innerScale, innerScale, innerScale)
                .transformPosition(new Vector3f(glideEye[0], glideEye[1], glideEye[2]));
        assertEquals(glideCam.x, renderedGlideEye.x, 1e-4);
        assertEquals(glideCam.y, renderedGlideEye.y, 1e-4);
        assertEquals(glideCam.z, renderedGlideEye.z, 1e-4);
    }

    @Test
    void firstPersonCameraModeSelectsModelCameraByDefaultAndModelShiftForSwimGlideOrVanillaMode() {
        assertEquals(FirstPersonCameraMode.MODEL_CAMERA, FirstPersonCameraMode.fromName(null));
        assertEquals(FirstPersonCameraMode.MODEL_CAMERA, FirstPersonCameraMode.fromName("unknown"));
        assertEquals(FirstPersonCameraMode.VANILLA_CAMERA, FirstPersonCameraMode.fromName("vanilla_camera"));

        // 默认模型视角：常规姿态不平移模型（保持脚部贴地、镜头跟随模型眼睛）；游泳/滑翔自动改为原版镜头+模型平移
        assertFalse(FirstPersonManager.shouldUseModelShiftAlignment(false, false, FirstPersonCameraMode.MODEL_CAMERA));
        assertTrue(FirstPersonManager.shouldUseModelShiftAlignment(true, false, FirstPersonCameraMode.MODEL_CAMERA));
        assertTrue(FirstPersonManager.shouldUseModelShiftAlignment(false, true, FirstPersonCameraMode.MODEL_CAMERA));
        assertFalse(FirstPersonManager.shouldUseModelShiftAlignment(false, false, false, FirstPersonCameraMode.MODEL_CAMERA));
        assertTrue(FirstPersonManager.shouldUseModelShiftAlignment(false, false, true, FirstPersonCameraMode.MODEL_CAMERA));

        // 原版视角模式：所有姿态均采用原版镜头+模型平移
        assertTrue(FirstPersonManager.shouldUseModelShiftAlignment(false, false, FirstPersonCameraMode.VANILLA_CAMERA));
        assertTrue(FirstPersonManager.shouldUseModelShiftAlignment(true, false, FirstPersonCameraMode.VANILLA_CAMERA));
        assertTrue(FirstPersonManager.shouldUseModelShiftAlignment(false, true, FirstPersonCameraMode.VANILLA_CAMERA));
        assertTrue(FirstPersonManager.shouldUseModelShiftAlignment(false, false, true, FirstPersonCameraMode.VANILLA_CAMERA));
    }

    @Test
    void vmdPoseOrientationDetectsUprightSwimAndReversedSleepAnimations() {
        // 原版整合包的默认 swim.vmd 保持直立，由运行时应用游泳仰俯角。
        VmdPoseOrientation stockSwim = VmdPoseOrientation.inspect(
                Path.of("src/main/resources/assets/mmdskin/default_anim/swim.vmd"));
        assertTrue(stockSwim.valid());
        assertTrue(stockSwim.isSwimAnimationUpright());

        // 直立根骨骼 swim.vmd（如需要游戏叠加 90° + xRot 的自定义游泳动作）
        VmdPoseOrientation uprightSwim = VmdPoseOrientation.fromVmdRootQuaternion(0.0f, 0.0f, 0.0f, 1.0f);
        assertTrue(uprightSwim.isSwimAnimationUpright());

        // 原版整合包的默认 sleep.vmd 头朝 +Z，不需要额外旋转。
        VmdPoseOrientation stockSleep = VmdPoseOrientation.inspect(
                Path.of("src/main/resources/assets/mmdskin/default_anim/sleep.vmd"));
        assertTrue(stockSleep.valid());
        assertEquals(0.0f, stockSleep.sleepYawOffsetDegrees(), 1e-4f);

        // 根骨骼未旋转时，头朝 -Z -> 需 +180° 对齐枕头。
        VmdPoseOrientation reversedSleep = VmdPoseOrientation.fromVmdRootQuaternion(0.0f, 0.0f, 0.0f, 1.0f);
        assertEquals(180.0f, reversedSleep.sleepYawOffsetDegrees(), 1e-4f);
    }

    @Test
    void worldClothTerrainSuspendsDuringCrawlingTightClearanceAndRapidBodyRotation() {
        Quaternionf upright = new Quaternionf().rotationY(0.2f);
        Quaternionf slightTurn = new Quaternionf().rotationY(0.25f);
        Quaternionf rapidSpin = new Quaternionf().rotationY(0.2f + 35.0f * Mth.DEG_TO_RAD);
        Quaternionf tilted60Deg = new Quaternionf().rotationX(60.0f * Mth.DEG_TO_RAD);

        // 正常直立缓转允许世界方块布料碰撞
        assertFalse(WorldClothTerrain.isBodyUnstableForClothCollision(false, 1.8f, slightTurn, upright, 0.01d, true));

        // 爬行/游泳/滑翔/睡眠等姿态禁用
        assertTrue(WorldClothTerrain.isBodyUnstableForClothCollision(true, 1.8f, upright, upright, 0.0d, true));
        // 活板门低矮碰撞箱高度（0.6m < 1.0m）禁用
        assertTrue(WorldClothTerrain.isBodyUnstableForClothCollision(false, 0.6f, upright, upright, 0.0d, true));
        // 身体倾斜超过 45° 禁用
        assertTrue(WorldClothTerrain.isBodyUnstableForClothCollision(false, 1.8f, tilted60Deg, tilted60Deg, 0.0d, true));
        assertTrue(WorldClothTerrain.isBodyUnstableForClothCollision(false, 1.8f, rapidSpin, upright, 0.0d, false));
        assertFalse(WorldClothTerrain.isBodyUnstableForClothCollision(false, 1.5f, rapidSpin, upright, 0.0d, true));
        assertFalse(WorldClothTerrain.isBodyUnstableForClothCollision(false, 1.5f,
                new Quaternionf().rotationY((float) Math.PI), upright, 0.0d, true));
        // Mesh cloth discards stale motion while keeping the new terrain available.
        assertFalse(WorldClothTerrain.isBodyUnstableForClothCollision(false, 1.8f, upright, upright, 1.0d, true));
        assertTrue(WorldClothTerrain.isBodyUnstableForClothCollision(false, 1.8f, upright, upright, 1.0d, false));
    }

    @Test
    void computeSkinningShaderUsesSparseCsrMorphsWithoutFixedCaps() throws Exception {
        String shader = java.nio.file.Files.readString(
                Path.of("src/main/resources/assets/mmdskin/shader/compute_skinning.comp.glsl"));
        assertTrue(shader.contains("uint morphOffsets[]"));
        assertTrue(shader.contains("uint uvMorphOffsets[]"));
        assertTrue(shader.contains("uintBitsToFloat(morphOffsets[entryIdx + 1u])"));
        assertTrue(shader.contains("uintBitsToFloat(uvMorphOffsets[entryIdx + 1u])"));
        assertFalse(shader.contains("m < 128"));
        assertFalse(shader.contains("m < 32"));
    }

    @Test
    void gameRendererMixinsInjectBatchUpdaterBeforeLevelRenderNotInNauseaBranch() throws Exception {
        for (String rel : new String[]{
                "../forge/src/main/java/com/shiroha/mmdskin/mixin/forge/GameRendererMixin.java",
                "../fabric/src/main/java/com/shiroha/mmdskin/mixin/fabric/GameRendererMixin.java"
        }) {
            String src = java.nio.file.Files.readString(Path.of(rel));
            assertTrue(src.contains("LevelRenderer;renderLevel("), rel + " must inject before LevelRenderer.renderLevel");
            assertTrue(src.contains("Camera;setup("), rel + " must apply stage roll after Camera.setup");
            assertFalse(src.contains("ordinal = 1"), rel + " must not target PoseStack.mulPose ordinal=1 (nausea branch)");
            assertTrue(src.contains("WorldModelBatchUpdater.finishWorldFrame()"), rel + " must drain async batch updates after LevelRenderer.renderLevel");
            assertTrue(src.contains("At.Shift.AFTER"), rel + " must inject finishWorldFrame after LevelRenderer.renderLevel");
        }
        String updaterSrc = java.nio.file.Files.readString(
                Path.of("src/main/java/com/shiroha/mmdskin/render/pipeline/WorldModelBatchUpdater.java"));
        assertTrue(updaterSrc.contains("beginBatchUpdateModels("));
        assertTrue(updaterSrc.contains("awaitBatchUpdates()"));
    }

    @Test
    void disablingOwnPlayerMmdRenderingRestoresVanillaFirstPersonCameraAndBody() throws Exception {
        assertTrue(com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper.isUsingMmdModel("Hime_260426", true));
        assertFalse(com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper.isUsingMmdModel("Hime_260426", false));
        assertFalse(com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper.isUsingMmdModel(
                com.shiroha.mmdskin.config.UIConstants.DEFAULT_MODEL_NAME, true));

        for (String rel : new String[]{
                "../forge/src/main/java/com/shiroha/mmdskin/mixin/forge/LevelRendererMixin.java",
                "../fabric/src/main/java/com/shiroha/mmdskin/mixin/fabric/LevelRendererMixin.java"
        }) {
            String src = java.nio.file.Files.readString(Path.of(rel));
            assertTrue(src.contains("ConfigManager.isOwnPlayerMmdRenderingEnabled()"),
                    rel + " must guard first-person/VR player detachment with isOwnPlayerMmdRenderingEnabled()");
        }
    }

    @Test
    void worldPolicyDecouplesPhysicsFromAnimationLodAndShadowPassKeepsModelFresh() throws Exception {
        String policySrc = java.nio.file.Files.readString(
                Path.of("src/main/java/com/shiroha/mmdskin/render/policy/WorldRenderPolicy.java"));
        assertFalse(policySrc.contains("shouldUpdate && priorityService.shouldEnablePhysics"),
                "Animation LOD skipping frames must not toggle physicsEnabled and trigger reset_physics()");

        String baseSrc = java.nio.file.Files.readString(
                Path.of("src/main/java/com/shiroha/mmdskin/render/backend/BaseModelInstance.java"));
        int shadowIdx = baseSrc.indexOf("if (IrisCompat.isRenderingShadows())");
        int doRenderIdx = baseSrc.indexOf("doRenderModel(", shadowIdx);
        assertTrue(shadowIdx > 0 && doRenderIdx > shadowIdx);
        assertTrue(baseSrc.substring(shadowIdx, doRenderIdx).contains("lastWorldRenderFrame = RenderPriorityService.get().currentFrameIndex()"),
                "Shadow-only frustum models must refresh lastWorldRenderFrame so batch updates stay active");
    }

    @Test
    void irisShaderPatchRespectsToonToggleAndEvaluatesFaceSmoothingBeforeBasisAndFadeDiscard() throws Exception {
        String glsl = java.nio.file.Files.readString(
                Path.of("src/main/resources/assets/mmdskin/shader/iris_entity_material.glsl"));
        int blendIdx = glsl.indexOf("float mmdBlendDiffuse(");
        int blendEnd = glsl.indexOf("}", blendIdx);
        assertTrue(glsl.substring(blendIdx, blendEnd).contains("if (!mmdToonEnabled) return original;"),
                "mmdBlendDiffuse must bypass BSL diffuse blending when Toon is disabled");

        int evalIdx = glsl.indexOf("void mmdEvaluateMaterial(");
        int evalEnd = glsl.indexOf("}", evalIdx);
        assertFalse(glsl.substring(evalIdx, evalEnd).contains("mmdTestCameraFade()"),
                "mmdEvaluateMaterial must not discard before surface/tangent-basis derivatives run");
        assertTrue(glsl.contains("void mmdApplyCameraFade()"));

        String patchSrc = java.nio.file.Files.readString(
                Path.of("src/main/java/com/shiroha/mmdskin/compat/iris/IrisEntityShaderPatch.java"));
        int evalCall = patchSrc.indexOf("\"mmdEvaluateMaterial(\" + hooks.lightAndUp()");
        int afterCall = patchSrc.indexOf("hooks.afterMaterial()", evalCall);
        int fadeCall = patchSrc.indexOf("\"mmdApplyCameraFade();\"", afterCall);
        assertTrue(evalCall > 0 && afterCall > evalCall && fadeCall > afterCall,
                "Order must be mmdEvaluateMaterial -> afterMaterial (mmdSmoothBasis) -> mmdApplyCameraFade");

        assertTrue(patchSrc.contains("const bool mmdDeferredPackedMaterial = "),
                "IrisEntityShaderPatch must inject mmdDeferredPackedMaterial constant");
        assertTrue(patchSrc.contains("\"packed scene-space normals\", true)"),
                "Packed deferred material hook must mark packedDeferred=true");
        int applyIdx = glsl.indexOf("vec4 mmdApplyMaterial(");
        int applyEnd = glsl.indexOf("void mmdEvaluateMaterial(", applyIdx);
        assertTrue(glsl.substring(applyIdx, applyEnd).contains("if (!mmdDeferredPackedMaterial)"),
                "mmdApplyMaterial must skip clearcoat albedo mixing on packed deferred paths");
        assertTrue(glsl.contains("mmdClearcoat = mmdDeferredPackedMaterial"),
                "mmdEvaluateSurface must skip rainClearcoat evaluation on packed deferred paths");

        int faceIdx = glsl.indexOf("vec3 mmdPreserveFaceFeatureLighting(");
        int faceEnd = glsl.indexOf("}", faceIdx);
        assertTrue(glsl.substring(faceIdx, faceEnd).contains("!mmdToonEnabled"),
                "mmdPreserveFaceFeatureLighting must be bypassed when Toon is disabled");
        assertTrue(glsl.contains("if (mmdToonEnabled && mmdHasToon && mmdFaceShading == 0 && faceWeight < 1.0)"),
                "PMX Toon ramp sampling must be skipped when Toon is disabled");
    }
}
