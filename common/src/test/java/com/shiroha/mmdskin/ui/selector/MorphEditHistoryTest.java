package com.shiroha.mmdskin.ui.selector;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MorphEditHistoryTest {
    @Test
    void groupedResetRestoresOriginalWeightsInOneStepAndPreservesOtherKeys() throws IOException {
        var history = new MorphEditHistory();
        var weights = new HashMap<>(Map.of("hat", .5f, "ribbon", 1f, "other", .8f));
        history.record("model", 77, Map.copyOf(weights), Map.of("other", .8f));
        MorphEditHistory.Writer write = (edit, values) -> {
            assertEquals(77L, edit.handle());
            assertFalse(values.containsKey("other"));
            weights.putAll(values);
        };
        assertNotNull(history.replay(false, write));
        assertEquals(.5f, weights.get("hat"));
        assertEquals(1f, weights.get("ribbon"));
        assertNull(history.replay(false, write));
        assertNotNull(history.replay(true, write));
        assertEquals(0f, weights.get("hat"));
        assertEquals(0f, weights.get("ribbon"));
    }

    @Test
    void failedWriteAndNoOpPreserveHistoryAndANewEditBranches() throws IOException {
        var history = new MorphEditHistory();
        history.record("a", 1, Map.of("hat", .2f), Map.of("hat", .7f));
        assertThrows(IOException.class, () -> history.replay(false, (e,w) -> { throw new IOException(); }));
        var edit = history.replay(false, (e,w) -> assertEquals(.2f,w.get("hat")));
        history.record("a", 1, Map.of("hat", .2f), Map.of("hat", .2f));
        assertEquals(edit, history.replay(true, (e,w) -> assertEquals(.7f,w.get("hat"))));
        history.replay(false, (e,w) -> {});
        history.record("b", 2, Map.of("bow", 0f), Map.of("bow", .4f));
        assertNull(history.replay(true, (e,w) -> fail()));
        assertEquals("b", history.replay(false, (e,w) -> assertEquals(0f,w.get("bow"))).model());
    }
}
