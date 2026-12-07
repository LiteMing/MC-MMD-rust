package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.expression.ModelMorphCatalog.MorphEntry;
import com.shiroha.mmdskin.ui.selector.MorphDragGesture.Direction;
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
    void picksOnlyFeasibleDirectionsAndPrefersLocalKeyOnOverlap() {
        var show = new Direction(165, 1, 0, 35, 228);
        var group = new Direction(207, 0, 0, 35, 160);
        var edge = new Direction(168, 0, 0, 35, 138);
        var sideways = new Direction(166, 0, 30, 0, 10);
        var options = List.of(show, group, edge, sideways);
        assertNull(MorphDragGesture.choose(options, 0, 2));
        assertEquals(edge, MorphDragGesture.choose(options, 0, 10));
        assertEquals(show, MorphDragGesture.choose(options, 0, -10));
        assertEquals(sideways, MorphDragGesture.choose(options, 12, 0));
        assertNull(MorphDragGesture.choose(options, -12, 0));
    }

    @Test
    void dragIsRelativeToStartingWeightAndCanReverseWithoutSwitchingKeys() {
        var key = new Direction(177, 0.5f, 0, -60, 2);
        assertEquals(0.75f, key.weight(0, -15));
        assertEquals(0.25f, key.weight(0, 15));
        assertEquals(0.5f, key.weight(30, 0));
        assertEquals(0f, key.weight(0, 150));
        assertEquals(1f, key.weight(0, -150));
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
