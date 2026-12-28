/* 职责：以原生 GuiGraphics 渲染模型选择界面。 */
package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.entity.ModelEntityTarget;
import com.shiroha.mmdskin.ui.chrome.TranslucentTrayChrome;
import net.minecraft.Util;
import com.shiroha.mmdskin.ui.selector.application.ModelSelectionApplicationService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 文件职责：提供玩家模型选择原生界面。 */
public class ModelSelectorScreen extends Screen {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final ModelSelectionApplicationService SERVICE = ModelSelectorServices.modelSelection();

    private static final int WINDOW_MARGIN = 10;
    private static final int MIN_WINDOW_WIDTH = 150;
    private static final int MAX_WINDOW_WIDTH = 190;
    private static final int MIN_WINDOW_HEIGHT = 220;

    private static final int HEADER_HEIGHT = 30;
    private static final int BUTTON_HEIGHT = 16;
    private static final int BUTTON_GAP = 4;
    private static final int LIST_PADDING = 5;
    private static final int CARD_HEIGHT = 14;
    private static final int CARD_GAP = 4;

    private final List<ModelSelectionApplicationService.ModelCard> modelCards = new ArrayList<>();
    private final ModelEntityPanel entityPanel = new ModelEntityPanel();

    private ModelEntityTarget selectedTarget;
    private String currentModel;
    private boolean pendingClose;
    private String pendingSettingsModel;

    private final SelectorSearch<ModelSelectionApplicationService.ModelCard> search = new SelectorSearch<>(ModelSelectionApplicationService.ModelCard::displayName,
            "gui.mmdskin.search.models");
    private net.minecraft.client.gui.components.EditBox searchField;
    private float targetScroll;
    private float animatedScroll;
    private int hoveredCard = -1;
    private String marqueeModelId;
    private long marqueeStart;
    private int entityRefreshTicks;
    private ButtonTarget hoveredButton = ButtonTarget.NONE;
    private Layout layout = Layout.empty();

    private enum ButtonTarget {
        NONE,
        DONE,
        REFRESH,
        SETTINGS,
        OPEN_FOLDER
    }

    public ModelSelectorScreen() {
        super(Component.translatable("gui.mmdskin.model_selector"));
        reloadModelCards();
        reloadEntityTargets();
    }

    @Override
    public void tick() {
        if (selectedTarget != null && selectedTarget.localPlayer()) currentModel = SERVICE.getCurrentModel();
        if (++entityRefreshTicks >= 20) {
            entityRefreshTicks = 0;
            reloadEntityTargets();
        }
    }

    @Override
    protected void init() {
        super.init();
        updateLayout();
        searchField = addRenderableWidget(search.field(font, layout.header.x, layout.listBox.y - 20, layout.listBox.w,
                () -> { targetScroll = animatedScroll = 0f; hoveredCard = -1; }));
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        Minecraft minecraft = Minecraft.getInstance();
        try {
            updateLayout();
            updateHoverState(mouseX, mouseY);
            updateScrollAnimation();
            String hoveredId = hoveredCard < 0 ? null : search.results().get(hoveredCard).modelId();
            if (!java.util.Objects.equals(marqueeModelId, hoveredId)) {
                marqueeModelId = hoveredId;
                marqueeStart = Util.getMillis();
            }
            renderFallback(guiGraphics);
            entityPanel.draw(guiGraphics, font, selectedTarget == null ? null : selectedTarget.uuid(), mouseX, mouseY);
            super.render(guiGraphics, mouseX, mouseY, partialTick);
            if (hoveredButton == ButtonTarget.OPEN_FOLDER) {
                guiGraphics.renderTooltip(this.font,
                        Component.translatable("gui.mmdskin.model_selector.open_folder"), mouseX, mouseY);
            }
            flushPendingActions(minecraft);
        } catch (Throwable throwable) {
            closeAfterFailure(throwable);
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return super.mouseClicked(mouseX, mouseY, button);
        }

        if (searchField.isMouseOver(mouseX, mouseY)) return super.mouseClicked(mouseX, mouseY, button);
        setFocused(null);
        updateHoverState((int) mouseX, (int) mouseY);
        if (entityPanel.contains(mouseX, mouseY)) {
            ModelEntityTarget target = entityPanel.targetAt(mouseX, mouseY);
            if (target != null) selectTarget(target);
            return true;
        }
        if (!layout.panel.contains(mouseX, mouseY)) {
            return super.mouseClicked(mouseX, mouseY, button);
        }

        if (layout.doneButton.contains(mouseX, mouseY)) {
            pendingClose = true;
            return true;
        }
        if (layout.refreshButton.contains(mouseX, mouseY)) {
            refreshModels();
            return true;
        }

        ModelSelectionApplicationService.ModelCard selectedCard = getSelectedCard();
        if (selectedCard != null
                && selectedCard.configurable()
                && layout.settingsButton.contains(mouseX, mouseY)) {
            pendingSettingsModel = selectedCard.modelId();
            return true;
        }

        if (layout.folderButton.contains(mouseX, mouseY)) {
            openModelFolder(selectedCard);
            return true;
        }

        if (layout.listBox.contains(mouseX, mouseY) && hoveredCard >= 0 && hoveredCard < search.results().size()) {
            selectModel(search.results().get(hoveredCard).modelId());
            return true;
        }

        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (entityPanel.scroll(mouseX, mouseY, delta)) return true;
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
        if (keyCode == 256) {
            this.onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void updateLayout() {
        int panelWidth = Math.min(this.width - WINDOW_MARGIN * 2,
                Mth.clamp(Math.round(this.width * 0.14f), MIN_WINDOW_WIDTH, MAX_WINDOW_WIDTH));
        int panelHeight = Math.max(MIN_WINDOW_HEIGHT, this.height - WINDOW_MARGIN * 2);
        int entityWidth = Mth.clamp(this.width / 5, 92, 132);
        panelWidth = Math.min(panelWidth, this.width - entityWidth - WINDOW_MARGIN * 3);
        int panelX = this.width - panelWidth - WINDOW_MARGIN;
        int panelY = WINDOW_MARGIN;

        UiRect panel = new UiRect(panelX, panelY, panelWidth, panelHeight);
        UiRect header = new UiRect(panelX + 8, panelY + 5, panelWidth - 16, HEADER_HEIGHT);

        int buttonY = panel.y + panel.h - BUTTON_HEIGHT - 6;
        int buttonWidth = (header.w - BUTTON_GAP * 3) / 4;
        UiRect doneButton = new UiRect(header.x, buttonY, buttonWidth, BUTTON_HEIGHT);
        UiRect refreshButton = new UiRect(header.x + buttonWidth + BUTTON_GAP, buttonY, buttonWidth, BUTTON_HEIGHT);
        UiRect settingsButton = new UiRect(header.x + (buttonWidth + BUTTON_GAP) * 2, buttonY, buttonWidth, BUTTON_HEIGHT);
        UiRect folderButton = new UiRect(header.x + (buttonWidth + BUTTON_GAP) * 3, buttonY, buttonWidth, BUTTON_HEIGHT);

        int listY = header.y + header.h + 22;
        int listBottom = buttonY - 4;
        int listHeight = Math.max(48, listBottom - listY);
        entityPanel.layout(WINDOW_MARGIN, panelY, entityWidth, this.height - WINDOW_MARGIN * 2);
        UiRect listBox = new UiRect(header.x, listY, header.w, listHeight);
        layout = new Layout(panel, header, listBox,
                doneButton, refreshButton, settingsButton, folderButton);

        float maxScroll = maxScroll();
        targetScroll = Mth.clamp(targetScroll, 0.0f, maxScroll);
        animatedScroll = Mth.clamp(animatedScroll, 0.0f, maxScroll);
        if (searchField != null) {
            searchField.setX(listBox.x);
            searchField.setWidth(listBox.w);
        }
    }

    private void updateHoverState(int mouseX, int mouseY) {
        hoveredButton = ButtonTarget.NONE;
        hoveredCard = -1;

        if (layout.doneButton.contains(mouseX, mouseY)) {
            hoveredButton = ButtonTarget.DONE;
            return;
        }
        if (layout.refreshButton.contains(mouseX, mouseY)) {
            hoveredButton = ButtonTarget.REFRESH;
            return;
        }
        ModelSelectionApplicationService.ModelCard selectedCard = getSelectedCard();
        if (selectedCard != null
                && selectedCard.configurable()
                && layout.settingsButton.contains(mouseX, mouseY)) {
            hoveredButton = ButtonTarget.SETTINGS;
            return;
        }
        if (selectedCard != null && selectedCard.configurable()
                && modelFolderExists(selectedCard.modelId())
                && layout.folderButton.contains(mouseX, mouseY)) {
            hoveredButton = ButtonTarget.OPEN_FOLDER;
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
        ModelSelectionApplicationService.ModelCard selectedCard = getSelectedCard();
        String selectedName = selectedCard == null ? currentModel : selectedCard.displayName();
        String stats = Component.translatable("gui.mmdskin.model_selector.stats",
                Math.max(0, modelCards.size() - 1),
                shorten(selectedName, 8)).getString();
        guiGraphics.drawString(this.font, stats, layout.header.x, layout.header.y + 10, TranslucentTrayChrome.SUBTITLE_TEXT, false);
        if (selectedTarget != null && !SERVICE.canBindEntityModels()) {
            guiGraphics.drawString(this.font,
                    Component.translatable("message.mmdskin.model_selector.permission_required"),
                    layout.header.x, layout.header.y + 20, TranslucentTrayChrome.MUTED_TEXT, false);
        }
        drawFallbackButton(guiGraphics, layout.doneButton, Component.translatable("gui.done").getString(), hoveredButton == ButtonTarget.DONE, true);
        drawFallbackButton(guiGraphics, layout.refreshButton, Component.translatable("gui.mmdskin.model_selector.refresh_short").getString(), hoveredButton == ButtonTarget.REFRESH, true);
        boolean settingsEnabled = selectedCard != null && selectedCard.configurable();
        boolean folderEnabled = selectedCard != null && selectedCard.configurable()
                && modelFolderExists(selectedCard.modelId());
        drawFallbackButton(guiGraphics, layout.settingsButton, Component.translatable("gui.mmdskin.model_selector.settings_short").getString(), hoveredButton == ButtonTarget.SETTINGS, settingsEnabled);
        drawFallbackButton(guiGraphics, layout.folderButton, Component.translatable("gui.mmdskin.model_selector.folder_short").getString(), hoveredButton == ButtonTarget.OPEN_FOLDER, folderEnabled);


        UiRect list = layout.listBox;
        TranslucentTrayChrome.fillListArea(guiGraphics, list.x, list.y, list.w, list.h);
        if (search.results().isEmpty()) {
            guiGraphics.drawCenteredString(this.font, Component.translatable("gui.mmdskin.search.empty"), list.centerX(), list.centerY() - 4, TranslucentTrayChrome.BODY_TEXT);
            return;
        }

        int y = Math.round(list.y + LIST_PADDING - animatedScroll);
        guiGraphics.enableScissor(list.x, list.y, list.x + list.w, list.y + list.h);
        for (int i = 0; i < search.results().size(); i++) {
            ModelSelectionApplicationService.ModelCard card = search.results().get(i);
            if (y + CARD_HEIGHT < list.y) {
                y += CARD_HEIGHT + CARD_GAP;
                continue;
            }
            if (y > list.y + list.h) {
                break;
            }
            boolean selected = card.modelId().equals(currentModel);
            boolean hovered = i == hoveredCard;
            int bg = TranslucentTrayChrome.cardBackground(selected, hovered);
            guiGraphics.fill(list.x + 4, y, list.x + list.w - 4, y + CARD_HEIGHT, bg);
            String text = card.displayName();
            int textWidth = list.w - 16;
            int overflow = font.width(text) - textWidth;
            if (hovered && overflow > 0) {
                long elapsed = Util.getMillis() - marqueeStart;
                long travel = (long) (overflow * 1000.0 / 32.0);
                long time = elapsed % (travel * 2 + 1400L);
                long position = Math.min(time - 700L, travel * 2 + 700L - time);
                int shift = (int) Math.min(overflow, Math.max(0L, position) * 32 / 1000L);
                guiGraphics.enableScissor(list.x + 7, y, list.x + 7 + textWidth, y + CARD_HEIGHT);
                guiGraphics.drawString(font, text, list.x + 7 - shift, y + 3, TranslucentTrayChrome.BODY_TEXT, false);
                guiGraphics.disableScissor();
            } else {
                String visible = overflow > 0 ? font.plainSubstrByWidth(text, textWidth - font.width("…")) + "…" : text;
                guiGraphics.drawString(font, visible, list.x + 7, y + 3, TranslucentTrayChrome.BODY_TEXT, false);
            }
            y += CARD_HEIGHT + CARD_GAP;
        }
        guiGraphics.disableScissor();
    }

    private void drawScrollbar(GuiGraphics graphics, UiRect list, float scroll, float maxScroll) {
        if (maxScroll <= 0f) return;
        int contentHeight = list.h + Math.round(maxScroll);
        int thumbHeight = Math.max(16, list.h * list.h / contentHeight);
        int thumbY = list.y + Math.round((list.h - thumbHeight) * scroll / maxScroll);
        graphics.fill(list.x + list.w - 2, list.y, list.x + list.w, list.y + list.h, 0x40303030);
        graphics.fill(list.x + list.w - 2, thumbY, list.x + list.w, thumbY + thumbHeight, TranslucentTrayChrome.ACCENT);
    }

    private void openModelFolder(ModelSelectionApplicationService.ModelCard card) {
        if (card == null || !card.configurable()) return;
        ModelCatalogEntry entry = ModelCatalogEntry.findByFolderName(card.modelId());
        if (entry == null) return;
        Path folder = Path.of(entry.getFolderPath());
        if (!Files.isDirectory(folder)) return;
        try {
            Util.getPlatform().openFile(folder.toFile());
        } catch (RuntimeException error) {
            LOGGER.warn("Could not open model folder {}", folder, error);
            Minecraft.getInstance().gui.setOverlayMessage(
                    Component.translatable("gui.mmdskin.model_selector.open_folder_failed"), false);
        }
    }

    private static boolean modelFolderExists(String modelName) {
        ModelCatalogEntry entry = ModelCatalogEntry.findByFolderName(modelName);
        return entry != null;
    }

    private void drawFallbackButton(GuiGraphics graphics, UiRect rect, String text, boolean hovered, boolean enabled) {
        TranslucentTrayChrome.drawButton(graphics, font, rect.x, rect.y, rect.w, rect.h, text, hovered, enabled);
    }

    private void reloadModelCards() {
        modelCards.clear();
        modelCards.addAll(SERVICE.loadModelCards());
        search.update(modelCards);
        currentModel = selectedTarget == null || selectedTarget.localPlayer()
                ? SERVICE.getCurrentModel()
                : selectedTarget.modelName() == null ? UIConstants.DEFAULT_MODEL_NAME : selectedTarget.modelName();
    }

    private void reloadEntityTargets() {
        UUID previousTarget = selectedTarget == null ? null : selectedTarget.uuid();
        List<ModelEntityTarget> entityTargets = SERVICE.loadEntityTargets();
        entityPanel.setTargets(entityTargets);
        selectedTarget = entityTargets.stream()
                .filter(target -> target.uuid().equals(previousTarget))
                .findFirst()
                .orElseGet(() -> entityTargets.isEmpty() ? null : entityTargets.get(0));
        if (selectedTarget != null) {
            currentModel = selectedTarget.localPlayer() ? SERVICE.getCurrentModel()
                    : selectedTarget.modelName() == null ? UIConstants.DEFAULT_MODEL_NAME : selectedTarget.modelName();
        }
    }

    private void refreshModels() {
        SERVICE.refreshModelCatalog();
        reloadModelCards();
        reloadEntityTargets();
        targetScroll = 0.0f;
        animatedScroll = 0.0f;
    }

    private void selectModel(String modelName) {
        if (selectedTarget == null) return;
        if (!SERVICE.canBindEntityModels()) {
            Minecraft.getInstance().gui.setOverlayMessage(
                    Component.translatable("message.mmdskin.model_selector.permission_required"), false);
            return;
        }
        if (!SERVICE.selectModelForTarget(selectedTarget, modelName)) {
            Minecraft.getInstance().gui.setOverlayMessage(
                    Component.translatable("message.mmdskin.model_selector.bind_failed"), false);
            return;
        }
        if (selectedTarget.localPlayer()) return;
        currentModel = modelName;
        selectedTarget = new ModelEntityTarget(selectedTarget.entityId(), selectedTarget.uuid(),
                selectedTarget.displayName(), modelName.equals(UIConstants.DEFAULT_MODEL_NAME) ? null : modelName,
                selectedTarget.player(), selectedTarget.localPlayer(), selectedTarget.distanceSquared());
    }

    private void selectTarget(ModelEntityTarget target) {
        selectedTarget = target;
        currentModel = target.localPlayer() ? SERVICE.getCurrentModel()
                : target.modelName() == null ? UIConstants.DEFAULT_MODEL_NAME : target.modelName();
        targetScroll = animatedScroll = 0f;
    }

    private ModelSelectionApplicationService.ModelCard getSelectedCard() {
        for (ModelSelectionApplicationService.ModelCard card : modelCards) {
            if (card.modelId().equals(currentModel)) {
                return card;
            }
        }
        return null;
    }

    private void flushPendingActions(Minecraft minecraft) {
        if (pendingSettingsModel != null && minecraft.screen == this) {
            String modelName = pendingSettingsModel;
            pendingSettingsModel = null;
            minecraft.setScreen(new ModelSettingsScreen(modelName, this));
            return;
        }

        if (pendingClose && minecraft.screen == this) {
            pendingClose = false;
            minecraft.setScreen(null);
        }
    }

    private void closeAfterFailure(Throwable throwable) {
        LOGGER.error("[ModelSelector] Native selector failed and will close", throwable);
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen == this) {
            minecraft.setScreen(null);
        }
    }

    private static String shorten(String value, int maxChars) {
        if (value == null || value.length() <= maxChars) {
            return value == null ? "" : value;
        }
        if (maxChars <= 3) {
            return value.substring(0, Math.max(0, maxChars));
        }
        return value.substring(0, maxChars - 2) + "..";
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

    private record Layout(UiRect panel, UiRect header, UiRect listBox,
                          UiRect doneButton, UiRect refreshButton, UiRect settingsButton, UiRect folderButton) {
        static Layout empty() {
            UiRect empty = UiRect.empty();
            return new Layout(empty, empty, empty, empty, empty, empty, empty);
        }
    }
}
