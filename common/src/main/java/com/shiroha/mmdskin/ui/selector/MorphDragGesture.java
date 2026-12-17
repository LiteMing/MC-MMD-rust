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
    private List<Candidate> candidates = List.of();
    private List<Candidate> choices = List.of();
    private int page;
    private boolean active, pending, released, awaitingPermission;
    private double startX, startY, x, y;
    private MorphWeightWheel wheel;
    private long handle;
    private String modelName;
    private Candidate selected;
    private boolean previewStarted;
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
        wheel = MorphWeightWheel.at(x, y, owner.width, owner.height);
        modelName = configName;
        ModelPartPicker.requestMorph(owner, model, x, y, this::picked);
    }

    private void picked(ModelPartPicker.Hit hit) {
        if (!active || !pending) return;
        pending = false;
        if (released) { reset(); return; }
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
            if (modelName != null) candidates = candidates(hit);
        }
        if (candidates.isEmpty() && !(owner instanceof BodyInteractionScreen)) {
            feedback = Component.translatable(LANG + "drag_empty");
        }
        move(x, y);
    }

    private static List<Candidate> candidates(ModelPartPicker.Hit hit) {
        var surface = hit.surface();
        var barycentric = surface.barycentric();
        var nativeFunc = NativeFunc.GetInst();
        float[] rows = nativeFunc.GetTriangleMorphDragCandidates(surface.model(), hit.firstIndex(),
                hit.material(), barycentric.x, barycentric.y, barycentric.z);
        var result = new ArrayList<Candidate>();
        if (rows != null) {
            for (int i = 0; i + 5 < rows.length; i += 6) {
                int index = (int) rows[i];
                String name = nativeFunc.GetMorphName(surface.model(), index);
                if (name != null && !name.isBlank() && name.length() <= 128) {
                    result.add(new Candidate(index, name, rows[i + 1], rows[i + 5]));
                }
            }
        }
        result.sort(Comparator.comparingDouble(Candidate::extent).thenComparingInt(Candidate::index));
        return List.copyOf(result);
    }

    public void drawGuides(GuiGraphics graphics, Font font, boolean enabled, long model, int mouseX, int mouseY,
                           BiPredicate<Integer, Integer> inViewport) {
        drawGuides(graphics, font, enabled, model, mouseX, mouseY, inViewport, Screen.hasAltDown());
    }

    public void drawGuides(GuiGraphics graphics, Font font, boolean enabled, long model, int mouseX, int mouseY,
                           BiPredicate<Integer, Integer> inViewport, boolean modifierHeld) {
        if (!enabled) {
            stopGuides();
            if (!modifierHeld) guideStarted = -1;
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
            var options = candidates(hit);
            var names = new LinkedHashSet<String>();
            var morphs = new ArrayList<HoveredMorph>();
            for (Candidate option : options) {
                if (owner instanceof BodyInteractionScreen body && !body.allowsAlt(hoveredModel, option.index())) continue;
                if (names.add(option.name)) {
                    morphs.add(new HoveredMorph(option.index, option.name));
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

    private record Candidate(int index, String name, float start, float extent) {}

    static float singleWeight(float start, double up) {
        double travel = Math.copySign(Math.max(0, Math.abs(up) - 3), up);
        return Mth.clamp((float)(start + travel / 64), 0, 1);
    }

    private void updateChoices(BodyInteractionScreen body) {
        if (selected != null) return;
        choices = body == null ? candidates : candidates.stream().filter(option -> body.allowsAlt(handle, option.index)).toList();
        page = Math.min(page, MorphWeightWheel.pages(choices.size()) - 1);
    }

    private List<Candidate> currentPage() {
        int first = page * MorphWeightWheel.PAGE_SIZE;
        return choices.subList(first, Math.min(choices.size(), first + MorphWeightWheel.PAGE_SIZE));
    }

    public boolean scroll(double delta) {
        if (!active || com.shiroha.mmdskin.ui.CursorOnlyScreen.active(owner)) return false;
        int pages = MorphWeightWheel.pages(choices.size());
        if (pages <= 1 || delta == 0) return false;
        clearPreview();
        ModelPartPicker.clearSelection(owner);
        // Recenter only the virtual cursor. Releasing here must not edit the next page.
        startX = x;
        startY = y;
        page = Math.floorMod(page + (delta < 0 ? 1 : -1), pages);
        return true;
    }

    public void move(double x, double y) {
        this.x = x;
        this.y = y;
        if (!active || pending || released || candidates.isEmpty()) return;
        BodyInteractionScreen body = owner instanceof BodyInteractionScreen screen ? screen : null;
        if (body != null && !body.knowsAltPolicy(handle)) {
            awaitingPermission = true;
            return;
        }
        updateChoices(body);
        if (choices.isEmpty()) { cancel(); return; }
        boolean multiple = choices.size() > 1;
        if (multiple) {
            var entries = currentPage();
            int currentSlot = selected == null ? -1 : entries.indexOf(selected);
            int nextSlot = wheel.choose(x - startX, y - startY, entries.size());
            int selectedSlot = MorphWeightWheel.retainSelection(currentSlot, nextSlot, entries.size());
            if (selectedSlot < 0) { awaitingPermission = false; return; }
            select(entries.get(selectedSlot), body);
        } else {
            if (selected == null && Math.abs(startY - y) <= 3) {
                feedback = Component.translatable(LANG + "drag_vertical");
                awaitingPermission = false;
                return;
            }
            select(choices.get(0), body);
        }

        float next = multiple ? wheel.weight(x - startX, y - startY) : singleWeight(selected.start, startY - y);
        if (body != null && (!body.allowsAlt(handle, selected.index) || !body.allowsSelectedDeformation())) {
            awaitingPermission = active;
            body.clearMorphPreview();
            previewStarted = false;
            return;
        }
        awaitingPermission = false;
        if (!com.shiroha.mmdskin.ui.CursorOnlyScreen.active(owner)) {
            ModelPartPicker.select(owner, handle, -1, selected.index);
        }
        value = next;
        if (body != null) body.previewMorph(selected.index, value);
        else NativeFunc.GetInst().SetModelMorphDragPreview(handle, selected.index, value);
        previewStarted = true;
        feedback = Component.literal(selected.name + "  " + Math.round(value * 100) + "%");
    }

    private void select(Candidate candidate, BodyInteractionScreen body) {
        if (candidate == selected) return;
        selected = candidate;
        value = candidate.start;
        if (body == null) {
            previousOverride = ModelConfigManager.getConfig(modelName).morphWeights.getOrDefault(candidate.name, 0f);
        }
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
        if (owner instanceof BodyInteractionScreen body) {
            if (hasFinalChange() && !awaitingPermission && body.knowsAltPolicy(handle)
                    && body.allowsAlt(handle, selected.index) && body.allowsSelectedDeformation()) {
                body.commitMorph(selected.name, selected.index, selected.start, value);
            }
            reset();
            return;
        }
        if (hasFinalChange()) {
            if (ClientRenderRuntime.get().modelDiagnostics().loadedModels().stream()
                    .noneMatch(m -> m.modelInstance().getModelHandle() == handle)) {
                cancel();
                return;
            }
            try {
                ModelConfigManager.saveMorphWeight(modelName, selected.name, value);
                NativeFunc.GetInst().SetModelMorphOverride(handle, selected.index, value);
            } catch (java.io.IOException error) {
                org.apache.logging.log4j.LogManager.getLogger().warn("Could not save shape key {}", selected.name, error);
                net.minecraft.client.Minecraft.getInstance().gui.setOverlayMessage(
                        Component.translatable(LANG + "save_failed"), false);
                cancel();
                return;
            }
            history.record(modelName, handle, java.util.Map.of(selected.name, previousOverride),
                    java.util.Map.of(selected.name, value));
            if (onCommit != null) onCommit.accept(selected.name, value);
        }
        reset();
    }

    private boolean hasFinalChange() {
        return previewStarted && selected != null && value != selected.start;
    }

    public void cancel() {
        MorphCenterOverlay.cancel(owner);
        clearHover();
        reset();
    }

    private void clearPreview() {
        if (previewStarted) {
            if (owner instanceof BodyInteractionScreen body) body.clearMorphPreview();
            else NativeFunc.GetInst().SetModelMorphDragPreview(handle, -1, 0);
        }
        awaitingPermission = previewStarted = false;
        selected = null;
        feedback = null;
    }

    private void reset() {
        if (active) ModelPartPicker.cancel(owner);
        clearPreview();
        candidates = choices = List.of();
        page = 0;
        active = pending = released = false;
        onCommit = null;
    }

    public void draw(GuiGraphics graphics, Font font) {
        if (!active) return;
        if (owner instanceof BodyInteractionScreen body && body.knowsAltPolicy(handle)) updateChoices(body);
        if (choices.size() > 1) {
            var entries = currentPage();
            var names = entries.stream().map(entry -> owner instanceof BodyInteractionScreen body && !body.allowsAlt(handle, entry.index)
                    ? "" : entry.name).toList();
            wheel.draw(graphics, font, names, selected == null ? -1 : entries.indexOf(selected), value,
                    page, MorphWeightWheel.pages(choices.size()), x - startX, y - startY);
        } else if (feedback != null) {
            int left = Mth.clamp((int)x + 10, 2, Math.max(2, owner.width - font.width(feedback) - 6));
            int top = Mth.clamp((int)y + 12, 2, Math.max(2, owner.height - 15));
            graphics.fill(left - 2, top - 2, left + font.width(feedback) + 2, top + font.lineHeight + 2, 0xcc171717);
            graphics.drawString(font, feedback, left, top, 0xffffff);
        }
    }
}
