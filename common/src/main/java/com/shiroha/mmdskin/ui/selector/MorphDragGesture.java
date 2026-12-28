package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.player.sync.BodyPreviewClient;
import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.api.MorphEdit;
import com.shiroha.mmdskin.player.sync.MorphEditClient;
import com.shiroha.mmdskin.player.sync.MorphEditClient.Target;
import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import com.shiroha.mmdskin.render.shader.MorphCenterOverlay;
import com.shiroha.mmdskin.render.shader.MorphCenterOverlay.Marker;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
    private Target target;
    private MorphEdit.Surface hitPart;
    private Candidate selected;
    private boolean previewStarted;
    private float value;
    private Component feedback;

    public MorphDragGesture(Screen owner) { this.owner = owner; }
    public boolean active() { return active; }

    public void press(long model, double x, double y) {
        cancel();
        ModelPartPicker.cancel(owner);
        active = pending = true;
        startX = this.x = x;
        startY = this.y = y;
        wheel = MorphWeightWheel.at(x, y, owner.width, owner.height);
        ModelPartPicker.requestMorph(owner, model, x, y, this::picked);
    }

    private void picked(ModelPartPicker.Hit hit) {
        if (!active || !pending) return;
        pending = false;
        if (released) { reset(); return; }
        if (hit != null && hit.surface() != null) {
            var surface = hit.surface();
            handle = surface.model();
            target = MorphEditClient.target(handle);
            if (target == null) { cancel(); return; }
            if (target.mode() == MorphEditClient.Mode.READ_ONLY || MorphEditClient.busy(target)) {
                feedback = Component.translatable(LANG + (target.mode() == MorphEditClient.Mode.READ_ONLY ? "unsupported" : "pending"));
                return;
            }
            if (owner instanceof BodyInteractionScreen body) {
                hitPart = body.morphSurface(hit);
                if (hitPart == null) { cancel(); return; }
            }
            candidates = candidates(hit);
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
        var weights = MorphEditClient.weights(MorphEditClient.target(surface.model()));
        float[] rows = nativeFunc.GetTriangleMorphDragCandidates(surface.model(), hit.firstIndex(),
                hit.material(), barycentric.x, barycentric.y, barycentric.z);
        var result = new ArrayList<Candidate>();
        if (rows != null) {
            for (int i = 0; i + 5 < rows.length; i += 6) {
                int index = (int) rows[i];
                String name = nativeFunc.GetMorphName(surface.model(), index);
                if (name != null && !name.isBlank() && name.length() <= 128) {
                    result.add(new Candidate(index, name, weights.getOrDefault(name, 0f), rows[i + 5]));
                }
            }
        }
        // Sort once per press, before filtering/paging. Animated blinks must not move a key to page one.
        result.sort(Comparator.comparing((Candidate option) -> option.start <= 0)
                .thenComparingDouble(Candidate::extent).thenComparingInt(Candidate::index));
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

    public boolean historyShortcut(int keyCode, int modifiers, long currentHandle, Runnable finishPanelEdit) {
        if ((modifiers & org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL) == 0 || (modifiers &
                (org.lwjgl.glfw.GLFW.GLFW_MOD_ALT | org.lwjgl.glfw.GLFW.GLFW_MOD_SHIFT)) != 0) return false;
        boolean forward = keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_Y;
        if (!forward && keyCode != org.lwjgl.glfw.GLFW.GLFW_KEY_Z) return false;
        if (active) { cancel(); return true; }
        if (finishPanelEdit != null) finishPanelEdit.run();
        history.replay(forward, currentHandle, edit -> {
            String name = edit.after().size() == 1 ? edit.after().keySet().iterator().next() : edit.target().model();
            net.minecraft.client.Minecraft.getInstance().gui.setOverlayMessage(
                    Component.translatable(LANG + (forward ? "redone" : "undone"), name), false);
        });
        return true;
    }

    private record Candidate(int index, String name, float start, float extent) {}

    static float singleWeight(float start, double up) {
        double travel = Math.copySign(Math.max(0, Math.abs(up) - 3), up);
        return Mth.clamp((float)(start + travel / 64), 0, 1);
    }

    private void updateChoices(BodyInteractionScreen body) {
        if (!choices.isEmpty()) return;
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
        if (!MorphEditClient.current(target)) { cancel(); return; }
        BodyInteractionScreen body = owner instanceof BodyInteractionScreen screen ? screen : null;
        if (body != null && !body.knowsAltPolicy(handle)) {
            if (previewStarted) { cancel(); return; }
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
            select(entries.get(selectedSlot));
        } else {
            if (selected == null && Math.abs(startY - y) <= 3) {
                feedback = Component.translatable(LANG + "drag_vertical");
                awaitingPermission = false;
                return;
            }
            select(choices.get(0));
        }

        float next = multiple ? wheel.weight(x - startX, y - startY) : singleWeight(selected.start, startY - y);
        if (body != null && !body.allowsAlt(handle, selected.index)) { cancel(); return; }
        if (body != null && !body.allowsSelectedDeformation()) {
            if (previewStarted) { cancel(); return; }
            awaitingPermission = active;
            return;
        }
        awaitingPermission = false;
        if (!com.shiroha.mmdskin.ui.CursorOnlyScreen.active(owner)) {
            ModelPartPicker.select(owner, handle, -1, selected.index);
        }
        value = next;
        MorphEditClient.preview(target, selected.index, value);
        if (body != null) BodyPreviewClient.morph(target, body.selectedActor(), hitPart,
                selected.index, selected.name, selected.start, value);
        previewStarted = true;
        feedback = Component.literal(selected.name + "  " + Math.round(value * 100) + "%");
    }

    private void select(Candidate candidate) {
        if (candidate == selected) return;
        selected = candidate;
        value = candidate.start;
    }

    void retryPermission() {
        if (awaitingPermission) {
            move(x, y);
        } else if (previewStarted && owner instanceof BodyInteractionScreen body
                && (!MorphEditClient.current(target) || !body.knowsAltPolicy(handle)
                    || !body.allowsAlt(handle, selected.index) || !body.allowsSelectedDeformation())) {
            // Permissions can change without a mouse event, even while the cursor is stationary.
            cancel();
        }
    }

    public void release(double x, double y) {
        move(x, y);
        released = true;
        if (!pending) finish();
    }

    private void finish() {
        if (hasFinalChange() && !awaitingPermission && MorphEditClient.current(target)
                && (!(owner instanceof BodyInteractionScreen body) || body.knowsAltPolicy(handle)
                        && body.allowsAlt(handle, selected.index) && body.allowsSelectedDeformation())) {
            history.submit(target, Map.of(selected.name, selected.start), Map.of(selected.name, value), hitPart);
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
            if (owner instanceof BodyInteractionScreen) BodyPreviewClient.end();
            MorphEditClient.clearPreview(handle);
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
        target = null;
        hitPart = null;
        handle = 0;
    }

    public void draw(GuiGraphics graphics, Font font) {
        if (!active) return;
        if (target != null && !MorphEditClient.current(target)) { cancel(); return; }
        if (previewStarted && MorphEditClient.weights(target).getOrDefault(selected.name, 0f) != selected.start) {
            cancel();
            return;
        }
        if (owner instanceof BodyInteractionScreen body && body.knowsAltPolicy(handle)) updateChoices(body);
        if (choices.size() > 1) {
            var entries = currentPage();
            var committed = MorphEditClient.weights(target);
            var sectors = entries.stream().map(entry -> new MorphWeightWheel.Sector(
                    owner instanceof BodyInteractionScreen body && !body.allowsAlt(handle, entry.index) ? "" : entry.name,
                    entry == selected && previewStarted ? value : committed.getOrDefault(entry.name, 0f))).toList();
            wheel.draw(graphics, font, sectors, selected == null ? -1 : entries.indexOf(selected),
                    page, MorphWeightWheel.pages(choices.size()), x - startX, y - startY);
        } else if (feedback != null) {
            int left = Mth.clamp((int)x + 10, 2, Math.max(2, owner.width - font.width(feedback) - 6));
            int top = Mth.clamp((int)y + 12, 2, Math.max(2, owner.height - 15));
            graphics.fill(left - 2, top - 2, left + font.width(feedback) + 2, top + font.lineHeight + 2, 0xcc171717);
            graphics.drawString(font, feedback, left, top, 0xffffff);
        }
    }
}
