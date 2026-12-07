package com.shiroha.mmdskin.ui.selector;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import com.shiroha.mmdskin.render.shader.MorphCenterOverlay;
import com.shiroha.mmdskin.render.shader.MorphCenterOverlay.Marker;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.Util;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/** One visible surface and one weight per press. Shared by the editor and the stage. */
public final class MorphDragGesture {
    private static final String LANG = "gui.mmdskin.model_morph.";
    private static final long GUIDE_HOLD_MS = 1500;
    private static final long GUIDE_FADE_MS = 500;
    private static final int MAX_CALLOUTS = 6;
    private static final int HOVER_TOLERANCE = 4;
    private static final long HOVER_INTERVAL_MS = 80;
    private static final ResourceLocation GLOW = new ResourceLocation("textures/particle/glow.png");
    private final Screen owner;
    public final MorphEditHistory history = new MorphEditHistory();
    private long nextHover, hoverGeneration;
    private int requestedX, requestedY;
    private Hover hover;
    private long guideStarted = -1, guideModel;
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
        if (!(owner instanceof BodyInteractionScreen)) {
            feedback = Component.translatable(LANG + (candidates.isEmpty() ? "drag_empty" : "drag_direction"));
        }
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

    public void drawGuides(GuiGraphics graphics, Font font, boolean enabled, long model, int mouseX, int mouseY,
                           BiPredicate<Integer, Integer> inViewport) {
        if (!enabled) {
            stopGuides();
            if (!Screen.hasAltDown()) guideStarted = -1;
            return;
        }
        if (guideModel != model) {
            hideGuides();
            guideModel = model;
        }
        long now = Util.getMillis();
        if (guideStarted < 0) guideStarted = now;
        if (active) {
            MorphCenterOverlay.cancel(owner);
            clearHover();
            return;
        }
        if (inViewport.test(mouseX, mouseY)) sampleHover(model, mouseX, mouseY, now);
        else clearHover();

        Hover current = hover != null && near(mouseX, mouseY, hover.x, hover.y) ? hover : null;
        int alpha = guideAlpha(now - guideStarted);
        boolean glow = alpha >= 4;
        var centers = MorphCenterOverlay.nextFrame(owner, glow || current != null,
                glow || current == null ? model : current.model);
        if (owner instanceof BodyInteractionScreen body) {
            centers = centers.stream().filter(marker -> body.allowsAlt(marker.model(), marker.morph())).toList();
        }
        if (glow) drawParticles(graphics, centers, alpha, inViewport);
        if (current != null) {
            var labels = new ArrayList<MorphCallouts.Label>();
            for (HoveredMorph morph : current.morphs) {
                if (owner instanceof BodyInteractionScreen body && !body.allowsAlt(current.model, morph.index)) continue;
                Marker anchor = centers.stream().filter(marker -> marker.model() == current.model
                                && marker.morph() == morph.index && inViewport.test(marker.x(), marker.y()))
                        .findFirst().orElseGet(() -> new Marker(current.model, morph.index, current.x, current.y, 0));
                labels.add(new MorphCallouts.Label(anchor, morph.name, font.width(morph.name)));
            }
            MorphCallouts.draw(graphics, font,
                    MorphCallouts.layout(labels, owner.width, owner.height, font.lineHeight + 6, inViewport));
        }
    }

    private static void drawParticles(GuiGraphics graphics, List<Marker> centers, int alpha,
                                      BiPredicate<Integer, Integer> inViewport) {
        var visible = new ArrayList<Marker>();
        for (Marker marker : centers.stream().sorted(Comparator.comparingDouble(Marker::depth)).toList()) {
            if (inViewport.test(marker.x(), marker.y()) && visible.stream()
                    .noneMatch(other -> near(marker.x(), marker.y(), other.x(), other.y()))) visible.add(marker);
        }
        if (visible.isEmpty()) return;
        graphics.flush();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        graphics.setColor(0.65f, 0.87f, 0.96f, alpha / 255.0f);
        try {
            for (Marker marker : visible) {
                graphics.blit(GLOW, marker.x() - 4, marker.y() - 4, 0, 0, 9, 9, 9, 9);
            }
        } finally {
            graphics.setColor(1, 1, 1, 1);
            RenderSystem.disableBlend();
        }
    }

    static int guideAlpha(long age) {
        return (int) (255 * Mth.clamp((GUIDE_HOLD_MS + GUIDE_FADE_MS - age) / (double) GUIDE_FADE_MS, 0, 1));
    }

    private record HoveredMorph(int index, String name) {}
    private record Hover(long model, int x, int y, List<HoveredMorph> morphs) {}

    private void sampleHover(long model, int x, int y, long now) {
        if (now < nextHover && near(x, y, requestedX, requestedY)) return;
        long generation = hoverGeneration;
        if (ModelPartPicker.requestMorphHover(owner, model, x, y, hit -> {
            if (generation != hoverGeneration || active) return;
            hover = null;
            if (hit == null || hit.surface() == null) return;
            long hoveredModel = hit.surface().model();
            var options = directions(hit);
            options.sort(Comparator.comparingDouble(Direction::extent).thenComparingInt(Direction::index));
            var names = new LinkedHashSet<String>();
            var morphs = new ArrayList<HoveredMorph>();
            for (Direction option : options) {
                if (owner instanceof BodyInteractionScreen body && !body.allowsAlt(hoveredModel, option.index())) continue;
                String name = NativeFunc.GetInst().GetMorphName(hoveredModel, option.index());
                if (name != null && !name.isBlank() && names.add(name)) {
                    morphs.add(new HoveredMorph(option.index(), name));
                    if (morphs.size() == MAX_CALLOUTS) break;
                }
            }
            if (!morphs.isEmpty()) hover = new Hover(hoveredModel, x, y, morphs);
        })) {
            requestedX = x;
            requestedY = y;
            nextHover = now + HOVER_INTERVAL_MS;
        }
    }

    private static boolean near(int x, int y, int otherX, int otherY) {
        return Math.abs(x - otherX) <= HOVER_TOLERANCE && Math.abs(y - otherY) <= HOVER_TOLERANCE;
    }

    public void hideGuides() {
        stopGuides();
        guideStarted = -1;
    }

    private void stopGuides() {
        MorphCenterOverlay.cancel(owner);
        clearHover();
    }

    private void clearHover() {
        if (nextHover != 0) hoverGeneration++;
        nextHover = 0;
        hover = null;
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
        BodyInteractionScreen body = owner instanceof BodyInteractionScreen screen ? screen : null;
        List<Direction> options = candidates;
        if (body != null) {
            if (!body.knowsAltPolicy(handle) || !body.allowsSelectedDeformation()) {
                awaitingPermission = active && !released;
                return;
            }
            if (selected == null) {
                options = candidates.stream().filter(option -> body.allowsAlt(handle, option.index())).toList();
                if (!candidates.isEmpty() && options.isEmpty()) { cancel(); return; }
            }
        }
        Direction direction = selected == null ? choose(options, dx, dy) : selected;
        if (direction == null) {
            if (body != null && !options.isEmpty()) feedback = Component.translatable(LANG + "drag_direction");
            return;
        }
        awaitingPermission = false;
        if (selected == null) {
            selected = direction;
            key = NativeFunc.GetInst().GetMorphName(handle, selected.index);
            if (key == null || key.isBlank()) { cancel(); return; }
            previousOverride = body != null ? selected.start()
                    : ModelConfigManager.getConfig(modelName).morphWeights.getOrDefault(key, 0f);
            if (body != null) body.startMorph(key, selected.index(), selected.start());
        }
        if (body != null && (!body.allowsMorphPreview() || !body.allowsAlt(handle, selected.index()))) {
            awaitingPermission = !released;
            return;
        }
        if (!com.shiroha.mmdskin.ui.CursorOnlyScreen.active(owner)) {
            ModelPartPicker.select(owner, handle, -1, selected.index);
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
        MorphCenterOverlay.cancel(owner);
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
