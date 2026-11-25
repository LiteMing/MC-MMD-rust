package com.shiroha.mmdskin.render.shader;

import org.junit.jupiter.api.Test;

import static org.lwjgl.opengl.GL33C.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class ToonMultisampleTargetTest {
    @Test
    void choosesPackedDepthStencilFormatsAndCopiesStencil() {
        assertEquals(GL_DEPTH24_STENCIL8, ToonMultisampleTarget.depthFormat(24, GL_UNSIGNED_NORMALIZED, true, 8));
        assertEquals(GL_DEPTH32F_STENCIL8, ToonMultisampleTarget.depthFormat(32, GL_FLOAT, true, 8));
        assertEquals(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT | GL_STENCIL_BUFFER_BIT, ToonMultisampleTarget.blitMask(true));
        assertNotEquals(ToonMultisampleTarget.blitMask(false), ToonMultisampleTarget.blitMask(true));
    }

    @Test
    void retainsDepthOnlyFormatsAndRejectsUnsupportedStencilLayouts() {
        assertEquals(GL_DEPTH_COMPONENT16, ToonMultisampleTarget.depthFormat(16, GL_UNSIGNED_NORMALIZED, false, 0));
        assertEquals(GL_DEPTH_COMPONENT24, ToonMultisampleTarget.depthFormat(24, GL_UNSIGNED_NORMALIZED, false, 0));
        assertEquals(GL_DEPTH_COMPONENT32F, ToonMultisampleTarget.depthFormat(32, GL_FLOAT, false, 0));
        assertEquals(0, ToonMultisampleTarget.depthFormat(16, GL_UNSIGNED_NORMALIZED, true, 8));
        assertEquals(0, ToonMultisampleTarget.depthFormat(24, GL_UNSIGNED_NORMALIZED, true, 4));
    }
}
