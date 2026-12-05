package com.shiroha.mmdskin.ui.selector;

import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class BodyInteractionContactAttemptTest {
    @Test
    void waitingForPermissionAndRepeatedMissesKeepTheAttemptUntilSurfaceReentry() {
        var attempt = new BodyInteractionScreen.ContactAttempt();
        UUID target = UUID.randomUUID();
        attempt.begin();
        attempt.leaveSurface();
        attempt.leaveSurface();
        long first = attempt.hit(target);
        assertEquals(first, attempt.hit(target));
        assertEquals(first, attempt.hit(target));

        attempt.leaveSurface();
        attempt.leaveSurface();
        long reentry = attempt.hit(target);
        assertNotEquals(first, reentry);
        assertEquals(reentry, attempt.hit(target));
    }

    @Test
    void targetChangesAndNewGesturesUseFreshAttemptsAcrossScreens() {
        var attempt = new BodyInteractionScreen.ContactAttempt();
        UUID firstTarget = UUID.randomUUID();
        UUID secondTarget = UUID.randomUUID();
        attempt.begin();
        long first = attempt.hit(firstTarget);
        long switched = attempt.hit(secondTarget);
        assertNotEquals(first, switched);
        assertEquals(switched, attempt.hit(secondTarget));
        long returned = attempt.hit(firstTarget);
        assertNotEquals(switched, returned);
        assertNotEquals(first, returned);

        attempt.begin();
        long nextGesture = attempt.hit(firstTarget);
        assertNotEquals(returned, nextGesture);
        var nextScreen = new BodyInteractionScreen.ContactAttempt();
        nextScreen.begin();
        assertNotEquals(nextGesture, nextScreen.hit(firstTarget));
    }
}
