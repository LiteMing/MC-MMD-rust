package com.shiroha.mmdskin.ui.selector;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BodyInteractionContactAttemptTest {
    @Test
    void deniedTargetCannotReenterDuringTheSamePressButCanBeTriedAfterRepress() {
        var attempt = new BodyInteractionScreen.ContactAttempt();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        attempt.begin();
        attempt.hit(first);
        attempt.block(first);
        attempt.leaveSurface();
        attempt.hit(second);
        assertFalse(attempt.blocked(second));
        assertTrue(attempt.blocked(first));
        attempt.begin();
        attempt.hit(first);
        assertFalse(attempt.blocked(first));
    }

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

    @Test
    void heldKeyCannotCloseAfterOpeningOrReopenAfterClosing() {
        var hotkey = new BodyInteractionScreen.HotkeyPress();
        assertTrue(hotkey.poll(true, true));
        assertFalse(hotkey.press());
        hotkey.release();

        assertTrue(hotkey.press());
        assertFalse(hotkey.press());
        assertFalse(hotkey.poll(true, true));
        assertFalse(hotkey.poll(true, false));
        assertTrue(hotkey.poll(true, true));
    }

    @Test
    void sharedMouseClickCanArriveOnEitherMappingAndDrainsBothBeforeTheNextTick() {
        var hotkey = new BodyInteractionScreen.HotkeyPress();
        for (int[] queued : new int[][]{{1, 0}, {0, 1}, {2, 2}}) {
            var touch = new AtomicInteger(queued[0]);
            var pick = new AtomicInteger(queued[1]);
            assertTrue(hotkey.pollShared(() -> touch.getAndDecrement() > 0, () -> pick.getAndDecrement() > 0, true));
            assertTrue(touch.get() <= 0);
            assertTrue(pick.get() <= 0);
            assertFalse(hotkey.press());
            assertFalse(hotkey.pollShared(() -> touch.getAndDecrement() > 0, () -> pick.getAndDecrement() > 0, false));
        }
    }

    @Test
    void quickOpeningTapLeavesTheNextScreenPressAvailable() {
        var hotkey = new BodyInteractionScreen.HotkeyPress();
        assertTrue(hotkey.poll(true, false));
        assertTrue(hotkey.press());
    }
}
