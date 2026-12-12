package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.config.ConfigData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorldKeyLightTest {
    @Test void lightIsOptionalAndFadesAtTheHorizonAndUnderCover() {
        assertFalse(new ConfigData().toonWorldKeyLightEnabled);
        float noon = ToonRenderHelper.skyWeight(1, 15, 0);
        float moon = ToonRenderHelper.skyWeight(-1, 15, 0);
        assertTrue(noon > moon && moon > 0);
        assertEquals(0, ToonRenderHelper.skyWeight(0, 15, 0));
        assertEquals(0, ToonRenderHelper.skyWeight(1, 7, 0));
        assertTrue(ToonRenderHelper.skyWeight(1, 12, 0) < noon);
        assertTrue(ToonRenderHelper.skyWeight(1, 15, 1) < noon);
    }
}
