package com.shiroha.mmdskin.ui.stage;

import com.shiroha.mmdskin.config.ModelConfigData.ClayStroke;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.player.render.ModelClay;
import com.shiroha.mmdskin.player.render.ModelGrabController;
import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import com.shiroha.mmdskin.ui.chrome.TranslucentTrayChrome;
import com.shiroha.mmdskin.ui.selector.ClayHistoryPanel;
import com.shiroha.mmdskin.ui.selector.MorphDragGesture;
import com.shiroha.mmdskin.render.shader.ModelPartPicker;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import com.shiroha.mmdskin.ui.CursorOnlyScreen;
import net.minecraft.network.chat.Component;
import org.joml.Vector2d;
import org.lwjgl.glfw.GLFW;

public final class StagePlaybackControlsScreen extends CursorOnlyScreen {
    private final MMDCameraController stage;
    private TimelineSlider timeline;
    private SpeedSlider speedSlider;
    private Button pauseButton;
    private int left;
    private int top;
    private int panelWidth;
    private ClayHistoryPanel arrangement;
    private ManagedModel arrangementTarget;
    private String arrangementModelId;
    private Vector2d pressPosition;
    private Vector2d dragPosition;
    private boolean arranging;
    private boolean released;
    private final MorphDragGesture morphDrag = new MorphDragGesture(this);

    public StagePlaybackControlsScreen(MMDCameraController stage) {
        super(Component.translatable("gui.mmdskin.stage.controls"));
        this.stage = stage;
    }

    @Override
    protected void init() {
        cancelModelDrag();
        morphDrag.cancel();
        panelWidth = Math.min(width - 16, 336);
        left = (width - panelWidth) / 2;
        top = height - 100;
        layoutArrangement();
        timeline = addRenderableWidget(new TimelineSlider());
        speedSlider = addRenderableWidget(new SpeedSlider());
        int buttonWidth = (panelWidth - 30) / 3;
        pauseButton = addRenderableWidget(Button.builder(pauseLabel(), button -> {
            stage.togglePlaybackPause();
            button.setMessage(pauseLabel());
            speedSlider.refresh();
        }).bounds(left + 10, top + 68, buttonWidth, 18).build());
        pauseButton.active = stage.canControlTimeline();
        addRenderableWidget(Button.builder(cameraLabel(), button -> {
            stage.toggleFreeCamera();
            button.setMessage(cameraLabel());
        }).bounds(left + 15 + buttonWidth, top + 68, buttonWidth, 18).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> onClose())
                .bounds(left + 20 + 2 * buttonWidth, top + 68, buttonWidth, 18).build());
    }

    private boolean isTabDown() {
        return minecraft != null && minecraft.isWindowActive()
                && com.mojang.blaze3d.platform.InputConstants.isKeyDown(minecraft.getWindow().getWindow(), GLFW.GLFW_KEY_TAB);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        ModelPartPicker.finishFrame(this);
        boolean tabDown = isTabDown();
        boolean showMorphs = !cursorOnly() && minecraft.isWindowActive() && tabDown && stage.hasPlaybackControls()
                && stage.isMouseReleased() && !isDragging() && pressPosition == null;
        morphDrag.drawGuides(graphics, font, showMorphs, 0, mouseX, mouseY, (x, y) -> !overControls(x, y), tabDown);
        if (cursorOnly()) return;
        if (morphDrag.active()) ModelPartPicker.drawOutline(this);
        if (arrangement != null) arrangement.render(graphics, font, mouseX, mouseY);
        TranslucentTrayChrome.drawPanel(graphics, left, top, panelWidth, 92);
        graphics.drawString(font, title, left + 10, top + 7, TranslucentTrayChrome.TITLE_TEXT, false);
        Component hideHint = Component.translatable("gui.mmdskin.stage.hide_interface");
        graphics.drawString(font, hideHint, left + panelWidth - 10 - font.width(hideHint), top + 7,
                TranslucentTrayChrome.SUBTITLE_TEXT, false);
        timeline.refresh();
        speedSlider.refresh();
        pauseButton.setMessage(pauseLabel());
        pauseButton.active = stage.canControlTimeline();
        super.render(graphics, mouseX, mouseY, partialTick);
        morphDrag.draw(graphics, font);
        graphics.drawCenteredString(font, Component.translatable("gui.mmdskin.stage.model_interaction"),
                width / 2, top - 12, TranslucentTrayChrome.BODY_TEXT);
        if (stage.isFreeCamera()) {
            graphics.drawCenteredString(font, Component.translatable("gui.mmdskin.stage.free_camera_hint"),
                    width / 2, top - 24, TranslucentTrayChrome.BODY_TEXT);
        }
    }

    private boolean overControls(int x, int y) {
        return (x >= left && x < left + panelWidth && y >= top)
                || arrangement != null && arrangement.contains(x, y);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            onClose();
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (!cursorOnly() && arrangement != null && arrangement.click(mouseX, mouseY)) return true;
            boolean overControls = !cursorOnly() && mouseX >= left && mouseX < left + panelWidth && mouseY >= top;
            if (!overControls && isTabDown() && stage.hasPlaybackControls() && stage.isMouseReleased()
                    && (cursorOnly() || arrangement == null || !arrangement.contains(mouseX, mouseY))) {
                cancelModelDrag();
                morphDrag.press(0, null, mouseX, mouseY, null);
                return true;
            }
            if (!overControls && stage.hasPlaybackControls() && stage.isMouseReleased()
                    && (cursorOnly() || hasControlDown() || hasShiftDown())) {
                ModelGrabController.clear();
                pressPosition = toNdc(mouseX, mouseY);
                dragPosition = pressPosition;
                arranging = hasControlDown();
                released = false;
                return true;
            }
        }
        return cursorOnly() || super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (button == 0 && morphDrag.active()) { morphDrag.move(x, y); return true; }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (pressPosition != null) {
                dragPosition = toNdc(x, y);
                return true;
            }
            if (!cursorOnly() && arrangement != null && arrangement.drag(x, y)) return true;
        }
        return cursorOnly() || super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && getFocused() instanceof PlaybackSlider slider && slider.dragging) {
            setDragging(false);
            slider.onRelease(x, y);
            return true;
        }
        if (button == 0 && morphDrag.active()) { morphDrag.release(x, y); return true; }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (pressPosition != null) {
                dragPosition = toNdc(x, y);
                released = true;
                return true;
            }
            if (!cursorOnly() && arrangement != null && arrangement.release()) return true;
        }
        return cursorOnly() || super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (pressPosition != null && !arranging && !released) {
            ClayHistoryPanel.adjustSphereRadius(delta);
            return true;
        }
        return cursorOnly() || morphDrag.scroll(delta) || (arrangement != null && arrangement.scroll(mouseX, mouseY, delta))
                || super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_TAB) return true;
        if (stage.isMouseReleased() && stage.hasPlaybackControls() && pressPosition == null && !isDragging()
                && morphDrag.historyShortcut(keyCode, modifiers, null, 0, null, null)) return true;
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void tick() {
        super.tick();
        if (!minecraft.isWindowActive() || !stage.isMouseReleased()) {
            morphDrag.cancel();
            cancelModelDrag();
            if (arrangement != null) arrangement.release();
        }
    }

    @Override
    protected void interfaceVisibilityChanged() {
        if (timeline != null) timeline.dragging = false;
        if (speedSlider != null) speedSlider.dragging = false;
        if (arrangement != null) arrangement.release();
        if (morphDrag.active()) ModelPartPicker.clearSelection(this);
        else ModelPartPicker.cancel(this);
    }

    @Override
    public void removed() {
        morphDrag.cancel();
        ModelPartPicker.cancel(this);
        cancelModelDrag();
        super.removed();
    }

    public Vector2d grabMousePosition(boolean initial) {
        if (!stage.hasPlaybackControls() || !stage.isMouseReleased() || pressPosition == null) return null;
        return initial ? pressPosition : dragPosition;
    }

    public boolean isArranging() {
        return arranging && pressPosition != null;
    }

    public int arrangementFlags() {
        return arrangement == null ? 0 : arrangement.arrangementFlags();
    }

    public float patchRadius() {
        return arrangement == null ? ClayHistoryPanel.defaultPatchRadius() : arrangement.patchRadius();
    }

    public float sphereRadius() {
        return arrangement == null ? ClayHistoryPanel.defaultSphereRadius() : arrangement.sphereRadius();
    }

    public void showArrangement(ManagedModel target) {
        arrangementTarget = target;
        String modelId = target.modelName();
        if (arrangement != null && modelId.equals(arrangementModelId)) return;
        arrangementModelId = modelId;
        arrangement = new ClayHistoryPanel(ModelConfigManager.getConfig(modelId).clayStrokes,
                strokes -> ModelClay.save(modelId, strokes),
                () -> arrangementTarget.modelInstance().getModelHandle());
        layoutArrangement();
    }

    public void finishModelDrag() {
        if (!released || pressPosition == null) return;
        pressPosition = null;
        dragPosition = null;
        released = false;
        if (arranging && arrangementTarget != null) {
            ClayStroke stroke = ModelGrabController.finishClay(arrangementTarget.modelInstance().getModelHandle());
            if (stroke != null) arrangement.add(stroke);
        } else {
            ModelGrabController.clear();
        }
    }

    private void cancelModelDrag() {
        if (pressPosition == null) return;
        pressPosition = null;
        dragPosition = null;
        released = false;
        ModelGrabController.clear();
    }

    private void layoutArrangement() {
        if (arrangement != null) arrangement.layout(Math.min(162, width - 20), top - 16);
    }

    private Vector2d toNdc(double mouseX, double mouseY) {
        return new Vector2d(2d * mouseX / width - 1d, 1d - 2d * mouseY / height);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        stage.closePlaybackControls();
    }

    private Component pauseLabel() {
        return Component.translatable(stage.getPlaybackSpeed() == 0f
                ? "gui.mmdskin.stage.resume" : "gui.mmdskin.stage.pause");
    }

    private Component cameraLabel() {
        return Component.translatable(stage.isFreeCamera()
                ? "gui.mmdskin.stage.free_camera" : "gui.mmdskin.stage.stage_camera");
    }

    private static String formatTime(float frame) {
        long seconds = (long) (frame / 30f);
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    private abstract class PlaybackSlider extends AbstractSliderButton {
        boolean dragging;

        PlaybackSlider(int y) {
            super(left + 10, y, panelWidth - 20, 20, Component.empty(), 0);
        }

        @Override
        public void onClick(double mouseX, double mouseY) {
            dragging = true;
            super.onClick(mouseX, mouseY);
        }

        @Override
        public void onRelease(double mouseX, double mouseY) {
            if (!dragging) return;
            dragging = false;
            applyValue();
            super.onRelease(mouseX, mouseY);
        }
    }

    private final class SpeedSlider extends PlaybackSlider {
        private static final int STEPS_PER_MULTIPLIER = 20;

        SpeedSlider() {
            super(top + 44);
            refresh();
        }

        void refresh() {
            active = stage.canControlTimeline();
            if (!dragging) value = stage.getPlaybackSpeed() / MMDCameraController.MAX_PLAYBACK_SPEED;
            updateMessage();
        }

        private float selectedSpeed() {
            return (float) Math.round(value * MMDCameraController.MAX_PLAYBACK_SPEED * STEPS_PER_MULTIPLIER)
                    / STEPS_PER_MULTIPLIER;
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.translatable("gui.mmdskin.stage.speed", String.format(Locale.ROOT, "%.2f", selectedSpeed())));
        }

        @Override
        protected void applyValue() {
            if (!dragging) stage.setPlaybackSpeed(selectedSpeed());
        }

        @Override
        public boolean keyPressed(int key, int scanCode, int modifiers) {
            if (active && (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT)) {
                stage.setPlaybackSpeed(selectedSpeed() + (key == GLFW.GLFW_KEY_LEFT ? -1f : 1f) / STEPS_PER_MULTIPLIER);
                refresh();
                return true;
            }
            return super.keyPressed(key, scanCode, modifiers);
        }
    }

    private final class TimelineSlider extends PlaybackSlider {
        private TimelineSlider() {
            super(top + 21);
            refresh();
        }

        private void refresh() {
            active = stage.canControlTimeline() && stage.getMaxFrame() > 0;
            if (!dragging && stage.getMaxFrame() > 0) value = stage.getCurrentFrame() / stage.getMaxFrame();
            updateMessage();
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
