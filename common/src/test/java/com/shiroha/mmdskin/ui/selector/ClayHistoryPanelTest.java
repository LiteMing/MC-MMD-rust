package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.config.ModelConfigData.ClayStroke;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ClayHistoryPanelTest {
    @Test
    void separateSlidersCaptureTheMouseAndKeepSavedBrushDimensions() {
        List<ClayStroke> saved = new ArrayList<>();
        var panel = new ClayHistoryPanel(List.of(), next -> { saved.clear(); saved.addAll(next); return true; }, () -> 0);
        panel.layout(150, 210, 30);
        float patch = panel.patchRadius(), ball = panel.sphereRadius();
        try {
            assertFalse(panel.stretch());
            assertFalse(panel.drag(110, 80));
            assertTrue(panel.click(60, 58));
            assertTrue(panel.drag(400, 400));
            assertTrue(panel.release());
            assertEquals(0.4f, panel.patchRadius());
            assertEquals(ball, panel.sphereRadius());
            assertTrue(panel.click(60, 78));
            assertTrue(panel.drag(0, -100));
            assertTrue(panel.release());
            assertEquals(0.005f, panel.sphereRadius());
            assertEquals(0.4f, panel.patchRadius());
            assertEquals(0, panel.arrangementFlags());
            assertTrue(panel.click(120, 36));
            var stroke = new ClayStroke("袖", 0, 1, 0, 1, panel.arrangementFlags(),
                    panel.patchRadius(), panel.sphereRadius(), 0, 0, 0);
            panel.add(stroke);
            assertTrue(panel.click(50, 36));
            assertTrue(panel.stretch());
            assertEquals(ClayStroke.COLLISION, saved.get(0).flags());
            assertEquals(0.005f, saved.get(0).brush().sphereRadius());
        } finally {
            panel.click(17 + (patch - 0.005f) / 0.395f * 136, 58);
            panel.release();
            panel.click(17 + (ball - 0.005f) / 0.395f * 136, 78);
            panel.release();
        }
    }

    @Test
    void scrollAdjustsSphereRadiusSmoothlyEvenForFractionalTrackpadDeltas() {
        float originalClay = ClayHistoryPanel.defaultSphereRadius();
        float originalTouch = BodyInteractionScreen.touchSphereRadius();
        float originalCloth = BodyInteractionScreen.DEFAULT_CLOTH_GRAB_RADIUS;
        try {
            // Scroll down (negative delta) enlarges; scroll up (positive delta) shrinks.
            BodyInteractionScreen.setTouchSphereRadiusForTest(BodyInteractionScreen.MIN_TOUCH_SPHERE_RADIUS);
            float afterTinyScroll = BodyInteractionScreen.adjustTouchSphereRadius(-0.1);
            assertTrue(afterTinyScroll > BodyInteractionScreen.MIN_TOUCH_SPHERE_RADIUS,
                    "fractional trackpad scroll must not quantize back to min");
            assertEquals(originalClay, ClayHistoryPanel.defaultSphereRadius(),
                    "touch screen radius must stay independent from ClayHistoryPanel");

            BodyInteractionScreen.adjustTouchSphereRadius(-100.0);
            assertEquals(BodyInteractionScreen.MAX_TOUCH_SPHERE_RADIUS, BodyInteractionScreen.touchSphereRadius());
            BodyInteractionScreen.adjustTouchSphereRadius(100.0);
            assertEquals(BodyInteractionScreen.MIN_TOUCH_SPHERE_RADIUS, BodyInteractionScreen.touchSphereRadius());

            BodyInteractionScreen.setClothGrabRadiusForTest(BodyInteractionScreen.MIN_CLOTH_GRAB_RADIUS);
            assertTrue(BodyInteractionScreen.adjustClothGrabRadius(-1.0) > BodyInteractionScreen.MIN_CLOTH_GRAB_RADIUS);
            assertEquals(BodyInteractionScreen.MAX_CLOTH_GRAB_RADIUS, BodyInteractionScreen.adjustClothGrabRadius(-100.0));

            float beforeClay = ClayHistoryPanel.defaultSphereRadius();
            assertEquals(beforeClay, ClayHistoryPanel.adjustSphereRadius(Double.NaN));
            float largerClay = ClayHistoryPanel.adjustSphereRadius(-1.0);
            assertTrue(largerClay > beforeClay || beforeClay == 0.40f);

            // J-curve ease-in: gentle initial response, accelerating smoothly to 1.0
            assertEquals(0.0f, BodyPinchGesture.applyJCurve(0.0f), 1e-6f);
            assertEquals(1.0f, BodyPinchGesture.applyJCurve(1.0f), 1e-6f);
            assertTrue(BodyPinchGesture.applyJCurve(0.25f) < 0.08f, "initial J-curve must stay gentle");
            assertTrue(BodyPinchGesture.applyJCurve(0.8f) > 0.55f);

            // Red mark J-curve: almost invisible early, deepens smoothly later
            assertEquals(0.0f, BodyPinchGesture.applyRedMarkJCurve(0.0f), 1e-6f);
            assertEquals(1.0f, BodyPinchGesture.applyRedMarkJCurve(1.0f), 1e-6f);
            assertTrue(BodyPinchGesture.applyRedMarkJCurve(0.20f) < 0.03f, "red mark must start very gently");
            assertTrue(BodyPinchGesture.applyRedMarkJCurve(0.85f) > 0.60f);
            assertEquals(0.05f, BodyPinchGesture.DEFAULT_SPAN_METERS, 1e-6f);
            assertEquals(0.15f, BodyPinchGesture.MAX_SPAN_METERS, 1e-6f);
            assertEquals(0.05f, BodyPinchGesture.computeExpandedSpan(0.05f, 0.0), 1e-6f);
            assertTrue(BodyPinchGesture.computeExpandedSpan(0.05f, 70.0) > 0.09f);
            assertEquals(0.15f, BodyPinchGesture.computeExpandedSpan(0.05f, 500.0), 1e-6f);
            assertEquals(0.005f, BodyInteractionScreen.MIN_TOUCH_SPHERE_RADIUS, 1e-6f);

            // Pinch preview span remembers both narrowing below 5 cm and widening above 5 cm until Alt is released
            var pinch = new BodyPinchGesture(null);
            assertEquals(0.05f, pinch.previewSpanMeters(), 1e-6f);
            pinch.beginSpanTest(100);
            pinch.drag(20); // upward -> widen above 5 cm
            float widened = pinch.previewSpanMeters();
            assertTrue(widened > 0.09f, "dragging up should widen preview span: " + widened);
            pinch.drag(170); // downward -> narrow below 5 cm
            float narrowed = pinch.previewSpanMeters();
            assertTrue(narrowed < 0.02f && narrowed >= 0.005f, "dragging down should narrow preview span below 5 cm: " + narrowed);
            pinch.release();
            assertEquals(narrowed, pinch.previewSpanMeters(), 1e-6f, "releasing left click keeps narrowed span");
            pinch.resetPreviewSpan();
            assertEquals(0.05f, pinch.previewSpanMeters(), 1e-6f, "releasing Alt resets preview span to 5 cm");

            // Twist attenuation by finger span: 100% at <= 5 cm, 55% at 10 cm, 10% at 15 cm
            assertEquals(1.0f, BodyPinchGesture.twistScaleForSpan(0.005f), 1e-6f);
            assertEquals(1.0f, BodyPinchGesture.twistScaleForSpan(0.05f), 1e-6f);
            assertEquals(0.55f, BodyPinchGesture.twistScaleForSpan(0.10f), 1e-5f);
            assertEquals(0.10f, BodyPinchGesture.twistScaleForSpan(0.15f), 1e-6f);

            // Skin material classifier for red pinch marks
            assertTrue(BodyPinchGesture.isSkinMaterial("顔"));
            assertTrue(BodyPinchGesture.isSkinMaterial("肌"));
            assertTrue(BodyPinchGesture.isSkinMaterial("BodySkin"));
            assertFalse(BodyPinchGesture.isSkinMaterial("目"));
            assertFalse(BodyPinchGesture.isSkinMaterial("スカート"));
            assertFalse(BodyPinchGesture.isSkinMaterial("髪"));

            // Noise-free PINCH_BLUSH style (7): live blanching preview + persistent fading release marks
            var entityId = java.util.UUID.randomUUID();
            var previewDecal = new com.shiroha.mmdskin.surface.Decal("顔", com.shiroha.mmdskin.surface.Decal.PINCH_BLUSH,
                    0, 15, 1, 0.2, 0.2, 0.2, 0xf26b76, 0.40, 1.0, 1, new float[]{0, 0, 1}, null, null, 0, null, null, 0, 0);
            com.shiroha.mmdskin.render.shader.SurfaceCanvasClient.setPinchPreview(entityId, "test_pinch_model", List.of(previewDecal));
            assertTrue(com.shiroha.mmdskin.render.shader.SurfaceCanvasClient.hasCanvas(entityId, "test_pinch_model"));
            assertEquals(4, com.shiroha.mmdskin.render.shader.SurfaceCanvasClient.flags(entityId, "test_pinch_model", "顔") & 4);
            com.shiroha.mmdskin.render.shader.SurfaceCanvasClient.setPinchPreview(entityId, "test_pinch_model", null);

            var releasedDecal = new com.shiroha.mmdskin.surface.Decal("顔", com.shiroha.mmdskin.surface.Decal.PINCH_BLUSH,
                    0, 15, 1, 0.2, 0.2, 0.2, 0xf26b76, 0.40, 0.0, 1, new float[]{0, 0, 1}, null, null, 0, null, null, 0, 0);
            com.shiroha.mmdskin.render.shader.SurfaceCanvasClient.addFadingPinchMarks(
                    entityId, "test_pinch_model", List.of(releasedDecal), 2500L, 12500L);
            assertTrue(com.shiroha.mmdskin.render.shader.SurfaceCanvasClient.hasCanvas(entityId, "test_pinch_model"));
            assertEquals(4, com.shiroha.mmdskin.render.shader.SurfaceCanvasClient.flags(entityId, "test_pinch_model", "顔") & 4);
            assertEquals(1, com.shiroha.mmdskin.render.shader.SurfaceCanvasClient.decals(entityId, "test_pinch_model", "顔").all().size());
        } finally {
            BodyInteractionScreen.setTouchSphereRadiusForTest(originalTouch);
            BodyInteractionScreen.setClothGrabRadiusForTest(originalCloth);
            var restore = new ClayHistoryPanel(List.of(), next -> true, () -> 0);
            restore.layout(150, 210, 30);
            restore.click(17 + (originalClay - 0.005f) / 0.395f * 136, 78);
            restore.release();
        }
    }
}
