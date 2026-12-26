package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.api.MorphEdit;
import com.shiroha.mmdskin.player.sync.MorphEditClient;
import com.shiroha.mmdskin.player.sync.MorphEditClient.Target;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/** The editor only moves the undo cursor after the authority has confirmed the change. */
public final class MorphEditHistory {
    record Edit(Target target, Map<String, Float> before, Map<String, Float> after) {}
    private final ArrayDeque<Edit> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private int generation;

    void submit(Target target, Map<String, Float> original, Map<String, Float> updates, MorphEdit.Surface hit) {
        int expected = generation;
        var before = Map.copyOf(original);
        MorphEditClient.submit(target, before, updates, hit, values -> {
            if (generation == expected) record(target, before, values);
        });
    }

    void record(Target target, Map<String, Float> original, Map<String, Float> values) {
        var before = new HashMap<String, Float>();
        var after = new HashMap<String, Float>();
        for (String key : original.keySet()) {
            float a = original.get(key), b = values.getOrDefault(key, 0f);
            if (a != b) { before.put(key, a); after.put(key, b); }
        }
        if (before.isEmpty()) return;
        undo.push(new Edit(target, Map.copyOf(before), Map.copyOf(after)));
        if (undo.size() > 64) undo.removeLast();
        redo.clear();
    }

    void clear() { generation++; undo.clear(); redo.clear(); }

    void replay(boolean forward, long currentHandle, Consumer<Edit> done) {
        var source = forward ? redo : undo;
        var edit = source.peek();
        if (edit == null || currentHandle != 0 && currentHandle != edit.target.handle()) return;
        var previous = forward ? edit.before : edit.after;
        var desired = forward ? edit.after : edit.before;
        // A script or another editor changed one of these keys. Do not overwrite it or silently undo the next edit.
        if (MorphEditClient.stale(edit.target, previous)) {
            source.pop();
            return;
        }
        MorphEditClient.submit(edit.target, previous, desired, null, values -> {
            if (source.peek() != edit) return;
            if (desired.entrySet().stream().anyMatch(e -> !values.getOrDefault(e.getKey(), 0f).equals(e.getValue()))) return;
            source.pop();
            (forward ? undo : redo).push(edit);
            done.accept(edit);
        });
    }
}
