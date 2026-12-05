package com.shiroha.mmdskin.ui.selector;

import com.google.gson.Gson;
import com.shiroha.mmdskin.config.ConfigData;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TouchModelFadeTest {
    @Test void changingBetweenOtherTargetsDoesNotRestartTheHalfSecondFade() {
        var fade = new BodyInteractionScreen.LocalModelFade();
        var self = UUID.randomUUID();
        fade.select(self, self, 100);
        assertEquals(1f, fade.opacity(900));
        fade.select(UUID.randomUUID(), self, 1000);
        assertEquals(1f, fade.opacity(1000));
        fade.select(UUID.randomUUID(), self, 1250);
        assertEquals(0.5f, fade.opacity(1250));
        assertEquals(0f, fade.opacity(1500));
        assertEquals(0f, fade.opacity(3000));
        fade.select(self, self, 3001);
        assertEquals(1f, fade.opacity(3001));
        fade.select(UUID.randomUUID(), self, 3100);
        assertEquals(1f, fade.opacity(3100));
    }

    @Test void oldConfigEnablesTouchFadeAndAnExplicitOptOutSurvivesLoading() {
        var gson = new Gson();
        assertTrue(gson.fromJson("{}", ConfigData.class).hideOwnModelWhenTouchingOthers);
        assertFalse(gson.fromJson("{\"hideOwnModelWhenTouchingOthers\":false}", ConfigData.class).hideOwnModelWhenTouchingOthers);
    }
}
