package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.player.sync.MorphEditClient;
import com.shiroha.mmdskin.player.sync.MorphEditClient.Target;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MorphEditHistoryTest {
    private final Target target = new Target(77, null, "model", MorphEditClient.Mode.LOCAL);
    private Consumer<Map<String, Float>> receipt;

    @Test
    void groupedResetRestoresOriginalWeightsInOneStepAndPreservesOtherKeys() {
        var history = new MorphEditHistory();
        var weights = new HashMap<>(Map.of("hat", .5f, "ribbon", 1f, "other", .8f));
        history.record(target, Map.copyOf(weights), Map.of("other", .8f));
        weights.keySet().removeAll(java.util.List.of("hat", "ribbon"));
        try (var edits = mockStatic(MorphEditClient.class)) {
            edits.when(() -> MorphEditClient.submit(eq(target), anyMap(), anyMap(), isNull(), any())).thenAnswer(call -> {
                var changes = call.<Map<String,Float>>getArgument(2);
                assertFalse(changes.containsKey("other"));
                weights.putAll(changes);
                call.<Consumer<Map<String,Float>>>getArgument(4).accept(weights);
                return null;
            });
            history.replay(false, 78, edit -> fail());
            edits.verifyNoInteractions();
            history.replay(false, 77, edit -> assertEquals(77L, edit.target().handle()));
            assertEquals(.5f, weights.get("hat"));
            assertEquals(1f, weights.get("ribbon"));
            history.replay(false, 77, edit -> fail());
            history.replay(true, 77, edit -> assertEquals(target, edit.target()));
            assertEquals(0f, weights.get("hat"));
            assertEquals(0f, weights.get("ribbon"));
        }
    }

    @Test
    void failedWriteAndNoOpPreserveHistoryAndANewEditBranches() {
        var history = new MorphEditHistory();
        history.record(target, Map.of("hat", .2f), Map.of("hat", .7f));
        try (var edits = mockStatic(MorphEditClient.class)) {
            edits.when(() -> MorphEditClient.submit(eq(target), anyMap(), anyMap(), isNull(), any())).thenAnswer(call -> {
                receipt = call.getArgument(4);
                return null;
            });
            history.replay(false, 77, edit -> fail());
            assertNotNull(receipt);
            history.replay(true, 77, edit -> fail());
            history.replay(false, 77, edit -> assertEquals(.2f, edit.before().get("hat")));
            receipt.accept(Map.of("hat", .2f));
            history.record(target, Map.of("hat", .2f), Map.of("hat", .2f));
            history.replay(true, 77, edit -> assertEquals(.7f, edit.after().get("hat")));
            receipt.accept(Map.of("hat", .7f));
            history.replay(false, 77, edit -> {});
            receipt.accept(Map.of("hat", .2f));
            history.record(target, Map.of("bow", 0f), Map.of("bow", .4f));
            history.replay(true, 77, edit -> fail());
            history.replay(false, 77, edit -> assertEquals(0f, edit.before().get("bow")));
            receipt.accept(Map.of());
        }
    }

    @Test
    void staleHistoryDoesNotOverwriteAnExternalEditOrBlockAnOlderIndependentChange() {
        var history = new MorphEditHistory();
        history.record(target, Map.of("hat", 0f), Map.of("hat", .4f));
        history.record(target, Map.of("bow", 0f), Map.of("bow", .7f));
        try (var edits = mockStatic(MorphEditClient.class)) {
            edits.when(() -> MorphEditClient.stale(target, Map.of("bow", .7f))).thenReturn(true);
            history.replay(false, 77, edit -> fail());
            edits.verify(() -> MorphEditClient.submit(any(), anyMap(), anyMap(), isNull(), any()), never());
            history.replay(false, 77, edit -> {});
            edits.verify(() -> MorphEditClient.submit(eq(target), eq(Map.of("hat", .4f)),
                    eq(Map.of("hat", 0f)), isNull(), any()));
        }
    }

    @Test
    void lateReceiptCannotRecreateHistoryAfterSwitchingModel() {
        var history = new MorphEditHistory();
        try (var edits = mockStatic(MorphEditClient.class)) {
            edits.when(() -> MorphEditClient.submit(eq(target), anyMap(), anyMap(), isNull(), any())).thenAnswer(call -> {
                receipt = call.getArgument(4);
                return null;
            });
            history.submit(target, Map.of("hat", 0f), Map.of("hat", .42f), null);
            history.clear();
            receipt.accept(Map.of("hat", .42f));
            edits.clearInvocations();
            history.replay(false, 77, edit -> fail());
            edits.verifyNoInteractions();
        }
    }
}
