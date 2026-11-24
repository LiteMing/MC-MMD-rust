package com.shiroha.mmdskin.ui.wheel;

import com.shiroha.mmdskin.ui.config.ActionWheelConfigScreen;
import com.shiroha.mmdskin.ui.wheel.service.ActionOption;
import com.shiroha.mmdskin.ui.wheel.service.ActionWheelService;
import com.shiroha.mmdskin.ui.wheel.service.DefaultActionWheelService;
import com.shiroha.mmdskin.util.KeyMappingUtil;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/** 动作选择轮盘界面。 */
public class ActionWheelScreen extends AbstractWheelScreen {
    private static final WheelStyle STYLE = createTranslucentWheelStyle(0.80f, 0.25f);
    private static final int PAGE_SIZE = 10;

    private final ActionWheelService actionWheelService;
    private final List<ActionOption> actions;
    private final KeyMapping heldKey;
    private List<WheelEntry> pageEntries = List.of();
    private int page;

    public ActionWheelScreen() {
        this(new DefaultActionWheelService(), null);
    }

    public static void openFromHotkey(Minecraft client, KeyMapping key) {
        if (key.consumeClick() && client.screen == null && key.isDown()) {
            client.setScreen(new ActionWheelScreen(new DefaultActionWheelService(), key));
        }
    }

    private ActionWheelScreen(ActionWheelService actionWheelService, KeyMapping heldKey) {
        super(Component.translatable("gui.mmdskin.action_wheel"), STYLE);
        this.actionWheelService = actionWheelService;
        this.actions = List.copyOf(actionWheelService.loadActions());
        this.heldKey = heldKey;
        selectPage(0);
    }

    private void selectPage(int requestedPage) {
        page = Math.floorMod(requestedPage, pageCount());
        int start = page * PAGE_SIZE;
        List<WheelEntry> entries = new ArrayList<>();
        for (int i = start; i < Math.min(actions.size(), start + PAGE_SIZE); i++) {
            entries.add(new WheelEntry(actions.get(i).displayName(), null));
        }
        pageEntries = List.copyOf(entries);
        selectedSlot = -1;
    }

    private int pageCount() {
        return Math.max(1, (actions.size() + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    @Override
    protected int getSlotCount() {
        return pageEntries.size();
    }

    @Override
    protected void init() {
        super.init();
        initWheelLayout();

        if (heldKey == null) {
            this.addRenderableWidget(createWheelIconButton(Component.literal("⚙"), btn -> {
                this.minecraft.setScreen(new ActionWheelConfigScreen(this));
            }));
        }
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        renderWheelBase(guiGraphics, mouseX, mouseY, partialTick, pageEntries);
        if (actions.isEmpty()) {
            String message = heldKey == null ? "no_actions" : "empty";
            renderEmptyState(guiGraphics, Component.translatable("gui.mmdskin.action_wheel." + message));
        }
        String center = selectedSlot < 0
                ? Component.translatable("gui.mmdskin.select_action").getString()
                : actions.get(page * PAGE_SIZE + selectedSlot).displayName();
        renderCenterBubble(guiGraphics, fitText(center, Math.max(54, innerRadius * 2 - 4)), style.lineColor());
        if (pageCount() > 1) {
            guiGraphics.drawCenteredString(font, (page + 1) + " / " + pageCount(),
                    centerX, Math.min(height - 12, centerY + outerRadius + 6), 0xFFD0D0D0);
        }
        super.render(guiGraphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (pageCount() < 2 || delta == 0) return super.mouseScrolled(mouseX, mouseY, delta);
        selectPage(page + (delta < 0 ? 1 : -1));
        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (super.mouseReleased(mouseX, mouseY, button)) return true;
        if (heldKey != null && heldKey.matchesMouse(button)) return finishAt(mouseX, mouseY, true);
        if (button == 1 && heldKey == null) {
            updateSelectedSlot((int) mouseX, (int) mouseY);
            if (selectedSlot >= 0) {
                minecraft.setScreen(new ActionPreviewScreen(this, actionWheelService, actions.get(page * PAGE_SIZE + selectedSlot)));
                return true;
            }
        }
        return button == 0 && heldKey == null && finishAt(mouseX, mouseY, false);
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        if (heldKey != null && heldKey.matches(keyCode, scanCode)) {
            return finishAtCursor();
        }
        return super.keyReleased(keyCode, scanCode, modifiers);
    }

    @Override
    public void tick() {
        super.tick();
        if (heldKey != null && minecraft.screen == this) {
            if (!minecraft.isWindowActive()) onClose();
            else if (!KeyMappingUtil.isPhysicallyDown(heldKey, minecraft.getWindow().getWindow())) finishAtCursor();
        }
    }

    private boolean finishAtCursor() {
        var window = minecraft.getWindow();
        return finishAt(minecraft.mouseHandler.xpos() * width / window.getScreenWidth(),
                minecraft.mouseHandler.ypos() * height / window.getScreenHeight(), true);
    }

    private boolean finishAt(double mouseX, double mouseY, boolean closeOnEmpty) {
        if (minecraft.screen != this) return false;
        updateSelectedSlot((int) mouseX, (int) mouseY);
        if (selectedSlot >= 0) {
            actionWheelService.selectAction(actions.get(page * PAGE_SIZE + selectedSlot).animId());
            onClose();
            return true;
        }
        if (closeOnEmpty) onClose();
        return closeOnEmpty;
    }
}
