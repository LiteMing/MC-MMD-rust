package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.api.MorphEdit;
import com.shiroha.mmdskin.player.sync.MorphEditClient;
import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import com.shiroha.mmdskin.render.shader.MorphSurface;
import com.shiroha.mmdskin.ui.wheel.WheelGeometry;
import com.shiroha.mmdskin.expression.ModelMorphCatalog.MorphEntry;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class MorphDragGestureTest {
    @Test
    void discoveryParticlesHoldForOneAndAHalfSecondsAndFadeOverTheNextHalfSecond() {
        assertEquals(255, MorphDragGesture.guideAlpha(0));
        assertEquals(255, MorphDragGesture.guideAlpha(1500));
        assertEquals(127, MorphDragGesture.guideAlpha(1750));
        assertEquals(0, MorphDragGesture.guideAlpha(2000));
        assertEquals(0, MorphDragGesture.guideAlpha(8000));
    }

    @Test
    void singleMorphUsesRelativeVerticalTravelAndReachesBothEndpoints() {
        assertEquals(.5f, MorphDragGesture.singleWeight(.5f, 0));
        assertEquals(.5f, MorphDragGesture.singleWeight(.5f, 3));
        assertEquals(.75f, MorphDragGesture.singleWeight(.5f, 19));
        assertEquals(.25f, MorphDragGesture.singleWeight(.5f, -19));
        assertEquals(0f, MorphDragGesture.singleWeight(.5f, -150));
        assertEquals(1f, MorphDragGesture.singleWeight(.5f, 150));
    }

    @Test
    void wheelSectorsMatchTheirRenderedAnglesAndWeightUsesRadius() {
        var wheel = MorphWeightWheel.at(144, 120, 288, 240);
        double radius = (wheel.outer() + wheel.inner()) * .5;
        assertEquals(-1, wheel.choose(0, 0, 6));
        assertEquals(0, wheel.choose(0, -200, 6));
        for (int slot = 0; slot < 6; slot++) {
            double angle = Math.toRadians(MorphWeightWheel.startAngle(slot, 6) + 30);
            double x = radius * Math.cos(angle), y = radius * Math.sin(angle);
            assertEquals(slot, wheel.choose(x, y, 6));
            assertEquals(.5f, wheel.weight(x, y), 1e-5);
        }
        double gap = Math.toRadians(MorphWeightWheel.startAngle(0, 6) + .5);
        assertEquals(-1, wheel.choose(radius * Math.cos(gap), radius * Math.sin(gap), 6));
        assertEquals(0f, wheel.weight(0, wheel.inner()));
        assertEquals(1f, wheel.weight(wheel.outer(), 0));
        assertEquals(1f, wheel.weight(0, -150));
        assertEquals(2, MorphWeightWheel.pages(7));
    }

    @Test
    void oneDragCanSwitchItsSelectedMorphByDirectionAndKeepsSelectionAcrossSectorGaps() {
        var wheel = MorphWeightWheel.at(144, 120, 288, 240);
        double radius = (wheel.outer() + wheel.inner()) * .5;
        int selected = -1;

        double firstAngle = Math.toRadians(MorphWeightWheel.startAngle(0, 6) + 30);
        selected = MorphWeightWheel.retainSelection(selected,
                wheel.choose(radius * Math.cos(firstAngle), radius * Math.sin(firstAngle), 6), 6);
        assertEquals(0, selected);

        double nextAngle = Math.toRadians(MorphWeightWheel.startAngle(4, 6) + 30);
        selected = MorphWeightWheel.retainSelection(selected,
                wheel.choose(radius * Math.cos(nextAngle), radius * Math.sin(nextAngle), 6), 6);
        assertEquals(4, selected);

        double gapAngle = Math.toRadians(MorphWeightWheel.startAngle(4, 6) + .5);
        selected = MorphWeightWheel.retainSelection(selected,
                wheel.choose(radius * Math.cos(gapAngle), radius * Math.sin(gapAngle), 6), 6);
        assertEquals(4, selected);
    }

    @Test
    void aClickNearTheWindowEdgeCannotPreselectARepositionedWheel() {
        var wheel = MorphWeightWheel.at(2, 4, 225, 160);
        assertTrue(wheel.x() - wheel.outer() > 0);
        assertTrue(wheel.y() + wheel.outer() < 160);
        assertTrue(wheel.x() - wheel.outer() > 225 / 2);
        var left = MorphWeightWheel.at(223, 156, 225, 160);
        assertTrue(left.x() + left.outer() < 225 / 2);
        for (var side : List.of(wheel, left)) {
            assertEquals(-1, side.choose(0, 0, 4));
            assertEquals(-1, side.choose(5, 3, 4));
            assertEquals(0, side.choose(0, -side.outer(), 4));
            assertEquals(0, side.choose(0, side.outer(), 1));
        }
    }

    @Test
    void scrollingAfterPreviewClearsItAndRequiresAnotherDragToCommit() {
        var body = mock(BodyInteractionScreen.class);
        body.width = 480;
        body.height = 270;
        var hitPart = new MorphEdit.Surface("hat", "head", null, -1);
        when(body.morphSurface(any())).thenReturn(hitPart);
        var target = new MorphEditClient.Target(1, null, "model", MorphEditClient.Mode.LOCAL);
        when(body.knowsAltPolicy(1L)).thenReturn(true);
        when(body.allowsAlt(eq(1L), anyInt())).thenReturn(true);
        when(body.allowsSelectedDeformation()).thenReturn(true);
        float[] rows = new float[7 * 6];
        for (int i = 0; i < 7; i++) rows[i * 6] = i;
        var nativeFunc = new NativeFunc() {
            @Override public String GetMorphName(long model, int index) { return "key" + index; }
            @Override public float[] GetTriangleMorphDragCandidates(long model, int firstIndex, int material,
                                                                      float a, float b, float c) {
                return rows;
            }
        };
        var surface = new MorphSurface(1L, 0, new Vector3f(1, 0, 0), null, null);
        var hit = new ModelPartPicker.Hit(0, 0, null, surface);
        try (var bridge = mockStatic(NativeFunc.class); var picker = mockStatic(ModelPartPicker.class);
             var edits = mockStatic(MorphEditClient.class)) {
            edits.when(() -> MorphEditClient.target(1)).thenReturn(target);
            edits.when(() -> MorphEditClient.current(target)).thenReturn(true);
            edits.when(() -> MorphEditClient.weights(target)).thenReturn(Map.of());
            bridge.when(NativeFunc::GetInst).thenReturn(nativeFunc);
            picker.when(() -> ModelPartPicker.requestMorph(eq(body), eq(1L), anyDouble(), anyDouble(), any()))
                    .thenAnswer(call -> {
                        call.<Consumer<ModelPartPicker.Hit>>getArgument(4).accept(hit);
                        return null;
                    });
            var drag = new MorphDragGesture(body);
            drag.press(1, 240, 140);
            drag.move(240, 60);
            edits.verify(() -> MorphEditClient.preview(target, 0, 1f));
            assertTrue(drag.scroll(-1));
            edits.verify(() -> MorphEditClient.clearPreview(1));
            drag.release(240, 60);
            edits.verify(() -> MorphEditClient.submit(any(), anyMap(), anyMap(), any(), any()), never());

            drag.press(1, 240, 140);
            drag.move(240, 60);
            assertTrue(drag.scroll(1));
            drag.move(240, 140);
            drag.release(240, 140);
            edits.verify(() -> MorphEditClient.submit(eq(target), eq(Map.of("key6", 0f)), eq(Map.of("key6", 1f)), eq(hitPart), any()));

            // A large animated value on key0 must not outrank a manual edit from the second page.
            rows[1] = 1f;
            edits.when(() -> MorphEditClient.weights(target)).thenReturn(Map.of("key6", .4f));
            drag.press(1, 240, 140);
            drag.move(240, 100);
            edits.when(() -> MorphEditClient.weights(target)).thenReturn(Map.of("key6", .4f, "key2", .9f));
            drag.release(240, 60);
            edits.verify(() -> MorphEditClient.submit(eq(target), eq(Map.of("key6", .4f)), eq(Map.of("key6", 1f)), eq(hitPart), any()));
            drag.press(1, 240, 140);
            drag.release(240, 60);
            edits.verify(() -> MorphEditClient.submit(eq(target), eq(Map.of("key2", .9f)), eq(Map.of("key2", 1f)), eq(hitPart), any()));

            drag.press(1, 240, 140);
            drag.move(240, 60);
            edits.clearInvocations();
            when(body.allowsAlt(1L, 2)).thenReturn(false);
            drag.retryPermission(); // No further mouse movement after the server disabled this key.
            assertFalse(drag.active());
            edits.verify(() -> MorphEditClient.clearPreview(1));
            edits.verify(() -> MorphEditClient.submit(any(), anyMap(), anyMap(), any(), any()), never());
        }
    }

    @Test
    void selectedSectorKeepsTheCrosshairAtTheDragPointWithoutAnyRimArcs() {
        var wheel = new MorphWeightWheel(100, 100, 20, 70);
        var font = mock(Font.class);
        var graphics = mock(GuiGraphics.class);
        when(graphics.pose()).thenReturn(new PoseStack());
        try (var rings = mockStatic(WheelGeometry.class)) {
            for (int distance : new int[] {0, 20, 45, 70, 120}) {
                var top = new MorphWeightWheel.Sector("hat", wheel.weight(0, -distance));
                var bottom = new MorphWeightWheel.Sector("ribbon", 0);
                wheel.draw(graphics, font, List.of(top, bottom), 0, 0, 1, 0, -distance);
                int y = 100 - Math.min(70, distance);
                verify(graphics).fill(97, y, 104, y + 1, 0xffffffff);
                verify(graphics).fill(100, y - 3, 101, y + 4, 0xffffffff);
                clearInvocations(graphics);
                rings.verify(() -> WheelGeometry.drawRing(eq(graphics), eq(100f), eq(100f), eq(0f),
                        eq(19f), eq(0f), eq(360f), anyInt()));
                rings.verify(() -> WheelGeometry.drawRing(eq(graphics), eq(100f), eq(100f), anyFloat(),
                        anyFloat(), anyFloat(), eq(177f), anyInt()), times(distance == 45 ? 3 : 2));
                rings.verifyNoMoreInteractions();
                rings.clearInvocations();
            }
        }
    }

    @Test
    void progressFillsTheFullSectorFromTheInsideOutAtTheDragRadius() {
        var wheel = new MorphWeightWheel(100, 100, 20, 70);
        try (var rings = mockStatic(WheelGeometry.class)) {
            for (int step = 0; step <= 4; step++) {
                float radius = 20 + 12.5f * step;
                var sector = new MorphWeightWheel.Sector("hat", wheel.weight(0, -radius));
                wheel.drawSector(null, sector, -118.5f, 57);
                if (step > 0) rings.verify(() -> WheelGeometry.drawRing(null, 100, 100,
                        20, radius, -118.5f, 57, sector.fill()));
                if (step < 4) rings.verify(() -> WheelGeometry.drawRing(null, 100, 100,
                        radius, 70, -118.5f, 57, sector.remaining()));
                rings.verifyNoMoreInteractions();
                rings.clearInvocations();
            }
        }
    }

    @Test
    void everySectorHasClampedProgressAndItsOwnValueAndColor() {
        var blue = new MorphWeightWheel.Sector("A", -.3f);
        var mid = new MorphWeightWheel.Sector("B", .524f);
        var gold = new MorphWeightWheel.Sector("C", 2f);
        assertEquals("0%", blue.percent());
        assertEquals("52%", mid.percent());
        assertEquals("100%", gold.percent());
        assertEquals(blue.fill(), new MorphWeightWheel.Sector("bad", Float.NaN).fill());
        assertTrue((blue.fill() & 255) > (blue.fill() >> 16 & 255));
        assertTrue((gold.fill() >> 16 & 255) > (gold.fill() & 255));
        assertNotEquals(mid.fill(), blue.fill());
        assertNotEquals(gold.fill(), mid.fill());
        assertNotEquals(blue.ink(), gold.ink());
        for (int i = 0; i <= 100; i++) {
            var sector = new MorphWeightWheel.Sector("key", i * .01f);
            for (int rgb : new int[] {sector.fill(), sector.remaining()}) {
                double light = .2126 * linear(rgb >> 16) + .7152 * linear(rgb >> 8) + .0722 * linear(rgb);
                double contrast = sector.ink() == 0xffffffff ? 1.05 / (light + .05) : (light + .05) / .05;
                assertTrue(contrast >= 4.5, sector.percent());
            }
        }
    }

    private static double linear(int channel) {
        double v = (channel & 255) / 255d;
        return v <= .04045 ? v / 12.92 : Math.pow((v + .055) / 1.055, 2.4);
    }

    @Test
    void nonDefaultFilterIntersectsPartAndNameAndTracksReset() {
        var a = new MorphEntry(0, "Ribbon Left", "", List.of());
        var b = new MorphEntry(1, "Ribbon Right", "", List.of());
        var c = new MorphEntry(2, "Hat", "", List.of());
        var all = List.of(a,b,c);
        var weights = Map.of("Ribbon Left", .33f, "Hat", 1f);
        assertEquals(List.of(a,c), ModelMorphPanel.matching(all, null, weights, true, ""));
        assertEquals(List.of(a), ModelMorphPanel.matching(all, Set.of(0,1), weights, true, "ribbon"));
        assertEquals(List.of(b), ModelMorphPanel.matching(all, Set.of(1), weights, false, "right"));
        assertTrue(ModelMorphPanel.matching(all, null, Map.of(), true, "").isEmpty());
    }
}
