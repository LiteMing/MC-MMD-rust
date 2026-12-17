/* 职责：以原生 GuiGraphics 渲染材质显隐设置界面。 */
package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.entity.NearbyMmdEntities;

import com.shiroha.mmdskin.ui.chrome.TranslucentTrayChrome;
import com.shiroha.mmdskin.ui.selector.application.MaterialVisibilityApplicationService;
import com.shiroha.mmdskin.ui.selector.application.MaterialVisibilityApplicationService.MaterialEntryState;
import com.shiroha.mmdskin.ui.selector.application.MaterialVisibilityApplicationService.MaterialScreenContext;
import net.minecraft.client.Minecraft;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.config.ModelConfigData.ClayStroke;
import com.shiroha.mmdskin.player.render.ModelClay;
import com.shiroha.mmdskin.player.render.ModelGrabController;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphics;
import com.shiroha.mmdskin.ui.CursorOnlyScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 文件职责：提供材质可见性原生界面。 */
public class MaterialVisibilityScreen extends CursorOnlyScreen implements ModelGrabView {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final MaterialVisibilityApplicationService SERVICE = ModelSelectorServices.materialVisibility();

    private static final int WINDOW_MARGIN = 10;
    private static final int MIN_WINDOW_WIDTH = 150;
    private static final int MAX_WINDOW_WIDTH = 190;


    private static final int HEADER_HEIGHT = 42;
    private static final int BUTTON_HEIGHT = 16;
    private static final int BUTTON_GAP = 4;
    private static final int LIST_PADDING = 5;
    private static final int CARD_HEIGHT = 14;
    private static final int CARD_GAP = 4;

    private MaterialScreenContext context;
    private final java.util.function.Supplier<java.util.Optional<MaterialScreenContext>> liveContext;
    private final ModelEntityPanel entityPanel = new ModelEntityPanel();
    private int entityRefreshTicks;
    private int selectedMorph = -1;
    private final List<MaterialEntryState> materials = new ArrayList<>();
    private final Set<Integer> initialHiddenMaterials = new HashSet<>();

    private boolean pendingClose;
    private boolean modelLoading;
    private final SelectorSearch<MaterialEntryState> search = new SelectorSearch<>(MaterialEntryState::name,
            "gui.mmdskin.search.materials");
    private net.minecraft.client.gui.components.EditBox searchField;
    private float targetScroll;
    private float animatedScroll;
    private int hoveredCard = -1;
    private boolean editingMaps;
    private final SkinEditorCamera camera;
    private int cameraButton = -1;
    private double pressX, pressY;
    private long pressTime;
    private boolean cameraDragged;
    private boolean grabbingModel;
    private boolean arranging;
    private boolean releasePending;
    private org.joml.Vector2d grabStart, grabEnd;
    private static final int SIDEBAR_TOP = WINDOW_MARGIN + BUTTON_HEIGHT + BUTTON_GAP;
    private ClayHistoryPanel clayPanel;
    private ClayHistoryPanel dragPanel;

    public boolean isClayMode() {
        return arranging;
    }

    public int arrangementFlags() { return clayPanel == null ? 0 : clayPanel.arrangementFlags(); }
    public float patchRadius() { return clayPanel == null ? ClayHistoryPanel.defaultPatchRadius() : clayPanel.patchRadius(); }
    public float sphereRadius() { return clayPanel == null ? ClayHistoryPanel.defaultSphereRadius() : clayPanel.sphereRadius(); }

    private boolean isTabDown() {
        return minecraft != null && minecraft.isWindowActive()
                && com.mojang.blaze3d.platform.InputConstants.isKeyDown(minecraft.getWindow().getWindow(), org.lwjgl.glfw.GLFW.GLFW_KEY_TAB);
    }

    private boolean supportsPmxInteraction() {
        return context.model() instanceof BaseModelInstance base && base.supportsPmxInteraction();
    }

    private void toggleClayMode() {
        if (clayPanel != null) {
            clayPanel = null;
            return;
        }
        closeMorphPanel();
        clayPanel = newClayPanel();
        clayPanel.layout(layout.panel.w, height - SIDEBAR_TOP - WINDOW_MARGIN, SIDEBAR_TOP);
    }

    private ClayHistoryPanel newClayPanel() {
        String modelId = context.configModelName();
        return new ClayHistoryPanel(ModelConfigManager.getConfig(modelId).clayStrokes,
                strokes -> ModelClay.save(modelId, strokes), () -> context.modelHandle());
    }

    public boolean grabsModel(long handle) {
        return grabbingModel && !modelLoading && context.modelHandle() == handle;
    }

    public org.joml.Vector2d grabMousePosition(boolean initial) {
        if (!grabbingModel || width <= 0 || height <= 0) return null;
        return initial ? grabStart : grabEnd;
    }

    private org.joml.Vector2d toNdc(double x, double y) {
        return new org.joml.Vector2d(2d * x / width - 1d, 1d - 2d * y / height);
    }

    public void finishModelDrag() {
        if (!releasePending) return;
        releasePending = false;
        if (arranging && dragPanel != null) {
            ClayStroke stroke = ModelGrabController.finishClay(context.modelHandle());
            if (stroke != null) dragPanel.add(stroke);
        } else {
            ModelGrabController.clear();
        }
        grabbingModel = arranging = false;
        dragPanel = null;
    }

    public SkinEditorCamera editorCamera() { return camera; }
    private ModelPartPicker.Hit picked;
    private ModelMorphPanel morphPanel;
    private boolean morphOpen;
    private boolean dragMorphMode, restoreSelection;
    private final MorphDragGesture morphDrag = new MorphDragGesture(this);
    private ButtonTarget hoveredButton = ButtonTarget.NONE;
    private Layout layout = Layout.empty();

    private enum ButtonTarget {
        NONE,
        SHOW_ALL,
        HIDE_ALL,
        INVERT,
        DONE
    }

    public MaterialVisibilityScreen(MaterialScreenContext context) {
        this(context, () -> java.util.Optional.of(context));
    }

    private MaterialVisibilityScreen(MaterialScreenContext context,
            java.util.function.Supplier<java.util.Optional<MaterialScreenContext>> liveContext) {
        super(Component.translatable("gui.mmdskin.material_visibility.title"));
        camera = new SkinEditorCamera(context.subjectUuid());
        this.liveContext = liveContext;
        this.context = context;
        modelLoading = context.modelHandle() == 0L;
        loadMaterials();
    }

    public static MaterialVisibilityScreen createForPlayer() {
        return SERVICE.createPlayerContext().map(ctx -> new MaterialVisibilityScreen(ctx, SERVICE::createPlayerContext)).orElse(null);
    }

    public static void openFromHotkey(Minecraft client, KeyMapping key) {
        if (!key.consumeClick() || client.screen != null) return;
        MaterialVisibilityScreen screen = createForPlayer();
        if (screen != null) client.setScreen(screen);
        else client.gui.setOverlayMessage(Component.translatable("message.mmdskin.player.model_not_found"), false);
    }

    public static MaterialVisibilityScreen createForMaid(UUID maidUUID, String maidName) {
        return SERVICE.createMaidContext(maidUUID, maidName)
                .map(ctx -> new MaterialVisibilityScreen(ctx, () -> SERVICE.createMaidContext(maidUUID, maidName)))
                .orElse(null);
    }

    public static MaterialVisibilityScreen createForEntity(ModelEntityTarget target) {
        return SERVICE.createEntityContext(target)
                .map(ctx -> new MaterialVisibilityScreen(ctx, () -> SERVICE.createEntityContext(target)))
                .orElse(null);
    }

    com.shiroha.mmdskin.render.backend.BaseModelInstance editorModel() {
        return liveContext.get().map(MaterialScreenContext::model)
                .filter(com.shiroha.mmdskin.render.backend.BaseModelInstance.class::isInstance)
                .map(com.shiroha.mmdskin.render.backend.BaseModelInstance.class::cast).orElse(null);
    }

    @Override
    public void tick() {
        super.tick();
        if (!minecraft.isWindowActive()) {
            morphDrag.cancel();
            if (grabbingModel) {
                releasePending = grabbingModel = arranging = false;
                ModelGrabController.clear();
            }
            if (clayPanel != null) clayPanel.release();
        }
        refreshContext();
        if (++entityRefreshTicks >= 20) {
            entityRefreshTicks = 0;
            entityPanel.setTargets(NearbyMmdEntities.scan(false));
        }
    }

    private void refreshContext() {
        var current = liveContext.get().orElse(null);
        modelLoading = current == null || current.modelHandle() == 0;
        if (modelLoading || current.modelHandle() != context.modelHandle() || current.model() != context.model()) {
            morphDrag.cancel();
            if (grabbingModel) {
                releasePending = grabbingModel = arranging = false;
                ModelGrabController.clear();
            }
        }
        if (modelLoading || current.modelHandle() == context.modelHandle() && current.model() == context.model()) return;
        boolean sameAsset = current.configModelName().equals(context.configModelName());
        boolean reopenMorphs = sameAsset && morphOpen;
        if (!sameAsset) clayPanel = null;
        int previousMorph = selectedMorph;
        if (morphPanel != null) morphPanel.save();
        if (!sameAsset) morphDrag.history.clear();
        closeMorphPanel();
        ModelPartPicker.cancel(this);
        morphPanel = null;
        if (!sameAsset) picked = null;
        selectedMorph = -1;
        context = current;
        // Carry in-progress visibility edits across a sidecar-triggered model reload.
        var hidden = SERVICE.snapshotHiddenMaterials(materials);
        if (sameAsset && !hidden.equals(initialHiddenMaterials)) saveMaterialVisibility();
        loadMaterials();
        if (picked != null && materials.stream().noneMatch(m -> m.index() == picked.material())) picked = null;
        if (reopenMorphs) {
            openMorphPanel();
            selectedMorph = previousMorph;
        }
        updateSelection();
    }

    private void updateSelection() {
        if (cursorOnly()) return;
        ModelPartPicker.select(this, context.modelHandle(), picked == null ? -1 : picked.material(), selectedMorph);
    }

    @Override
    protected void interfaceVisibilityChanged() {
        if (morphPanel != null) morphPanel.save();
        if (clayPanel != null) clayPanel.release();
        // A pending material click should not open a panel after the interface disappears.
        if (morphDrag.active()) ModelPartPicker.clearSelection(this);
        else {
            ModelPartPicker.cancel(this);
            if (!cursorOnly()) updateSelection();
        }
    }

    @Override
    protected void init() {
        super.init();
        morphDrag.cancel();
        camera.open(minecraft);
        updateSelection();
        updateLayout();
        if (morphOpen) morphPanel.layout(layout.panel.w, height);
        if (clayPanel != null) clayPanel.layout(layout.panel.w, height - SIDEBAR_TOP - WINDOW_MARGIN, SIDEBAR_TOP);
        entityPanel.setTargets(NearbyMmdEntities.scan(false));
        addSearchField();
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        Minecraft minecraft = Minecraft.getInstance();
        try {
            if (pendingClose && minecraft.screen == this) {
                pendingClose = false;
                onClose();
                return;
            }
            ModelPartPicker.finishFrame(this);
            if (restoreSelection && !morphDrag.active()) {
                restoreSelection = false;
                updateSelection();
            }
            if (cursorOnly()) {
                morphDrag.hideGuides();
                return;
            }
            updateLayout();
            updateHoverState(mouseX, mouseY);
            updateScrollAnimation();
            boolean tabDown = isTabDown();
            boolean showMorphs = !modelLoading && minecraft.isWindowActive() && (tabDown || dragMorphMode)
                    && supportsPmxInteraction() && cameraButton < 0 && !grabbingModel;
            if (modelLoading) {
                morphDrag.hideGuides();
                TranslucentTrayChrome.drawPanel(guiGraphics, layout.panel.x, layout.panel.y, layout.panel.w, layout.panel.h);
                guiGraphics.drawString(font, Component.translatable("gui.mmdskin.material_visibility.loading"),
                        layout.header.x, layout.header.y, TranslucentTrayChrome.BODY_TEXT);
                entityPanel.draw(guiGraphics, font, context.subjectUuid(), mouseX, mouseY);
                return;
            }
            ModelPartPicker.drawOutline(this);
            renderFallback(guiGraphics);
            morphDrag.drawGuides(guiGraphics, font, showMorphs, context.modelHandle(), mouseX, mouseY, this::inViewport, tabDown || dragMorphMode);
            if (clayPanel != null) {
                clayPanel.render(guiGraphics, font, mouseX, mouseY);
            } else if (morphOpen) {
                morphPanel.draw(guiGraphics);
            } else {
                entityPanel.draw(guiGraphics, font, context.subjectUuid(), mouseX, mouseY);
            }
            renderLeftTabs(guiGraphics, mouseX, mouseY);
            super.render(guiGraphics, mouseX, mouseY, partialTick);
            morphDrag.draw(guiGraphics, font);
            if (layout.header.contains(mouseX, mouseY)) {
                guiGraphics.renderComponentTooltip(font, List.of(Component.translatable("gui.mmdskin.skin.orbit"),
                        Component.translatable("gui.mmdskin.skin.pan"), Component.translatable("gui.mmdskin.skin.zoom"),
                        Component.translatable("gui.mmdskin.skin.grab"), Component.translatable("gui.mmdskin.cursor_only")),
                        mouseX, mouseY);
            }
        } catch (Throwable throwable) {
            closeAfterFailure(throwable);
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!cursorOnly() && !modelLoading && button == 0) {
            if (layout.dragMorphButton.contains(mouseX, mouseY) && supportsPmxInteraction()) {
                dragMorphMode = !dragMorphMode;
                if (dragMorphMode) openMorphPanel();
                return true;
            }
            if (layout.morphButton.contains(mouseX, mouseY) && context.model() != null) {
                clayPanel = null;
                if (morphOpen) closeMorphPanel();
                else openMorphPanel();
                return true;
            }
            if (layout.clayButton.contains(mouseX, mouseY) && supportsPmxInteraction()) {
                dragMorphMode = false;
                toggleClayMode();
                return true;
            }
        }
        if (!cursorOnly() && !modelLoading && clayPanel != null && clayPanel.contains(mouseX, mouseY)) {
            return button != 0 || clayPanel.click(mouseX, mouseY);
        }
        if (!cursorOnly() && (!morphOpen && clayPanel == null || modelLoading) && entityPanel.contains(mouseX, mouseY)) {
            ModelEntityTarget target = button == 0 ? entityPanel.targetAt(mouseX, mouseY) : null;
            if (target != null && !target.uuid().equals(context.subjectUuid())) switchFocusTarget(target);
            return true;
        }
        if (modelLoading) return true;
        if ((button == 1 || button == 2) && inViewport(mouseX, mouseY)) {
            cameraButton = button;
            pressX = mouseX;
            pressY = mouseY;
            pressTime = net.minecraft.Util.getMillis();
            cameraDragged = false;
            setFocused(null);
            return true;
        }
        if (button != 0) {
            return cursorOnly() || super.mouseClicked(mouseX, mouseY, button);
        }
        if (supportsPmxInteraction() && inViewport(mouseX, mouseY)
                && (isTabDown() || dragMorphMode && !hasControlDown() && !hasShiftDown())) {
            ModelGrabController.clear();
            setFocused(null);
            if (morphPanel != null) morphPanel.save();
            restoreSelection = true;
            morphDrag.press(context.modelHandle(), context.configModelName(), mouseX, mouseY, (key, value) -> {
                if (morphPanel != null) morphPanel.acceptDrag(key, value, morphOpen);
            });
            return true;
        }
        if ((cursorOnly() || hasControlDown() || hasShiftDown()) && supportsPmxInteraction() && inViewport(mouseX, mouseY)) {
            ModelGrabController.clear();
            grabStart = grabEnd = toNdc(mouseX, mouseY);
            releasePending = false;
            arranging = hasControlDown();
            if (arranging) {
                if (clayPanel == null && !cursorOnly()) toggleClayMode();
                dragPanel = clayPanel != null ? clayPanel : newClayPanel();
            }
            grabbingModel = true;
            setFocused(null);
            return true;
        }
        if (cursorOnly()) return true;
        if (searchField.isMouseOver(mouseX, mouseY)) return super.mouseClicked(mouseX, mouseY, button);
        if (morphOpen && morphPanel.contains(mouseX, mouseY)) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (!layout.panel.contains(mouseX, mouseY)) {
            setFocused(null);
            ModelPartPicker.request(this, context.modelHandle(), mouseX, mouseY, this::selectPart);
            return true;
        }
        setFocused(null);
        updateHoverState((int) mouseX, (int) mouseY);

        if (layout.showAllButton.contains(mouseX, mouseY)) {
            SERVICE.setAllVisible(context, materials, true);
            return true;
        }
        if (layout.hideAllButton.contains(mouseX, mouseY)) {
            SERVICE.setAllVisible(context, materials, false);
            return true;
        }
        if (layout.invertButton.contains(mouseX, mouseY)) {
            SERVICE.invertSelection(context, materials);
            return true;
        }
        if (layout.doneButton.contains(mouseX, mouseY)) {
            pendingClose = true;
            return true;
        }
        if (layout.listBox.contains(mouseX, mouseY) && hoveredCard >= 0 && hoveredCard < search.results().size()) {
            var material = search.results().get(hoveredCard);
            if (mouseX >= layout.listBox.x + layout.listBox.w - 29
                    && context.model() instanceof com.shiroha.mmdskin.render.backend.BaseModelInstance model
                    && model.supportsMaterialMaps(material.index())) {
                try {
                    var editor = new MaterialMapsScreen(this, model, material);
                    editingMaps = true;
                    minecraft.setScreen(editor);
                } catch (java.io.IOException | RuntimeException e) {
                    LOGGER.warn("Could not open material editor", e);
                    minecraft.gui.setOverlayMessage(Component.translatable("gui.mmdskin.material_maps.save_failed"), false);
                }
                return true;
            }
            SERVICE.toggleMaterial(context, search.results(), hoveredCard);
            return true;
        }

        return true;
    }

    private boolean inViewport(double x, double y) {
        if (cursorOnly()) return true;
        return !layout.panel.contains(x, y) && !(supportsPmxInteraction() && layout.dragMorphButton.contains(x, y)) && !layout.clayButton.contains(x, y) && !layout.morphButton.contains(x, y)
                && (clayPanel != null ? !clayPanel.contains(x, y) : morphOpen ? !morphPanel.contains(x, y) : !entityPanel.contains(x, y));
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (button == 0 && morphDrag.active()) { morphDrag.move(x, y); return true; }
        if (button == 0 && grabbingModel) {
            grabEnd = toNdc(x, y);
            return true;
        }
        if (!cursorOnly() && button == 0 && clayPanel != null && clayPanel.drag(x, y)) return true;
        if (button != cameraButton) return cursorOnly() || super.mouseDragged(x, y, button, dx, dy);
        if (!cameraDragged) {
            dx = x - pressX;
            dy = y - pressY;
            if (dx * dx + dy * dy < 9.0) return true;
            cameraDragged = true;
        }
        if (button == 1) camera.orbit(dx, dy);
        else camera.pan(dx, dy, height);
        return true;
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (button == 0 && morphDrag.active()) { morphDrag.release(x, y); return true; }
        if (!cursorOnly() && button == 0 && clayPanel != null && clayPanel.release()) return true;
        if (button == 0 && grabbingModel) {
            grabEnd = toNdc(x, y);
            releasePending = true;
            return true;
        }
        if (button != cameraButton) {
            boolean handled = cursorOnly() || super.mouseReleased(x, y, button);
            if (button == 0 && morphPanel != null) morphPanel.save();
            return handled;
        }
        cameraButton = -1;
        if (!cameraDragged && net.minecraft.Util.getMillis() - pressTime < 350 && inViewport(x, y)) {
            if (button == 1) {
                if (!cursorOnly()) selectPart(null);
            } else ModelPartPicker.requestFocus(this, context.modelHandle(), x, y, camera::focus);
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (morphDrag.scroll(delta)) return true;
        if (grabbingModel && !arranging && !releasePending) {
            ClayHistoryPanel.adjustSphereRadius(delta);
            return true;
        }
        if (inViewport(mouseX, mouseY)) {
            camera.zoom(delta);
            return true;
        }
        if (!modelLoading && clayPanel != null && clayPanel.scroll(mouseX, mouseY, delta)) return true;
        if ((!morphOpen && clayPanel == null || modelLoading) && entityPanel.scroll(mouseX, mouseY, delta)) return true;
        if (morphOpen && morphPanel.scroll(mouseX, mouseY, delta)) return true;
        if (!layout.listBox.contains(mouseX, mouseY)) {
            return super.mouseScrolled(mouseX, mouseY, delta);
        }
        float step = 12.0f;
        targetScroll -= (float) delta * step;
        targetScroll = Mth.clamp(targetScroll, 0.0f, maxScroll());
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_TAB && !(getFocused() instanceof net.minecraft.client.gui.components.EditBox)) {
            return true;
        }
        if (!modelLoading && !isDragging() && !grabbingModel && !(getFocused() instanceof net.minecraft.client.gui.components.EditBox)
                && morphDrag.historyShortcut(keyCode, modifiers, context.configModelName(), context.modelHandle(),
                () -> { if (morphPanel != null) morphPanel.save(); },
                () -> { if (morphPanel != null) morphPanel.reload(morphOpen); })) return true;
        if (keyCode == 256) {
            this.onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void onClose() {
        super.onClose();
    }

    @Override
    public void removed() {
        morphDrag.cancel();
        if (grabbingModel) {
            grabbingModel = false;
            ModelGrabController.clear();
        }
        cameraButton = -1;
        camera.close(minecraft);
        ModelPartPicker.cancel(this);
        if (morphPanel != null) morphPanel.save();
        if (editingMaps) editingMaps = false;
        else saveMaterialVisibility();
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void selectPart(ModelPartPicker.Hit hit) {
        picked = hit;
        selectedMorph = -1;
        updateSelection();
        if (hit == null) {
            closeMorphPanel();
            return;
        }
        if (search.results().stream().noneMatch(m -> m.index() == hit.material())) searchField.setValue("");
        for (int i = 0; i < search.results().size(); i++) {
            if (search.results().get(i).index() == hit.material()) {
                openMorphPanel();
                targetScroll = animatedScroll = Mth.clamp(LIST_PADDING + i * (CARD_HEIGHT + CARD_GAP)
                        - (layout.listBox.h - CARD_HEIGHT) / 2f, 0f, maxScroll());
                break;
            }
        }
    }

    private void openMorphPanel() {
        if (context.model() == null) return;
        clayPanel = null;
        if (morphPanel == null) morphPanel = new ModelMorphPanel(context, font, this::addRenderableWidget,
                this::removeWidget, index -> { selectedMorph = index; updateSelection(); }, morphDrag.history);
        if (!morphOpen) {
            morphOpen = true;
            updateLayout();
            morphPanel.layout(layout.panel.w, height);
        }
        String name = picked == null ? "" : materials.stream().filter(m -> m.index() == picked.material())
                .map(MaterialEntryState::name).findFirst().orElse("");
        morphPanel.select(picked, name);
    }

    private void closeMorphPanel() {
        if (!morphOpen) return;
        morphPanel.save();
        dragMorphMode = false;
        morphOpen = false;
        selectedMorph = -1;
        updateSelection();
        setFocused(null);
        clearWidgets();
        updateLayout();
        addSearchField();
    }

    private void addSearchField() {
        searchField = addRenderableWidget(search.field(font, layout.header.x, layout.listBox.y - 20, layout.header.w,
                () -> { targetScroll = animatedScroll = 0f; hoveredCard = -1; }));
    }

    private void switchFocusTarget(ModelEntityTarget target) {
        MaterialVisibilityScreen next = createForEntity(target);
        if (next == null) {
            minecraft.gui.setOverlayMessage(Component.translatable("gui.mmdskin.material_visibility.loading"), false);
            return;
        }
        minecraft.setScreen(next);
    }

    private void updateLayout() {
        int panelWidth = Mth.clamp(Math.round(this.width * 0.14f), MIN_WINDOW_WIDTH, MAX_WINDOW_WIDTH);
        panelWidth = Math.min(panelWidth, Math.max(84, (this.width - 36) / 3));
        int panelHeight = this.height - WINDOW_MARGIN * 2;
        int panelX = this.width - panelWidth - WINDOW_MARGIN;
        int panelY = WINDOW_MARGIN;

        UiRect panel = new UiRect(panelX, panelY, panelWidth, panelHeight);
        UiRect header = new UiRect(panelX + 8, panelY + 5, panelWidth - 16, HEADER_HEIGHT);
        entityPanel.layout(WINDOW_MARGIN, SIDEBAR_TOP, panelWidth, height - SIDEBAR_TOP - WINDOW_MARGIN);

        int doneY = panel.y + panel.h - BUTTON_HEIGHT - 6;
        UiRect doneButton = new UiRect(header.x, doneY, header.w, BUTTON_HEIGHT);

        int rowY = doneY - BUTTON_HEIGHT - BUTTON_GAP;
        int rowButtonWidth = (header.w - BUTTON_GAP * 2) / 3;
        UiRect showAllButton = new UiRect(header.x, rowY, rowButtonWidth, BUTTON_HEIGHT);
        UiRect hideAllButton = new UiRect(header.x + rowButtonWidth + BUTTON_GAP, rowY, rowButtonWidth, BUTTON_HEIGHT);
        UiRect invertButton = new UiRect(header.x + (rowButtonWidth + BUTTON_GAP) * 2, rowY, rowButtonWidth, BUTTON_HEIGHT);

        int listY = header.y + header.h + 22;
        int half = (panelWidth - BUTTON_GAP) / 2;
        UiRect morphButton = new UiRect(WINDOW_MARGIN, WINDOW_MARGIN, supportsPmxInteraction() ? half : panelWidth, BUTTON_HEIGHT);
        UiRect clayButton = new UiRect(WINDOW_MARGIN + half + BUTTON_GAP, WINDOW_MARGIN, panelWidth - half - BUTTON_GAP, BUTTON_HEIGHT);
        int dragX = WINDOW_MARGIN + panelWidth + BUTTON_GAP;
        int dragWidth = Math.min(font.width(Component.translatable("gui.mmdskin.model_morph.drag")) + 12, panelX - dragX - BUTTON_GAP);
        UiRect dragMorphButton = new UiRect(dragX, WINDOW_MARGIN, Math.max(0, dragWidth), BUTTON_HEIGHT);
        int listBottom = rowY - 4;
        int listHeight = Math.max(48, listBottom - listY);
        UiRect listBox = new UiRect(header.x, listY, header.w, listHeight);
        layout = new Layout(panel, header, listBox,
                showAllButton, hideAllButton, invertButton, doneButton, morphButton, clayButton, dragMorphButton);
        if (searchField != null) {
            searchField.setX(header.x);
            searchField.setWidth(header.w);
        }

        float maxScroll = maxScroll();
        targetScroll = Mth.clamp(targetScroll, 0.0f, maxScroll);
        animatedScroll = Mth.clamp(animatedScroll, 0.0f, maxScroll);
    }

    private void updateHoverState(int mouseX, int mouseY) {
        hoveredButton = ButtonTarget.NONE;
        hoveredCard = -1;

        if (layout.showAllButton.contains(mouseX, mouseY)) {
            hoveredButton = ButtonTarget.SHOW_ALL;
            return;
        }
        if (layout.hideAllButton.contains(mouseX, mouseY)) {
            hoveredButton = ButtonTarget.HIDE_ALL;
            return;
        }
        if (layout.invertButton.contains(mouseX, mouseY)) {
            hoveredButton = ButtonTarget.INVERT;
            return;
        }
        if (layout.doneButton.contains(mouseX, mouseY)) {
            hoveredButton = ButtonTarget.DONE;
            return;
        }

        if (!layout.listBox.contains(mouseX, mouseY) || search.results().isEmpty()) {
            return;
        }
        float listTop = layout.listBox.y + LIST_PADDING;
        float itemStride = CARD_HEIGHT + CARD_GAP;
        float localY = (float) mouseY - listTop + animatedScroll;
        if (localY < 0.0f) {
            return;
        }
        int index = (int) (localY / itemStride);
        if (index < 0 || index >= search.results().size()) {
            return;
        }
        float offsetInItem = localY - index * itemStride;
        if (offsetInItem <= CARD_HEIGHT) {
            hoveredCard = index;
        }
    }

    private void updateScrollAnimation() {
        targetScroll = Mth.clamp(targetScroll, 0.0f, maxScroll());
        animatedScroll = Mth.lerp(0.24f, animatedScroll, targetScroll);
        if (Math.abs(animatedScroll - targetScroll) < 0.25f) {
            animatedScroll = targetScroll;
        }
    }

    private float maxScroll() {
        int count = search.results().size();
        float contentHeight = count <= 0
                ? 0.0f
                : LIST_PADDING * 2.0f + count * CARD_HEIGHT + Math.max(0, count - 1) * CARD_GAP;
        return Math.max(0.0f, contentHeight - layout.listBox.h);
    }

    private void renderFallback(GuiGraphics guiGraphics) {
        TranslucentTrayChrome.drawOverlay(guiGraphics, this.width, this.height);
        TranslucentTrayChrome.drawPanel(guiGraphics, layout.panel.x, layout.panel.y, layout.panel.w, layout.panel.h);

        guiGraphics.drawString(this.font, this.title.getString(), layout.header.x, layout.header.y + 1, TranslucentTrayChrome.TITLE_TEXT, false);
        guiGraphics.drawString(this.font, shorten(context.modelName(), 8), layout.header.x, layout.header.y + 10, TranslucentTrayChrome.SUBTITLE_TEXT, false);
        guiGraphics.drawString(this.font, visibleCount() + " / " + materials.size(), layout.header.x, layout.header.y + 19, TranslucentTrayChrome.DETAIL_TEXT, false);

        guiGraphics.drawString(font, Component.translatable("gui.mmdskin.material_visibility.pick"),
                layout.header.x, layout.header.y + 30, TranslucentTrayChrome.DETAIL_TEXT, false);
        drawFallbackButton(guiGraphics, layout.showAllButton, Component.translatable("gui.mmdskin.material_visibility.show_all").getString(), hoveredButton == ButtonTarget.SHOW_ALL);
        drawFallbackButton(guiGraphics, layout.hideAllButton, Component.translatable("gui.mmdskin.material_visibility.hide_all").getString(), hoveredButton == ButtonTarget.HIDE_ALL);
        drawFallbackButton(guiGraphics, layout.invertButton, Component.translatable("gui.mmdskin.material_visibility.invert").getString(), hoveredButton == ButtonTarget.INVERT);
        drawFallbackButton(guiGraphics, layout.doneButton, Component.translatable("gui.done").getString(), hoveredButton == ButtonTarget.DONE);
        UiRect list = layout.listBox;
        TranslucentTrayChrome.fillListArea(guiGraphics, list.x, list.y, list.w, list.h);
        if (search.results().isEmpty()) {
            guiGraphics.drawCenteredString(this.font, Component.translatable("gui.mmdskin.search.empty"), list.centerX(), list.centerY() - 4, TranslucentTrayChrome.BODY_TEXT);
            return;
        }

        int y = Math.round(list.y + LIST_PADDING - animatedScroll);
        guiGraphics.enableScissor(list.x, list.y, list.x + list.w, list.y + list.h);
        for (int i = 0; i < search.results().size(); i++) {
            MaterialEntryState card = search.results().get(i);
            if (y + CARD_HEIGHT < list.y) {
                y += CARD_HEIGHT + CARD_GAP;
                continue;
            }
            if (y > list.y + list.h) {
                break;
            }
            boolean hovered = i == hoveredCard;
            int bg = card.visible()
                    ? TranslucentTrayChrome.cardBackground(false, hovered)
                    : (hovered ? 0x66FFFFFF : TranslucentTrayChrome.BUTTON_HOVER);
            guiGraphics.fill(list.x + 4, y, list.x + list.w - 4, y + CARD_HEIGHT, bg);
            if (picked != null && picked.material() == card.index()) {
                guiGraphics.fill(list.x + 4, y, list.x + list.w - 4, y + CARD_HEIGHT, TranslucentTrayChrome.ACCENT_STRIP);
                guiGraphics.fill(list.x + 4, y, list.x + 6, y + CARD_HEIGHT, TranslucentTrayChrome.ACCENT);
            }
            guiGraphics.drawString(this.font, font.plainSubstrByWidth(buildMaterialLabel(card), list.w - 38),
                    list.x + 7, y + 3, TranslucentTrayChrome.BODY_TEXT, false);
            if (context.model() instanceof com.shiroha.mmdskin.render.backend.BaseModelInstance model
                    && model.supportsMaterialMaps(card.index())) {
                var rect = new UiRect(list.x + list.w - 29, y, 25, CARD_HEIGHT);
                drawFallbackButton(guiGraphics, rect, "PBR", hovered);
            }
            y += CARD_HEIGHT + CARD_GAP;
        }
        guiGraphics.disableScissor();
    }

    private void renderLeftTabs(GuiGraphics graphics, int mouseX, int mouseY) {
        if (context.model() != null) drawTab(graphics, layout.morphButton, "gui.mmdskin.model_morph.title", morphOpen, mouseX, mouseY);
        if (supportsPmxInteraction()) drawTab(graphics, layout.dragMorphButton, "gui.mmdskin.model_morph.drag", dragMorphMode, mouseX, mouseY);
        if (supportsPmxInteraction()) drawTab(graphics, layout.clayButton, "gui.mmdskin.clay.button", clayPanel != null, mouseX, mouseY);
    }

    private void drawTab(GuiGraphics graphics, UiRect rect, String key, boolean selected, int mouseX, int mouseY) {
        drawFallbackButton(graphics, rect, font.plainSubstrByWidth(Component.translatable(key).getString(), Math.max(0, rect.w - 4)), rect.contains(mouseX, mouseY));
        if (selected) graphics.fill(rect.x, rect.y + rect.h - 2, rect.x + rect.w, rect.y + rect.h, TranslucentTrayChrome.ACCENT);
    }

    private void drawFallbackButton(GuiGraphics guiGraphics, UiRect rect, String text, boolean hovered) {
        TranslucentTrayChrome.drawButton(guiGraphics, this.font, rect.x, rect.y, rect.w, rect.h, text, hovered, true);
    }

    private void loadMaterials() {
        materials.clear();
        materials.addAll(SERVICE.loadMaterials(context));
        search.update(materials);
        initialHiddenMaterials.clear();
        initialHiddenMaterials.addAll(SERVICE.snapshotHiddenMaterials(materials));
    }

    private void saveMaterialVisibility() {
        SERVICE.saveIfChanged(context, materials, initialHiddenMaterials);
    }

    private int visibleCount() {
        int count = 0;
        for (MaterialEntryState material : materials) {
            if (material.visible()) {
                count++;
            }
        }
        return count;
    }

    private void closeAfterFailure(Throwable throwable) {
        LOGGER.error("[MaterialVisibility] Native material visibility render failed and will close", throwable);
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen == this) {
            minecraft.setScreen(null);
        }
    }

    private static String buildMaterialLabel(MaterialEntryState entry) {
        String name = entry.name() == null || entry.name().isEmpty()
                ? Component.translatable("gui.mmdskin.material_visibility.unnamed").getString()
                : entry.name();
        String state = Component.translatable(
                entry.visible()
                        ? "gui.mmdskin.material_visibility.on"
                        : "gui.mmdskin.material_visibility.off"
        ).getString();
        return shorten(name, 12) + " [" + state + "]";
    }

    private static String shorten(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        if (maxChars <= 3) {
            return text.substring(0, Math.max(0, maxChars));
        }
        return text.substring(0, maxChars - 2) + "..";
    }

    record UiRect(int x, int y, int w, int h) {
        static UiRect empty() {
            return new UiRect(0, 0, 0, 0);
        }

        boolean contains(double px, double py) {
            return px >= x && py >= y && px <= x + w && py <= y + h;
        }

        int centerX() {
            return x + w / 2;
        }

        int centerY() {
            return y + h / 2;
        }
    }

    private record Layout(
            UiRect panel,
            UiRect header,
            UiRect listBox,
            UiRect showAllButton,
            UiRect hideAllButton,
            UiRect invertButton,
            UiRect doneButton,
            UiRect morphButton,
            UiRect clayButton,
            UiRect dragMorphButton
    ) {
        static Layout empty() {
            UiRect empty = UiRect.empty();
            return new Layout(empty, empty, empty, empty, empty, empty, empty, empty, empty, empty);
        }
    }
}
