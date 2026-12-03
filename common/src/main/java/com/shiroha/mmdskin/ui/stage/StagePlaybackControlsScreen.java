package com.shiroha.mmdskin.ui.stage;

import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import com.shiroha.mmdskin.ui.chrome.TranslucentTrayChrome;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public final class StagePlaybackControlsScreen extends Screen {
    private static final float[] SPEEDS = {0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
    private final MMDCameraController stage;
    private TimelineSlider timeline;
    private Button speedButton;
    private int left;
    private int top;
    private int panelWidth;

    public StagePlaybackControlsScreen(MMDCameraController stage) {
        super(Component.translatable("gui.mmdskin.stage.controls"));
        this.stage = stage;
    }

    @Override
    protected void init() {
        panelWidth = Math.min(width - 16, 336);
        left = (width - panelWidth) / 2;
        top = height - 78;
        timeline = addRenderableWidget(new TimelineSlider());
        int buttonWidth = (panelWidth - 30) / 3;
        speedButton = addRenderableWidget(Button.builder(speedLabel(), button -> {
            float speed = SPEEDS[0];
            for (float candidate : SPEEDS) {
                if (candidate > stage.getPlaybackSpeed() + 0.001f) {
                    speed = candidate;
                    break;
                }
            }
            stage.setPlaybackSpeed(speed);
            button.setMessage(speedLabel());
        }).bounds(left + 10, top + 48, buttonWidth, 18).build());
        speedButton.active = stage.canControlTimeline();
        addRenderableWidget(Button.builder(cameraLabel(), button -> {
            stage.toggleFreeCamera();
            button.setMessage(cameraLabel());
        }).bounds(left + 15 + buttonWidth, top + 48, buttonWidth, 18).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> onClose())
                .bounds(left + 20 + 2 * buttonWidth, top + 48, buttonWidth, 18).build());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        TranslucentTrayChrome.drawPanel(graphics, left, top, panelWidth, 70);
        graphics.drawString(font, title, left + 10, top + 7, TranslucentTrayChrome.TITLE_TEXT, false);
        timeline.refresh();
        speedButton.setMessage(speedLabel());
        speedButton.active = stage.canControlTimeline();
        super.render(graphics, mouseX, mouseY, partialTick);
        if (stage.isFreeCamera()) {
            graphics.drawCenteredString(font, Component.translatable("gui.mmdskin.stage.free_camera_hint"),
                    width / 2, top - 12, TranslucentTrayChrome.BODY_TEXT);
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 1) {
            onClose();
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        stage.closePlaybackControls();
    }

    private Component speedLabel() {
        return Component.literal(String.format(Locale.ROOT, "%.2f×", stage.getPlaybackSpeed()));
    }

    private Component cameraLabel() {
        return Component.translatable(stage.isFreeCamera()
                ? "gui.mmdskin.stage.free_camera" : "gui.mmdskin.stage.stage_camera");
    }

    private static String formatTime(float frame) {
        long seconds = (long) (frame / 30f);
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    private final class TimelineSlider extends AbstractSliderButton {
        private boolean dragging;

        private TimelineSlider() {
            super(left + 10, top + 21, panelWidth - 20, 20, Component.empty(), 0);
            active = stage.canControlTimeline() && stage.getMaxFrame() > 0;
            refresh();
        }

        private void refresh() {
            if (!dragging && stage.getMaxFrame() > 0) value = stage.getCurrentFrame() / stage.getMaxFrame();
            updateMessage();
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            dragging = true;
            super.onClick(mouseX, mouseY);
        }

        @Override
        public void onRelease(double mouseX, double mouseY) {
            dragging = false;
            applyValue();
            super.onRelease(mouseX, mouseY);
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.literal(formatTime((float) value * stage.getMaxFrame())
                    + " / " + formatTime(stage.getMaxFrame())));
        }

        @Override
        protected void applyValue() {
            if (!dragging) stage.seekPlayback((float) value * stage.getMaxFrame());
        }
    }
}
