package com.shiroha.mmdskin.render.pipeline;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelMorphPreviewTest {
    @Test
    void releasingAnOwnerRevealsTheOtherOwnerAndThenClearsTheFrame() {
        var preview = new ModelMorphPreview.Preview();
        preview.set("mouth", .4f, "first");
        preview.set("mouth", 0f, "second");
        preview.set("blink", .2f, "third");
        assertArrayEquals(new String[]{"mouth", "blink"}, preview.frame().names());
        assertArrayEquals(new float[]{0f, .2f}, preview.frame().weights());

        assertFalse(preview.release("unknown"));
        assertTrue(preview.release("second"));
        assertArrayEquals(new float[]{.4f, .2f}, preview.frame().weights());
        assertTrue(preview.release("first"));
        assertArrayEquals(new String[]{"blink"}, preview.frame().names());
        assertTrue(preview.release("third"));
        assertSame(ModelMorphPreview.EMPTY, preview.frame());
    }

    @Test
    void aRepeatedRequestCanTakePrecedenceWithoutResendingUnchangedFrames() {
        var preview = new ModelMorphPreview.Preview();
        preview.set("mouth", .4f, "first");
        var announced = preview.frame();
        preview.set("mouth", .4f, "first");
        assertSame(announced, preview.frame());
        preview.set("mouth", .6f, "second");
        preview.set("mouth", .4f, "first");
        assertArrayEquals(new float[]{.4f}, preview.frame().weights());
        preview.release("first");
        assertArrayEquals(new float[]{.6f}, preview.frame().weights());
    }
}
