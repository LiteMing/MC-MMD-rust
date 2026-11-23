package com.shiroha.mmdskin.ui.wheel;

import com.shiroha.mmdskin.config.ConfigData;
import com.shiroha.mmdskin.player.render.ThirdPersonCamera;
import java.util.Locale;
import java.util.function.DoubleConsumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

public final class ThirdPersonCameraScreen extends Screen {
    private final ConfigData config;
    private final Runnable save;
    private float distance;
    private float yaw;
    private float pitch;
    private CameraType previousView;

    public ThirdPersonCameraScreen(ConfigData config, Runnable save) {
        super(Component.translatable("gui.mmdskin.camera.title"));
        this.config = config;
        this.save = save;
        var initial = new ThirdPersonCamera.Settings(config.thirdPersonDistance, config.thirdPersonYaw, config.thirdPersonPitch);
        distance = initial.distance();
        yaw = initial.yaw();
        pitch = initial.pitch();
    }

    @Override
    protected void init() {
        if (previousView == null && minecraft.options.getCameraType().isFirstPerson()) {
            previousView = minecraft.options.getCameraType();
            minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        }
        int w = Math.min(216, width - 24);
        int x = (width - w) / 2;
        int y = height / 2 - 34;
        addRenderableWidget(slider(x, y, w, "distance", 1, 12, distance, v -> distance = (float) v));
        addRenderableWidget(slider(x, y + 24, w, "yaw", -180, 180, yaw, v -> yaw = (float) v));
        addRenderableWidget(slider(x, y + 48, w, "pitch", -45, 45, pitch, v -> pitch = (float) v));
        int buttonWidth = (w - 6) / 2;
        addRenderableWidget(Button.builder(Component.translatable("controls.reset"), button -> {
            distance = 4;
            yaw = 0;
            pitch = 0;
            preview();
            rebuildWidgets();
        }).bounds(x, y + 77, buttonWidth, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> {
            config.thirdPersonDistance = distance;
            config.thirdPersonYaw = yaw;
            config.thirdPersonPitch = pitch;
            save.run();
            onClose();
        }).bounds(x + buttonWidth + 6, y + 77, buttonWidth, 20).build());
        preview();
    }

    private AbstractSliderButton slider(int x, int y, int width, String key, double min, double max, double initial,
                                       DoubleConsumer onChange) {
        return new AbstractSliderButton(x, y, width, 20, label(key, initial), (initial - min) / (max - min)) {
            @Override
            protected void updateMessage() {
                setMessage(label(key, min + (max - min) * value));
            }

            @Override
            protected void applyValue() {
                onChange.accept(min + (max - min) * value);
                preview();
            }
        };
    }

    private static Component label(String key, double value) {
        return Component.translatable("gui.mmdskin.camera." + key, String.format(Locale.ROOT, "%.1f", value));
    }

    private void preview() {
        ThirdPersonCamera.setPreview(new ThirdPersonCamera.Settings(distance, yaw, pitch));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, height / 2 - 55, width, height / 2 + 72, 0x80313744);
        graphics.drawCenteredString(font, title, width / 2, height / 2 - 50, 0xFFF0F2F7);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void removed() {
        ThirdPersonCamera.setPreview(null);
        if (previousView != null) {
            minecraft.options.setCameraType(previousView);
        }
        super.removed();
    }
}
