package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.config.ModelConfigData.ClayStroke;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ClayHistoryPanelTest {
    @Test
    void separateSlidersCaptureTheMouseAndKeepSavedBrushDimensions() {
        List<ClayStroke> saved = new ArrayList<>();
        var panel = new ClayHistoryPanel(List.of(), next -> { saved.clear(); saved.addAll(next); return true; }, () -> 0);
        panel.layout(150, 210, 30);
        float patch = panel.patchRadius(), ball = panel.sphereRadius();
        try {
            assertFalse(panel.stretch());
            assertFalse(panel.drag(110, 80));
            assertTrue(panel.click(60, 58));
            assertTrue(panel.drag(400, 400));
            assertTrue(panel.release());
            assertEquals(0.4f, panel.patchRadius());
            assertEquals(ball, panel.sphereRadius());
            assertTrue(panel.click(60, 78));
            assertTrue(panel.drag(0, -100));
            assertTrue(panel.release());
            assertEquals(0.01f, panel.sphereRadius());
            assertEquals(0.4f, panel.patchRadius());
            assertEquals(0, panel.arrangementFlags());
            assertTrue(panel.click(120, 36));
            var stroke = new ClayStroke("袖", 0, 1, 0, 1, panel.arrangementFlags(),
                    panel.patchRadius(), panel.sphereRadius(), 0, 0, 0);
            panel.add(stroke);
            assertTrue(panel.click(50, 36));
            assertTrue(panel.stretch());
            assertEquals(ClayStroke.COLLISION, saved.get(0).flags());
            assertEquals(0.01f, saved.get(0).brush().sphereRadius());
        } finally {
            panel.click(17 + (patch - 0.01f) / 0.39f * 136, 58);
            panel.release();
            panel.click(17 + (ball - 0.01f) / 0.39f * 136, 78);
            panel.release();
        }
    }
}
