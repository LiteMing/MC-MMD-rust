package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.expression.ModelMorphCatalog;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/** Committed shape-key overrides in this editing session, including grouped slider resets. */
public final class MorphEditHistory {
    record Edit(String model, long handle, Map<String, Float> before, Map<String, Float> after) {}
    @FunctionalInterface
    interface Writer {
        void apply(Edit edit, Map<String, Float> weights) throws IOException;
    }

    private final ArrayDeque<Edit> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();

    void record(String model, long handle, Map<String, Float> original, Map<String, Float> values) {
        var before = new HashMap<String, Float>();
        var after = new HashMap<String, Float>();
        for (String key : original.keySet()) {
            float a = original.get(key), b = values.getOrDefault(key, 0f);
            if (a != b) { before.put(key, a); after.put(key, b); }
        }
        if (before.isEmpty()) return;
        undo.push(new Edit(model, handle, Map.copyOf(before), Map.copyOf(after)));
        if (undo.size() > 64) undo.removeLast();
        redo.clear();
    }

    void clear() { undo.clear(); redo.clear(); }

    Edit replay(boolean forward, Writer writer) throws IOException {
        var source = forward ? redo : undo;
        var edit = source.peek();
        if (edit != null) {
            writer.apply(edit, forward ? edit.after : edit.before);
            source.pop();
            (forward ? undo : redo).push(edit);
        }
        return edit;
    }

    static void restore(Edit edit, Map<String, Float> weights, String currentModel, long currentHandle) throws IOException {
        ModelConfigManager.saveMorphWeights(edit.model, weights);
        long handle = edit.model.equals(currentModel) ? currentHandle : edit.handle;
        var models = ClientRenderRuntime.get().modelDiagnostics().loadedModels();
        boolean targetLoaded = models.stream().anyMatch(m -> m.modelInstance().getModelHandle() == handle);
        for (var model : models) {
            long live = model.modelInstance().getModelHandle();
            if (live == 0 || (targetLoaded ? live != handle : !edit.model.equals(model.modelName()))) continue;
            for (var entry : ModelMorphCatalog.getOrCreate(live).entries()) {
                Float weight = weights.get(entry.originalName());
                if (weight != null) NativeFunc.GetInst().SetModelMorphOverride(live, entry.index(), weight);
            }
        }
    }
}
