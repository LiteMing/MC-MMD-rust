package com.shiroha.mmdskin.player.animation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GaitMatcherTest {
    @Test
    void matchesSidewaysAndBackwardTrajectories() {
        assertEquals("gaitWalkEast", GaitMatcher.match(.2, 0, .2, 0, .2, .33f, null, "gaitWalk").key());
        assertEquals("gaitRunSouthWest", GaitMatcher.match(-.2, -.2, -.2, -.2, .28, .67f, null, "gaitRun").key());
    }

    @Test
    void keepsMatchingFootPhaseWhenChangingDirection() {
        var match = GaitMatcher.match(-.2, 0, -.2, 0, .2, .48f, "gaitWalkNorth", "gaitWalk");
        assertEquals("gaitWalkWest", match.key());
        assertTrue(Math.abs(match.phase() - .48) < .14);
        assertEquals(1, match.speed(), .02f);
    }
}
