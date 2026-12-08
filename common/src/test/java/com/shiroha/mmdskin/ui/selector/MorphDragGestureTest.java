package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.expression.ModelMorphCatalog.MorphEntry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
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
        assertEquals(-1, wheel.choose(144, 120, 144, 120, 6));
        assertEquals(0, wheel.choose(144, 120 - 200, 144, 120, 6));
        for (int slot = 0; slot < 6; slot++) {
            double angle = Math.toRadians(MorphWeightWheel.startAngle(slot, 6) + 30);
            double x = wheel.x() + radius * Math.cos(angle), y = wheel.y() + radius * Math.sin(angle);
            assertEquals(slot, wheel.choose(x, y, 144, 120, 6));
            assertEquals(.5f, wheel.weight(x, y), 1e-5);
        }
        double gap = Math.toRadians(MorphWeightWheel.startAngle(0, 6) + .5);
        assertEquals(-1, wheel.choose(wheel.x() + radius * Math.cos(gap), wheel.y() + radius * Math.sin(gap), 144, 120, 6));
        assertEquals(0f, wheel.weight(wheel.x(), wheel.y() + wheel.inner()));
        assertEquals(1f, wheel.weight(wheel.x() + wheel.outer(), wheel.y()));
        assertEquals(1f, wheel.weight(wheel.x(), wheel.y() - 150));
        assertEquals(2, MorphWeightWheel.pages(7));
    }

    @Test
    void oneDragCanSwitchItsSelectedMorphByDirectionAndKeepsSelectionAcrossSectorGaps() {
        var wheel = MorphWeightWheel.at(144, 120, 288, 240);
        double radius = (wheel.outer() + wheel.inner()) * .5;
        int selected = -1;

        double firstAngle = Math.toRadians(MorphWeightWheel.startAngle(0, 6) + 30);
        selected = MorphWeightWheel.retainSelection(selected,
                wheel.choose(wheel.x() + radius * Math.cos(firstAngle), wheel.y() + radius * Math.sin(firstAngle),
                        144, 120, 6), 6);
        assertEquals(0, selected);

        double nextAngle = Math.toRadians(MorphWeightWheel.startAngle(4, 6) + 30);
        selected = MorphWeightWheel.retainSelection(selected,
                wheel.choose(wheel.x() + radius * Math.cos(nextAngle), wheel.y() + radius * Math.sin(nextAngle),
                        144, 120, 6), 6);
        assertEquals(4, selected);

        double gapAngle = Math.toRadians(MorphWeightWheel.startAngle(4, 6) + .5);
        selected = MorphWeightWheel.retainSelection(selected,
                wheel.choose(wheel.x() + radius * Math.cos(gapAngle), wheel.y() + radius * Math.sin(gapAngle),
                        144, 120, 6), 6);
        assertEquals(4, selected);
    }

    @Test
    void aClickNearTheWindowEdgeCannotPreselectARepositionedWheel() {
        var wheel = MorphWeightWheel.at(2, 4, 225, 160);
        assertTrue(wheel.x() - wheel.outer() > 0);
        assertTrue(wheel.y() + wheel.outer() < 160);
        assertEquals(-1, wheel.choose(2, 4, 2, 4, 4));
        assertEquals(-1, wheel.choose(7, 7, 2, 4, 4));
        assertEquals(0, wheel.choose(wheel.x(), wheel.y() - wheel.outer(), 2, 4, 4));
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
