package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/** One visible surface and one weight per press. Shared by the editor and the stage. */
public final class MorphDragGesture {
    private static final String LANG = "gui.mmdskin.model_morph.";
    private final Screen owner;
    private final List<Direction> candidates = new ArrayList<>();
    private boolean active, pending, released;
    private double startX, startY, x, y;
    private long handle;
    private String modelName, key;
    private Direction selected;
    private float value, previousOverride;
    private Component feedback;
    private BiConsumer<String, Float> onCommit;

    public MorphDragGesture(Screen owner) { this.owner = owner; }
    public boolean active() { return active; }

    public void press(long model, String configName, double x, double y, BiConsumer<String, Float> onCommit) {
        cancel();
        ModelPartPicker.cancel(owner);
        active = pending = true;
        this.onCommit = onCommit;
        startX = this.x = x;
        startY = this.y = y;
        modelName = configName;
        ModelPartPicker.requestMorph(owner, model, x, y, this::picked);
    }

    private void picked(ModelPartPicker.Hit hit) {
        if (!active || !pending) return;
        pending = false;
        if (hit != null && hit.surface() != null) {
            var surface = hit.surface();
            handle = surface.model();
            if (modelName == null) {
                modelName = ClientRenderRuntime.get().modelDiagnostics().loadedModels().stream()
                        .filter(m -> m.modelInstance().getModelHandle() == handle)
                        .map(m -> m.modelName()).findFirst().orElse(null);
            }
            var b = surface.barycentric();
            var rows = NativeFunc.GetInst().GetTriangleMorphDragCandidates(handle, hit.firstIndex(), hit.material(), b.x, b.y, b.z);
            if (modelName != null && rows != null) {
                for (int i = 0; i + 5 < rows.length; i += 6) {
                    var d = surface.screenTangent(rows[i+2], rows[i+3], rows[i+4], owner.width, owner.height);
                    if (d.isFinite() && d.length() >= 0.5f) {
                        candidates.add(new Direction((int)rows[i], rows[i+1], d.x, d.y, rows[i+5]));
                    }
                }
            }
        }
        feedback = Component.translatable(LANG + (candidates.isEmpty() ? "drag_empty" : "drag_direction"));
        move(x, y);
        if (released) finish();
    }

    record Direction(int index, float start, float dx, float dy, float extent) {
        double length() { return Math.hypot(dx, dy); }
        double along(double x, double y) { return (x * dx + y * dy) / length(); }
        float weight(double x, double y) {
            // Keep very small projected movements controllable with a mouse.
            return Mth.clamp((float)(start + along(x, y) / Math.max(32, length())), 0, 1);
        }
    }

    static Direction choose(List<Direction> options, double x, double y) {
        double distance = Math.hypot(x, y);
        if (distance < 3) return null;
        Direction best = null;
        double max = 0;
        for (var option : options) {
            double along = option.along(x, y);
            if (along > 0 ? option.start >= 1 : option.start <= 0) continue;
            max = Math.max(max, Math.abs(along) / distance);
        }
        if (max < 0.6) return null;
        for (var option : options) {
            double along = option.along(x, y);
            if (along > 0 ? option.start >= 1 : option.start <= 0) continue;
            double fit = Math.abs(along) / distance;
            if (fit < Math.max(0.6, max - 0.015)) continue;
            if (best == null || option.extent < best.extent || option.extent == best.extent
                    && Math.abs(along) > Math.abs(best.along(x, y))) best = option;
        }
        return best;
    }

    public void move(double x, double y) {
        this.x = x;
        this.y = y;
        if (!active || pending) return;
        double dx = x - startX, dy = y - startY;
        if (selected == null) {
            selected = choose(candidates, dx, dy);
            if (selected == null) return;
            key = NativeFunc.GetInst().GetMorphName(handle, selected.index);
            if (key == null || key.isBlank()) { cancel(); return; }
            ModelPartPicker.select(owner, handle, -1, selected.index);
            previousOverride = ModelConfigManager.getConfig(modelName).morphWeights.getOrDefault(key, 0f);
        }
        value = selected.weight(dx, dy);
        NativeFunc.GetInst().SetModelMorphOverride(handle, selected.index, value);
        feedback = Component.literal(key + "  " + Math.round(value * 100) + "%");
    }

    public void release(double x, double y) {
        move(x, y);
        released = true;
        if (!pending) finish();
    }

    private void finish() {
        if (selected != null) {
            if (ClientRenderRuntime.get().modelDiagnostics().loadedModels().stream()
                    .noneMatch(m -> m.modelInstance().getModelHandle() == handle)) {
                cancel();
                return;
            }
            try {
                ModelConfigManager.saveMorphWeight(modelName, key, value);
            } catch (java.io.IOException error) {
                org.apache.logging.log4j.LogManager.getLogger().warn("Could not save shape key {}", key, error);
                net.minecraft.client.Minecraft.getInstance().gui.setOverlayMessage(
                        Component.translatable(LANG + "save_failed"), false);
                cancel();
                return;
            }
            if (onCommit != null) onCommit.accept(key, value);
        }
        reset();
    }

    public void cancel() {
        if (active && selected != null) NativeFunc.GetInst().SetModelMorphOverride(handle, selected.index, previousOverride);
        reset();
    }

    private void reset() {
        if (active) ModelPartPicker.cancel(owner);
        candidates.clear();
        active = pending = released = false;
        selected = null;
        feedback = null;
        onCommit = null;
    }

    public void draw(GuiGraphics graphics, Font font) {
        if (active && feedback != null) {
            int left = Mth.clamp((int)x + 10, 2, Math.max(2, owner.width - font.width(feedback) - 6));
            int top = Mth.clamp((int)y + 12, 2, Math.max(2, owner.height - 15));
            graphics.fill(left - 2, top - 2, left + font.width(feedback) + 2, top + font.lineHeight + 2, 0xcc171717);
            graphics.drawString(font, feedback, left, top, 0xffffff);
        }
    }
}
