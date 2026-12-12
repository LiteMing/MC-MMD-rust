package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import com.shiroha.mmdskin.render.shader.MorphSurface;
import com.shiroha.mmdskin.expression.ModelMorphCatalog.MorphEntry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.mockito.MockMakers;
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
        when(body.morphSurface(any())).thenReturn("model");
        when(body.knowsAltPolicy(1L)).thenReturn(true);
        when(body.allowsAlt(eq(1L), anyInt())).thenReturn(true);
        when(body.allowsSelectedDeformation()).thenReturn(true);
        var nativeFunc = mock(NativeFunc.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        float[] rows = new float[7 * 6];
        for (int i = 0; i < 7; i++) {
            rows[i * 6] = i;
            when(nativeFunc.GetMorphName(1L, i)).thenReturn("key" + i);
        }
        when(nativeFunc.GetTriangleMorphDragCandidates(1L, 0, 0, 1, 0, 0)).thenReturn(rows);
        var surface = new MorphSurface(1L, 0, new Vector3f(1, 0, 0), null, null);
        var hit = new ModelPartPicker.Hit(0, 0, null, surface);
        try (var bridge = mockStatic(NativeFunc.class); var picker = mockStatic(ModelPartPicker.class)) {
            bridge.when(NativeFunc::GetInst).thenReturn(nativeFunc);
            picker.when(() -> ModelPartPicker.requestMorph(eq(body), eq(1L), anyDouble(), anyDouble(), any()))
                    .thenAnswer(call -> {
                        call.<Consumer<ModelPartPicker.Hit>>getArgument(4).accept(hit);
                        return null;
                    });
            var drag = new MorphDragGesture(body);
            drag.press(1, "model", 240, 140, null);
            drag.move(240, 60);
            verify(body).previewMorph(0, 1f);
            assertTrue(drag.scroll(-1));
            verify(body).clearMorphPreview();
            drag.release(240, 60);
            verify(body, never()).commitMorph(anyString(), anyInt(), anyFloat(), anyFloat());

            drag.press(1, "model", 240, 140, null);
            drag.move(240, 60);
            assertTrue(drag.scroll(1));
            drag.move(240, 140);
            drag.release(240, 140);
            verify(body).commitMorph("key6", 6, 0f, 1f);
        }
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
