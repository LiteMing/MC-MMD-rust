package com.shiroha.mmdskin.ui.wheel;

import com.shiroha.mmdskin.player.render.InventoryRenderHelper;
import com.shiroha.mmdskin.player.animation.GesturePlayback;
import com.shiroha.mmdskin.ui.wheel.service.ActionOption;
import com.shiroha.mmdskin.ui.wheel.service.ActionWheelService;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

final class ActionPreviewScreen extends Screen {
    private final Screen parent;
    private final ActionWheelService service;
    private final ActionOption action;
    private float fraction;
    private float lastFrame;
    private AbstractSliderButton timeline;
    private boolean upperBody;
    private boolean loop;
    private int end = -1;
    private int fade = 180;
    private Button play;

    ActionPreviewScreen(Screen parent, ActionWheelService service, ActionOption action) {
        super(Component.translatable("gui.mmdskin.gesture.preview"));
        this.parent = parent;
        this.service = service;
        this.action = action;
    }

    @Override
    protected void init() {
        int w = Math.min(230, width - 24);
        int left = (width - w) / 2;
        int y = height - 100;
        timeline = addRenderableWidget(new AbstractSliderButton(left, y, w, 20, frameLabel(), fraction) {
            @Override protected void updateMessage() { setMessage(frameLabel()); }
            @Override protected void applyValue() { fraction = (float) value; }
        });
        int half = (w - 6) / 2;
        addRenderableWidget(CycleButton.onOffBuilder(upperBody).create(left, y + 23, half, 18,
                Component.translatable("gui.mmdskin.gesture.upper"), (button, value) -> upperBody = value));
        addRenderableWidget(CycleButton.onOffBuilder(loop).create(left + half + 6, y + 23, half, 18,
                Component.translatable("gui.mmdskin.gesture.loop"), (button, value) -> loop = value));
        numeric(left, y + 44, half, "end", end < 0 ? "" : Integer.toString(end), value -> end = value);
        numeric(left + half + 6, y + 44, half, "fade", Integer.toString(fade), value -> fade = Math.max(0, Math.min(2000, value)));
        addRenderableWidget(Button.builder(CommonComponents.GUI_BACK, button -> onClose())
                .bounds(left, y + 68, half, 20).build());
        play = addRenderableWidget(Button.builder(Component.translatable("gui.mmdskin.gesture.play"), button -> {
            int startFrame = Math.round(fraction * lastFrame);
            int endFrame = end < 0 ? Math.round(lastFrame) : Math.min(end, Math.round(lastFrame));
            var settings = new GesturePlayback(action.animId(), upperBody, loop, startFrame, endFrame, fade);
            service.selectAction(settings.encode());
            minecraft.setScreen(null);
        }).bounds(left + half + 6, y + 68, half, 20).build());
    }

    private void numeric(int x, int y, int w, String key, String value, java.util.function.IntConsumer change) {
        Component label = Component.translatable("gui.mmdskin.gesture." + key);
        EditBox field = new EditBox(font, x + w / 2, y, w - w / 2, 18, label);
        field.setMaxLength(7);
        field.setFilter(text -> text.matches("[0-9]*"));
        field.setValue(value);
        field.setResponder(text -> change.accept(text.isEmpty() ? -1 : Integer.parseInt(text)));
        addRenderableWidget(field);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        graphics.flush();
        int centerX = width / 2;
        if (minecraft.player != null) {
            lastFrame = InventoryRenderHelper.renderAction(action.animId(), fraction,
                    () -> InventoryScreen.renderEntityInInventoryFollowsMouse(graphics, centerX, height - 105,
                            Math.max(10, Math.min(68, (height - 135) / 2)), centerX - mouseX, height * 0.4f - mouseY,
                            minecraft.player));
        }
        timeline.active = lastFrame > 0;
        play.active = lastFrame > 0 && (end < 0 || end >= Math.round(lastFrame * fraction));
        timeline.setMessage(frameLabel());
        int w = Math.min(230, width - 24);
        int left = (width - w) / 2;
        int half = (w - 6) / 2;
        graphics.drawString(font, Component.translatable("gui.mmdskin.gesture.end"), left, height - 50, 0xFFD0D4DD);
        graphics.drawString(font, Component.translatable("gui.mmdskin.gesture.fade"), left + half + 6, height - 50, 0xFFD0D4DD);
        graphics.drawCenteredString(font, font.plainSubstrByWidth(action.displayName(), width - 24), centerX, 12, 0xFFF0F2F7);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private Component frameLabel() {
        return Component.translatable("gui.mmdskin.gesture.frame", Math.round(lastFrame * fraction), Math.round(lastFrame));
    }

    @Override public void onClose() { minecraft.setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }
}
