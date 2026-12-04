package com.shiroha.mmdskin.render.shader;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelPartPickerTest {
    @Test void overlappingActorsChooseVisibleSkinByDepthInEitherDrawOrder() {
        var near = new ModelPartPicker.Hit(0, 12, null, new MorphSurface(101, 0.9f, null, null, null));
        var far = new ModelPartPicker.Hit(0, 12, null, new MorphSurface(102, 2.4f, null, null, null));
        assertSame(near, ModelPartPicker.frontmost(far, near));
        assertSame(near, ModelPartPicker.frontmost(near, far));
        assertSame(far, ModelPartPicker.frontmost(null, far));
        assertSame(near, ModelPartPicker.frontmost(near, null));
        assertNull(ModelPartPicker.frontmost(null, new ModelPartPicker.Hit(0, 12, null, null)));
    }
}
