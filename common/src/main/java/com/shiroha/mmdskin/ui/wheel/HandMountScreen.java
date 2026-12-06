package com.shiroha.mmdskin.ui.wheel;

import com.shiroha.mmdskin.api.MmdSkinApi;
import com.shiroha.mmdskin.config.ModelConfigData.HandMount;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.player.render.InventoryRenderHelper;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;

final class HandMountScreen extends Screen {
    private static final String LANG = "gui.mmdskin.hand_mount.";
    private static final String[] AXES = {"X", "Y", "Z"};
    private static final int[] AXIS_COLORS = {0xFFEB7778, 0xFF75CF95, 0xFF83B2ED};
    private static final int STEP_BUTTON_WIDTH = 14;
    private static final int AXIS_HANDLE_WIDTH = 14;
    private final String model;
    private final Screen parent;
    private final HandMount[] mounts;
    private final EquipmentPreviewCamera previewCamera = new EquipmentPreviewCamera();
    private final EditBox[] coordinates = new EditBox[6];
    private List<String> bones = List.of();
    private List<String> matches = List.of();
    private boolean bonesLoaded;
    private boolean modelChanged;
    private boolean saveFailed;
    private EditBox bone;
    private Button save;
    private Button pickBone;
    private Button nextBone;
    private boolean leftHand;
    private boolean refreshing;
    private int matchIndex;
    private int panelX;
    private int previewX;
    private int top;
    private int panelWidth;
    private int previewWidth;
    private int draggedAxis = -1;
    private double dragValue;

    HandMountScreen(String model, Screen parent) {
        super(Component.translatable(LANG + "title"));
        this.model = model;
        this.parent = parent;
        var saved = ModelConfigManager.getConfig(model);
        mounts = new HandMount[]{saved.rightHandMount, saved.leftHandMount};
    }

    @Override
    protected void init() {
        previewCamera.cancelDrag();
        draggedAxis = -1;
        panelWidth = Math.min(226, width * 2 / 3 - 12);
        previewWidth = Math.min(112, width - panelWidth - 28);
        int start = (width - previewWidth - 12 - panelWidth) / 2;
        panelX = start + previewWidth + 12;
        previewX = start + previewWidth / 2;
        top = Math.max(6, (height - 188) / 2);
        addRenderableWidget(CycleButton.builder((HumanoidArm arm) ->
                        Component.translatable(LANG + (arm == HumanoidArm.LEFT ? "left" : "right")))
                .withValues(HumanoidArm.RIGHT, HumanoidArm.LEFT)
                .withInitialValue(leftHand ? HumanoidArm.LEFT : HumanoidArm.RIGHT).displayOnlyValue()
                .create(panelX, top + 15, panelWidth, 18, title, (button, arm) -> {
                    leftHand = arm == HumanoidArm.LEFT;
                    loadFields();
                }));
        bone = new EditBox(font, panelX, top + 48, panelWidth, 17, Component.translatable(LANG + "bone"));
        bone.setMaxLength(512);
        bone.setResponder(value -> {
            if (!refreshing) updateMatches();
            onEdit();
        });
        addRenderableWidget(bone);
        pickBone = addRenderableWidget(Button.builder(CommonComponents.EMPTY, button -> {
            if (!matches.isEmpty()) bone.setValue(matches.get(matchIndex));
        }).bounds(panelX, top + 67, panelWidth - 26, 16).build());
        nextBone = addRenderableWidget(Button.builder(Component.literal("›"), button -> {
            if (!matches.isEmpty()) matchIndex = (matchIndex + 1) % matches.size();
            updateMatchButtons();
        }).bounds(panelX + panelWidth - 22, top + 67, 22, 16).build());

        int axisWidth = (panelWidth - 8) / 3;
        for (int i = 0; i < coordinates.length; i++) {
            int axis = i;
            int x = panelX + i % 3 * (axisWidth + 4);
            int y = top + (i < 3 ? 99 : 133);
            var label = Component.translatable(LANG + (i < 3 ? "offset" : "rotation"))
                    .append(" ").append(AXES[i % 3]);
            var field = new EditBox(font, x + STEP_BUTTON_WIDTH + 1, y,
                    axisWidth - 2 * (STEP_BUTTON_WIDTH + 1), 17, label);
            field.setMaxLength(52);
            field.setFilter(value -> value.matches("-?[0-9]*\\.?[0-9]*"));
            field.setResponder(value -> onEdit());
            coordinates[i] = addRenderableWidget(field);
            addRenderableWidget(Button.builder(Component.literal("−"), button -> step(axis, -1))
                    .bounds(x, y, STEP_BUTTON_WIDTH, 17).build());
            addRenderableWidget(Button.builder(Component.literal("+"), button -> step(axis, 1))
                    .bounds(x + axisWidth - STEP_BUTTON_WIDTH, y, STEP_BUTTON_WIDTH, 17).build());
        }

        int buttonWidth = (panelWidth - 8) / 3;
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> onClose())
                .bounds(panelX, top + 160, buttonWidth, 20).build());
        addRenderableWidget(Button.builder(Component.translatable(LANG + "reset"), button -> {
            mounts[handIndex()] = null;
            saveFailed = false;
            loadFields();
        }).bounds(panelX + buttonWidth + 4, top + 160, buttonWidth, 20).build());
        save = addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> {
            if (!isModelSelected()) return;
            try {
                ModelConfigManager.saveHandMounts(model, mounts[0], mounts[1]);
                onClose();
            } catch (IOException e) {
                saveFailed = true;
            }
        }).bounds(panelX + 2 * (buttonWidth + 4), top + 160, buttonWidth, 20).build());
        loadFields();
        tick();
    }

    @Override
    public void tick() {
        boolean changed = !isModelSelected();
        if (modelChanged != changed) {
            modelChanged = changed;
            updateButtons();
        }
        if (modelChanged || bonesLoaded) return;
        var info = MmdSkinApi.getModelInfo(minecraft.player);
        if (info == null) return;
        bones = info.getBoneNames().stream().filter(name -> !name.isBlank()).distinct().sorted().toList();
        bonesLoaded = true;
        updateMatches();
        onEdit();
    }

    private boolean isModelSelected() {
        var player = minecraft.player;
        return player != null && model.equals(PlayerModelSyncService.getPlayerModel(
                player.getUUID(), player.getName().getString(), true));
    }

    private int handIndex() {
        return leftHand ? 1 : 0;
    }

    private void loadFields() {
        refreshing = true;
        matchIndex = 0;
        var mount = mounts[handIndex()];
        bone.setValue(mount == null ? "" : mount.bone());
        float[] values = mount == null ? new float[6]
                : new float[]{mount.x(), mount.y(), mount.z(), mount.pitch(), mount.yaw(), mount.roll()};
        for (int i = 0; i < values.length; i++) {
            coordinates[i].setValue(new BigDecimal(Float.toString(values[i])).stripTrailingZeros().toPlainString());
        }
        refreshing = false;
        updateMatches();
        updateButtons();
    }

    private void updateMatches() {
        String query = bone.getValue().strip().toLowerCase(Locale.ROOT);
        matches = bones.stream().filter(name -> name.toLowerCase(Locale.ROOT).contains(query)).toList();
        matchIndex = 0;
        updateMatchButtons();
    }

    private void onEdit() {
        if (refreshing) return;
        saveFailed = false;
        String name = bone.getValue().strip();
        float[] values = readCoordinates();
        if (values != null && (name.isEmpty() || bones.contains(name))) {
            var updated = new HandMount(name, values[0], values[1], values[2], values[3], values[4], values[5]);
            mounts[handIndex()] = name.isEmpty() && updated.x() == 0 && updated.y() == 0 && updated.z() == 0
                    && updated.pitch() == 0 && updated.yaw() == 0 && updated.roll() == 0 ? null : updated;
        }
        updateButtons();
    }

    private float[] readCoordinates() {
        float[] values = new float[coordinates.length];
        for (int i = 0; i < values.length; i++) {
            try {
                values[i] = Float.parseFloat(coordinates[i].getValue());
            } catch (NumberFormatException ignored) {
                return null;
            }
            if (!Float.isFinite(values[i]) || Math.abs(values[i]) > (i < 3 ? 80 : 360)) return null;
        }
        return values;
    }

    private double axisValue(int axis) {
        try {
            double value = Double.parseDouble(coordinates[axis].getValue());
            return Double.isFinite(value) ? value : 0;
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private void step(int axis, int direction) {
        double increment = axis < 3 ? 0.1 : 1;
        if (hasShiftDown()) increment *= 0.1;
        setAxis(axis, axisValue(axis) + direction * increment);
    }

    private void setAxis(int axis, double value) {
        double limit = axis < 3 ? 80 : 360;
        double clamped = Mth.clamp(value, -limit, limit);
        coordinates[axis].setValue(BigDecimal.valueOf(clamped).setScale(5, RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString());
    }

    private static int axisHandleX(EditBox field) {
        return field.getX() + field.getWidth() + STEP_BUTTON_WIDTH - 12;
    }

    private boolean overAxis(int axis, double mouseX, double mouseY) {
        var field = coordinates[axis];
        int x = axisHandleX(field);
        return mouseX >= x && mouseX < x + AXIS_HANDLE_WIDTH
                && mouseY >= field.getY() - 13 && mouseY < field.getY();
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && !modelChanged) {
            for (int axis = 0; axis < coordinates.length; axis++) {
                if (!overAxis(axis, mouseX, mouseY)) continue;
                draggedAxis = axis;
                dragValue = axisValue(axis);
                return true;
            }
        }
        if (draggedAxis < 0 && inPreview(mouseX, mouseY) && previewCamera.press(mouseX, mouseY, button)) {
            setFocused(null);
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double deltaX, double deltaY) {
        if (previewCamera.drag(x, y, button, deltaX, deltaY)) return true;
        if (button != 0 || draggedAxis < 0) return super.mouseDragged(x, y, button, deltaX, deltaY);
        double sensitivity = draggedAxis < 3 ? 0.06 : 0.6;
        if (hasShiftDown()) sensitivity *= 0.1;
        double limit = draggedAxis < 3 ? 80 : 360;
        dragValue = Mth.clamp(dragValue + deltaX * sensitivity, -limit, limit);
        setAxis(draggedAxis, dragValue);
        return true;
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (previewCamera.release(button)) return true;
        if (button == 0 && draggedAxis >= 0) {
            draggedAxis = -1;
            return true;
        }
        return super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        if (!inPreview(x, y)) return super.mouseScrolled(x, y, delta);
        previewCamera.zoom(delta);
        return true;
    }

    private boolean inPreview(double x, double y) {
        int left = previewX - previewWidth / 2;
        return minecraft.player != null && !modelChanged && x >= left && x < left + previewWidth
                && y >= top + 15 && y < top + 143;
    }

    private void updateButtons() {
        String selected = bone.getValue().strip();
        save.active = !modelChanged && (selected.isEmpty() || bones.contains(selected)) && readCoordinates() != null;
    }

    private void updateMatchButtons() {
        pickBone.active = !matches.isEmpty();
        nextBone.active = matches.size() > 1;
        pickBone.setMessage(matches.isEmpty() ? Component.translatable(LANG + (bonesLoaded ? "no_match" : "loading"))
                : Component.literal(font.plainSubstrByWidth(matches.get(matchIndex), pickBone.getWidth() - 12)));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        graphics.drawString(font, title, panelX, top + 2, 0xFFF0F2F7);
        graphics.drawString(font, Component.translatable(LANG + "bone"), panelX, top + 37, 0xFFD0D4DD);
        graphics.drawString(font, Component.translatable(LANG + "offset"), panelX, top + 86, 0xFFD0D4DD);
        graphics.drawString(font, Component.translatable(LANG + "rotation"), panelX, top + 120, 0xFFD0D4DD);
        for (int i = 0; i < coordinates.length; i++) {
            var field = coordinates[i];
            int x = axisHandleX(field);
            boolean highlighted = draggedAxis == i || overAxis(i, mouseX, mouseY);
            graphics.fill(x, field.getY() - 13, x + AXIS_HANDLE_WIDTH, field.getY() - 1,
                    highlighted ? 0xFF414A58 : 0xFF262B34);
            graphics.drawCenteredString(font, AXES[i % 3], x + AXIS_HANDLE_WIDTH / 2, field.getY() - 11,
                    AXIS_COLORS[i % 3]);
        }
        if (saveFailed || modelChanged) {
            graphics.drawWordWrap(font, Component.translatable(LANG + (modelChanged ? "model_changed" : "save_failed")),
                    panelX, top + 184, panelWidth, 0xFFF19B9B);
        }
        if (minecraft.player != null && !modelChanged) {
            var player = minecraft.player;
            int previewLeft = previewX - previewWidth / 2;
            graphics.fill(previewLeft, top + 15, previewLeft + previewWidth, top + 143, 0xA013161C);
            graphics.enableScissor(previewLeft, top + 15, previewLeft + previewWidth, top + 143);
            try {
                InventoryRenderHelper.renderHandMount(model, leftHand, mounts[handIndex()], () ->
                        previewCamera.render(graphics, previewX, top + 131, 46, player));
            } finally {
                graphics.disableScissor();
            }
            graphics.drawWordWrap(font, Component.translatable(LANG + "controls"), previewLeft, top + 150,
                    previewWidth, 0xFFD0D4DD);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
