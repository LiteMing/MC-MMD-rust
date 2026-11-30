package com.shiroha.mmdskin.render.shader;

import org.joml.Matrix4f;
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

    @Test
    void gpuAntiClippingAddsRoiPaddingEvenWhenOutlinesAreDisabled() {
        assertEquals(0f, ToonMultisampleTarget.antiClippingBoundsPadding(false, true, true, 0.09f), 1e-6f);
        assertEquals(0f, ToonMultisampleTarget.antiClippingBoundsPadding(true, false, false, 0.09f), 1e-6f);
        assertEquals(1.1f * 0.09f, ToonMultisampleTarget.antiClippingBoundsPadding(true, true, false, 0.09f), 1e-5f);
        assertEquals(1.1f * 0.09f + 0.55f,
                ToonMultisampleTarget.antiClippingBoundsPadding(true, true, true, 0.09f), 1e-5f);
    }

    @Test
    void gpuAntiClippingPaddingScalesWithOuterPlayerModelScaleInModelView() {
        float baseScale = 0.09f;
        float playerScale = 2.5f;
        Matrix4f scaledModelView = new Matrix4f()
                .translate(1.5f, -0.4f, -4.0f)
                .rotateY(0.7f)
                .scale(baseScale * playerScale);
        float effectiveScale = ToonMultisampleTarget.effectiveModelToViewScale(baseScale, scaledModelView);
        assertEquals(baseScale * playerScale, effectiveScale, 1e-5f);
        assertEquals(1.1f * baseScale * playerScale,
                ToonMultisampleTarget.antiClippingBoundsPadding(true, true, false, effectiveScale), 1e-5f);
        assertEquals(1.1f * baseScale * playerScale + 0.55f,
                ToonMultisampleTarget.antiClippingBoundsPadding(true, true, true, effectiveScale), 1e-5f);
        Matrix4f smallModelView = new Matrix4f().scale(0.045f);
        assertEquals(baseScale, ToonMultisampleTarget.effectiveModelToViewScale(baseScale, smallModelView), 1e-5f);
    }

    @Test
    void meshClothSimulationExpandsTerrainRoiPadding() {
        float fastPad = ToonMultisampleTarget.antiClippingBoundsPadding(true, true, true, false, 0.09f);
        float meshPad = ToonMultisampleTarget.antiClippingBoundsPadding(true, true, true, true, 0.09f);
        assertEquals(1.1f * 0.09f + 0.55f, fastPad, 1e-5f);
        assertEquals(1.1f * 0.09f + 0.85f, meshPad, 1e-5f);
    }
}
