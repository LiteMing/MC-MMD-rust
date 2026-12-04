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
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.joml.Vector2d;
import org.lwjgl.glfw.GLFW;

public final class StagePlaybackControlsScreen extends Screen {
    private static final float[] SPEEDS = {0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
    private final MMDCameraController stage;
    private TimelineSlider timeline;
    private Button speedButton;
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
        top = height - 78;
        layoutArrangement();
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
        ModelPartPicker.finishFrame(this);
        if (morphDrag.active()) ModelPartPicker.drawOutline(this);
        if (arrangement != null) arrangement.render(graphics, font, mouseX, mouseY);
        TranslucentTrayChrome.drawPanel(graphics, left, top, panelWidth, 70);
        graphics.drawString(font, title, left + 10, top + 7, TranslucentTrayChrome.TITLE_TEXT, false);
        timeline.refresh();
        speedButton.setMessage(speedLabel());
        speedButton.active = stage.canControlTimeline();
        super.render(graphics, mouseX, mouseY, partialTick);
        morphDrag.draw(graphics, font);
        boolean overControls = mouseX >= left && mouseX < left + panelWidth && mouseY >= top;
        morphDrag.hover(graphics, font, minecraft.isWindowActive() && hasAltDown() && stage.hasPlaybackControls()
                && stage.isMouseReleased() && !isDragging() && pressPosition == null && !overControls
                && (arrangement == null || !arrangement.contains(mouseX, mouseY)), 0, mouseX, mouseY);
        graphics.drawCenteredString(font, Component.translatable("gui.mmdskin.stage.model_interaction"),
                width / 2, top - 12, TranslucentTrayChrome.BODY_TEXT);
        if (stage.isFreeCamera()) {
            graphics.drawCenteredString(font, Component.translatable("gui.mmdskin.stage.free_camera_hint"),
                    width / 2, top - 24, TranslucentTrayChrome.BODY_TEXT);
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            onClose();
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (arrangement != null && arrangement.click(mouseX, mouseY)) return true;
            boolean overControls = mouseX >= left && mouseX < left + panelWidth && mouseY >= top;
            if (!overControls && hasAltDown() && stage.hasPlaybackControls() && stage.isMouseReleased()
                    && (arrangement == null || !arrangement.contains(mouseX, mouseY))) {
                cancelModelDrag();
                morphDrag.press(0, null, mouseX, mouseY, null);
                return true;
            }
            if (!overControls && stage.hasPlaybackControls() && stage.isMouseReleased()
                    && (hasControlDown() || hasShiftDown())) {
                ModelGrabController.clear();
                pressPosition = toNdc(mouseX, mouseY);
                dragPosition = pressPosition;
                arranging = hasControlDown();
                released = false;
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (button == 0 && morphDrag.active()) { morphDrag.move(x, y); return true; }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (pressPosition != null) {
                dragPosition = toNdc(x, y);
                return true;
            }
            if (arrangement != null && arrangement.drag(x, y)) return true;
        }
        return super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (button == 0 && morphDrag.active()) { morphDrag.release(x, y); return true; }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (pressPosition != null) {
                dragPosition = toNdc(x, y);
                released = true;
                return true;
            }
            if (arrangement != null && arrangement.release()) return true;
        }
        return super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        return (arrangement != null && arrangement.scroll(mouseX, mouseY, delta))
                || super.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (stage.isMouseReleased() && stage.hasPlaybackControls() && pressPosition == null && !isDragging()
                && morphDrag.historyShortcut(keyCode, modifiers, null, 0, null, null)) return true;
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void tick() {
        if (!minecraft.isWindowActive() || !stage.isMouseReleased()) {
            morphDrag.cancel();
            cancelModelDrag();
            if (arrangement != null) arrangement.release();
        }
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
