package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import com.shiroha.mmdskin.render.shader.MorphCenterOverlay;
import com.shiroha.mmdskin.render.shader.MorphCenterOverlay.Marker;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/** One visible surface and one weight per press. Shared by the editor and the stage. */
public final class MorphDragGesture {
    private static final String LANG = "gui.mmdskin.model_morph.";
    private final Screen owner;
    public final MorphEditHistory history = new MorphEditHistory();
    private long nextHover, hoverGeneration;
    private double sampledX, sampledY;
    private List<Component> hoverNames = List.of();
    private List<Marker> centers = List.of();
    private final List<Direction> candidates = new ArrayList<>();
    private boolean active, pending, released, awaitingPermission;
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
            if (owner instanceof BodyInteractionScreen body) {
                modelName = body.morphSurface(hit);
            } else if (modelName == null) {
                modelName = ClientRenderRuntime.get().modelDiagnostics().loadedModels().stream()
                        .filter(m -> m.modelInstance().getModelHandle() == handle)
                        .map(m -> m.modelName()).findFirst().orElse(null);
            }
            if (modelName != null) candidates.addAll(directions(hit));
        }
        feedback = Component.translatable(LANG + (candidates.isEmpty() ? "drag_empty" : "drag_direction"));
        move(x, y);
        if (released) finish();
    }

    private List<Direction> directions(ModelPartPicker.Hit hit) {
        var surface = hit.surface();
        var b = surface.barycentric();
        float[] rows = NativeFunc.GetInst().GetTriangleMorphDragCandidates(surface.model(), hit.firstIndex(),
                hit.material(), b.x, b.y, b.z);
        var result = new ArrayList<Direction>();
        if (rows != null) {
            for (int i = 0; i + 5 < rows.length; i += 6) {
                var d = surface.screenTangent(rows[i+2], rows[i+3], rows[i+4], owner.width, owner.height);
                if (d.isFinite() && d.length() >= 0.5f)
                    result.add(new Direction((int)rows[i], rows[i+1], d.x, d.y, rows[i+5]));
            }
        }
        return result;
    }

    public void drawCenters(GuiGraphics graphics, boolean enabled, long model, BiPredicate<Integer, Integer> inViewport) {
        centers = MorphCenterOverlay.nextFrame(owner, enabled, model).stream()
                .filter(marker -> inViewport.test(marker.x(), marker.y())).toList();
        for (Marker marker : centers) {
            int left = marker.x(), top = marker.y();
            graphics.fill(left - 2, top - 2, left + 3, top + 3, 0xdd132736);
            graphics.fill(left - 1, top - 1, left + 2, top + 2, 0xff68ccff);
        }
    }

    public void hideCenters() {
        MorphCenterOverlay.cancel(owner);
        centers = List.of();
    }

    public void hover(GuiGraphics graphics, Font font, boolean enabled, long model, int x, int y) {
        if (!enabled || active) {
            clearHover();
            return;
        }
        var hovered = centers.stream()
                .filter(marker -> Math.abs(marker.x() - x) <= 5 && Math.abs(marker.y() - y) <= 5)
                .sorted(Comparator.comparingDouble((Marker marker) -> Math.hypot(marker.x() - x, marker.y() - y))
                        .thenComparingDouble(Marker::depth)).toList();
        if (!hovered.isEmpty()) {
            clearHover();
            var nearest = hovered.get(0);
            var keys = new LinkedHashSet<Integer>();
            for (Marker marker : hovered) {
                if (marker.model() == nearest.model()) keys.add(marker.morph());
            }
            var labels = names(nearest.model(), keys);
            if (!labels.isEmpty()) graphics.renderComponentTooltip(font, labels, x, y);
            return;
        }
        long now = System.nanoTime();
        if (now >= nextHover) {
            long generation = hoverGeneration;
            if (ModelPartPicker.requestMorphHover(owner, model, x, y, hit -> {
                if (generation != hoverGeneration || active) return;
                sampledX = x;
                sampledY = y;
                if (hit == null || hit.surface() == null) { hoverNames = List.of(); return; }
                var options = directions(hit);
                options.sort(Comparator.comparingDouble(Direction::extent));
                long handle = hit.surface().model();
                var keys = new LinkedHashSet<Integer>();
                options.forEach(option -> keys.add(option.index()));
                if (keys.isEmpty()) {
                    int[] affected = NativeFunc.GetInst().GetTriangleMorphs(handle, hit.firstIndex(), hit.material());
                    if (affected != null) for (int key : affected) keys.add(key);
                }
                hoverNames = names(handle, keys);
            })) nextHover = now + 125_000_000L;
        }
        if (!hoverNames.isEmpty() && Math.abs(x - sampledX) <= 5 && Math.abs(y - sampledY) <= 5)
            graphics.renderComponentTooltip(font, hoverNames, x, y);
    }

    private static List<Component> names(long model, Collection<Integer> keys) {
        var labels = new ArrayList<Component>();
        for (int key : keys) {
            if (labels.size() == 4) break;
            String name = NativeFunc.GetInst().GetMorphName(model, key);
            if (name != null && !name.isBlank()) labels.add(Component.literal(name));
        }
        if (keys.size() > 4) labels.add(Component.literal("+" + (keys.size() - 4)));
        return labels;
    }

    private void clearHover() {
        if (nextHover != 0) hoverGeneration++;
        nextHover = 0;
        hoverNames = List.of();
    }

    public boolean historyShortcut(int keyCode, int modifiers, String currentModel, long currentHandle,
                                   Runnable finishPanelEdit, Runnable refreshPanel) {
        if ((modifiers & org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL) == 0 || (modifiers &
                (org.lwjgl.glfw.GLFW.GLFW_MOD_ALT | org.lwjgl.glfw.GLFW.GLFW_MOD_SHIFT)) != 0) return false;
        boolean forward = keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_Y;
        if (!forward && keyCode != org.lwjgl.glfw.GLFW.GLFW_KEY_Z) return false;
        if (active) { cancel(); return true; }
        if (finishPanelEdit != null) finishPanelEdit.run();
        try {
            var edit = history.replay(forward, (entry, values) -> MorphEditHistory.restore(entry, values, currentModel, currentHandle));
            if (edit != null) {
                if (refreshPanel != null) refreshPanel.run();
                String name = edit.after().size() == 1 ? edit.after().keySet().iterator().next() : edit.model();
                net.minecraft.client.Minecraft.getInstance().gui.setOverlayMessage(
                        Component.translatable(LANG + (forward ? "redone" : "undone"), name), false);
            }
        } catch (java.io.IOException error) {
            org.apache.logging.log4j.LogManager.getLogger().warn("Could not restore shape key edit", error);
            net.minecraft.client.Minecraft.getInstance().gui.setOverlayMessage(Component.translatable(LANG + "save_failed"), false);
        }
        return true;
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
        Direction direction = selected == null ? choose(candidates, dx, dy) : selected;
        if (direction == null) return;
        if (owner instanceof BodyInteractionScreen body && !body.allowsSelectedDeformation()) {
            awaitingPermission = active && !released && selected == null;
            return;
        }
        awaitingPermission = false;
        if (selected == null) {
            selected = direction;
            key = NativeFunc.GetInst().GetMorphName(handle, selected.index);
            if (key == null || key.isBlank()) { cancel(); return; }
            if (!com.shiroha.mmdskin.ui.CursorOnlyScreen.active(owner)) {
                ModelPartPicker.select(owner, handle, -1, selected.index);
            }
            previousOverride = owner instanceof BodyInteractionScreen ? selected.start()
                    : ModelConfigManager.getConfig(modelName).morphWeights.getOrDefault(key, 0f);
            if (owner instanceof BodyInteractionScreen body) body.startMorph(key, selected.index(), selected.start());
        }
        value = selected.weight(dx, dy);
        NativeFunc.GetInst().SetModelMorphOverride(handle, selected.index, value);
        feedback = Component.literal(key + "  " + Math.round(value * 100) + "%");
    }

    void retryPermission() {
        if (awaitingPermission) move(x, y);
    }

    public void release(double x, double y) {
        move(x, y);
        released = true;
        if (!pending) finish();
    }

    private void finish() {
        if (owner instanceof BodyInteractionScreen) { reset(); return; }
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
            history.record(modelName, handle, java.util.Map.of(key, previousOverride), java.util.Map.of(key, value));
            if (onCommit != null) onCommit.accept(key, value);
        }
        reset();
    }

    public void cancel() {
        hideCenters();
        clearHover();
        if (active && selected != null && !(owner instanceof BodyInteractionScreen))
            NativeFunc.GetInst().SetModelMorphOverride(handle, selected.index, previousOverride);
        reset();
    }

    private void reset() {
        if (active && owner instanceof BodyInteractionScreen body) body.releaseMorph();
        if (active) ModelPartPicker.cancel(owner);
        candidates.clear();
        active = pending = released = awaitingPermission = false;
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
