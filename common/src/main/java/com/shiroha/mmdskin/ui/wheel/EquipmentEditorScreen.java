package com.shiroha.mmdskin.ui.wheel;

import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.player.render.EquipmentAttachments;
import com.shiroha.mmdskin.player.render.EquipmentAttachments.Attachment;
import com.shiroha.mmdskin.player.animation.AnimationStateManager;
import com.shiroha.mmdskin.ui.selector.ModelAnimationScreen;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EquipmentSlot;
import org.lwjgl.glfw.GLFW;
import org.joml.Vector2f;
import org.joml.Vector3f;

public final class EquipmentEditorScreen extends Screen {
    private static final String LANG = "gui.mmdskin.equipment.";
    private static final int[] AXIS_COLORS = {0xFFEB7778, 0xFF75CF95, 0xFF83B2ED};
    private static final String[] AXES = {"X", "Y", "Z"};
    private static Attachment clipboard;

    private enum Tool { MOVE, ROTATE, SCALE }

    private final String model;
    private final EquipmentPreviewCamera previewCamera = new EquipmentPreviewCamera();
    private final float[] translation = new float[3];
    private final float[] rotation = new float[3];
    private final EditBox[] axisFields = new EditBox[3];
    private final Vector2f[] handles = {new Vector2f(), new Vector2f(), new Vector2f()};
    private final Vector2f origin = new Vector2f();
    private final Vector2f dragDirection = new Vector2f();
    private EquipmentSlot slot = EquipmentSlot.MAINHAND;
    private Tool tool = Tool.MOVE;
    private String key = "";
    private String asset = "";
    private String bone = "";
    private String assetError = "";
    private boolean stow;
    private boolean centerPivot;
    private float handScale;
    private float scale = 1;
    private int dragging = -1;
    private float dragValue;
    private boolean projectedHandles;
    private int panelX;
    private int top;
    private int previewX;
    private int previewWidth;
    private int panelWidth;
    private Button save;
    private Button actions;
    private CycleButton<ModelCatalogEntry.EquipmentAsset> assetPicker;

    public EquipmentEditorScreen(String model) {
        super(Component.translatable(LANG + "title"));
        this.model = model;
    }

    @Override
    protected void init() {
        if (minecraft.player == null) return;
        previewCamera.cancelDrag();
        dragging = -1;
        if (key.isEmpty()) loadSlot();
        int totalWidth = Math.min(354, width - 20);
        int left = (width - totalWidth) / 2;
        top = Math.max(4, (height - 208) / 2);
        previewWidth = totalWidth / 3;
        panelX = left + previewWidth + 8;
        panelWidth = totalWidth - previewWidth - 8;
        previewX = left + previewWidth / 2;
        addRenderableWidget(CycleButton.builder((EquipmentSlot value) -> Component.translatable(LANG + value.getName()))
                .withValues(EquipmentSlot.values()).withInitialValue(slot).displayOnlyValue()
                .create(panelX, top + 16, panelWidth, 18, Component.translatable(LANG + "slot"), (button, value) -> {
                    slot = value;
                    loadSlot();
                    rebuildWidgets();
                }));
        List<ModelCatalogEntry.EquipmentAsset> assets = ModelCatalogEntry.equipmentAssetsForModel(model);
        if (assets.stream().noneMatch(option -> option.key().equals(asset)) && !asset.isEmpty()) {
            assets = new java.util.ArrayList<>(assets);
            assets.add(new ModelCatalogEntry.EquipmentAsset(asset,
                    Component.translatable(LANG + "asset.custom", asset).getString()));
        }
        List<ModelCatalogEntry.EquipmentAsset> assetOptions = new java.util.ArrayList<>();
        assetOptions.add(new ModelCatalogEntry.EquipmentAsset("",
                Component.translatable(LANG + "asset.none").getString()));
        assetOptions.addAll(assets);
        ModelCatalogEntry.EquipmentAsset selectedAsset = assetOptions.stream()
                .filter(option -> option.key().equals(asset)).findFirst().orElse(assetOptions.get(0));
        assetPicker = addRenderableWidget(CycleButton.builder((ModelCatalogEntry.EquipmentAsset option) ->
                        Component.literal(fitAssetLabel(option.displayName(), panelWidth - 14)))
                .withValues(assetOptions).withInitialValue(selectedAsset).displayOnlyValue()
                .create(panelX, top + 49, panelWidth, 18, Component.translatable(LANG + "asset"), (button, value) -> {
                    asset = value.key();
                    button.setTooltip(Tooltip.create(Component.literal(value.displayName())));
                    updatePreview();
                }));
        assetPicker.setTooltip(Tooltip.create(Component.literal(selectedAsset.displayName())));
        field(top + 78, "bone", bone, value -> {
            bone = value;
            updatePreview();
        });
        int half = (panelWidth - 4) / 2;
        addRenderableWidget(CycleButton.builder((Tool value) -> Component.translatable(LANG + value.name().toLowerCase(Locale.ROOT)))
                .withValues(Tool.values()).withInitialValue(tool).displayOnlyValue()
                .create(panelX, top + 102, half, 18, Component.translatable(LANG + "tool"), (button, value) -> {
                    tool = value;
                    refreshAxes();
                }));
        addRenderableWidget(CycleButton.onOffBuilder(stow)
                .create(panelX + half + 4, top + 102, panelWidth - half - 4, 18,
                        Component.translatable(LANG + "stow"), (button, value) -> {
                            stow = value;
                            updatePreview();
                        }));
        int axisWidth = (panelWidth - 8) / 3;
        for (int i = 0; i < axisFields.length; i++) {
            int axis = i;
            axisFields[i] = new EditBox(font, panelX + i * (axisWidth + 4), top + 136, axisWidth, 17,
                    Component.literal(AXES[i]));
            axisFields[i].setMaxLength(12);
            axisFields[i].setFilter(value -> value.matches("-?[0-9]*\\.?[0-9]*"));
            axisFields[i].setResponder(value -> {
                try {
                    setAxis(axis, Float.parseFloat(value));
                } catch (NumberFormatException ignored) {
                    return;
                }
                updatePreview();
            });
            addRenderableWidget(axisFields[i]);
        }
        refreshAxes();
        addRenderableWidget(Button.builder(Component.translatable("gui.mmdskin.hand_mount.title"),
                button -> minecraft.setScreen(new HandMountScreen(model, this)))
                .bounds(left, top + 163, previewWidth, 20).build());
        actions = addRenderableWidget(Button.builder(Component.translatable(LANG + "actions"), button -> {
            var item = minecraft.player.getItemBySlot(slot);
            if (item.isEmpty() || slot.getType() != EquipmentSlot.Type.HAND) return;
            var arm = minecraft.player.getMainArm();
            if (slot == EquipmentSlot.OFFHAND) arm = arm.getOpposite();
            minecraft.setScreen(new ModelAnimationScreen(model, this,
                    AnimationStateManager.equipmentActions(item, arm), item.getHoverName()));
        }).bounds(panelX, top + 163, panelWidth, 20).build());
        tick();
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> onClose())
                .bounds(panelX, top + 186, half, 20).build());
        save = addRenderableWidget(Button.builder(Component.translatable(LANG + "save"), button -> save())
                .bounds(panelX + half + 4, top + 186, panelWidth - half - 4, 20).build());
        updatePreview();
    }

    @Override
    public void tick() {
        if (actions != null) actions.active = minecraft.player != null && slot.getType() == EquipmentSlot.Type.HAND
                && !minecraft.player.getItemBySlot(slot).isEmpty()
                && key.equals(EquipmentAttachments.key(minecraft.player, slot));
    }

    private void field(int y, String label, String text, java.util.function.Consumer<String> change) {
        EditBox field = new EditBox(font, panelX, y, panelWidth, 17, Component.translatable(LANG + label));
        field.setMaxLength(128);
        field.setValue(text);
        field.setResponder(change);
        addRenderableWidget(field);
    }

    private String fitAssetLabel(String value, int maxWidth) {
        if (font.width(value) <= maxWidth) return value;
        String shortened = value;
        while (!shortened.isEmpty() && font.width(shortened + "…") > maxWidth) {
            shortened = shortened.substring(0, shortened.length() - 1);
        }
        return shortened.isEmpty() ? value : shortened + "…";
    }

    private void loadSlot() {
        key = EquipmentAttachments.key(minecraft.player, slot);
        Attachment binding = key.isEmpty() ? null : EquipmentAttachments.get(model, key);
        load(binding == null ? new Attachment("", "", false, 0, 0, 0, 0, 0, 0, 1) : binding);
    }

    private void load(Attachment value) {
        asset = value.asset();
        bone = value.bone();
        stow = value.stow();
        translation[0] = value.x();
        translation[1] = value.y();
        translation[2] = value.z();
        rotation[0] = value.pitch();
        rotation[1] = value.yaw();
        rotation[2] = value.roll();
        scale = value.scale();
        centerPivot = value.centerPivot();
        handScale = value.handScale();
    }

    private Attachment attachment() {
        return new Attachment(asset, bone, stow, translation[0], translation[1], translation[2],
                rotation[0], rotation[1], rotation[2], scale, centerPivot, handScale);
    }

    private void updatePreview() {
        EquipmentAttachments.setPreview(model, key, key.isEmpty() ? null : attachment());
        if (save != null) save.active = !key.isEmpty();
        assetError = "";
    }

    private void save() {
        if (minecraft.player == null || !key.equals(EquipmentAttachments.key(minecraft.player, slot))) {
            assetError = "changed";
            return;
        }
        var binding = attachment();
        if (!binding.asset().isEmpty() && ModelCatalogEntry.findEquipment(binding.asset()) == null) {
            assetError = "missing";
            return;
        }
        try {
            EquipmentAttachments.save(model, key, binding);
            onClose();
        } catch (IOException e) {
            assetError = "write";
        }
    }

    private void refreshAxes() {
        for (int axis = 0; axis < axisFields.length; axis++) {
            axisFields[axis].visible = tool != Tool.SCALE || axis == 0;
            axisFields[axis].setValue(String.format(Locale.ROOT, "%.2f", axisValue(axis)));
        }
    }

    private float axisValue(int axis) {
        return switch (tool) {
            case MOVE -> translation[axis];
            case ROTATE -> rotation[axis];
            case SCALE -> scale;
        };
    }

    private void setAxis(int axis, float value) {
        switch (tool) {
            case MOVE -> translation[axis] = net.minecraft.util.Mth.clamp(value, -80, 80);
            case ROTATE -> rotation[axis] = net.minecraft.util.Mth.clamp(value, -360, 360);
            case SCALE -> scale = net.minecraft.util.Mth.clamp(value, 0.01f, 20);
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (button == 0 && projectedHandles && inPreview(x, y)) {
            for (int i = 0; i < (tool == Tool.SCALE ? 1 : 3); i++) {
                if (handles[i].distanceSquared((float) x, (float) y) <= 49) {
                    dragging = i;
                    dragValue = axisValue(i);
                    dragDirection.set(handles[i]).sub(origin).normalize();
                    return true;
                }
            }
        }
        int axis = (int) ((x - (previewX - 25)) / 18);
        if (button == 0 && x >= previewX - 25 && axis >= 0 && axis < (tool == Tool.SCALE ? 1 : 3)
                && y >= top + 143 && y < top + 160) {
            dragging = axis;
            dragValue = axisValue(axis);
            dragDirection.set(1, -1);
            return true;
        }
        if (dragging < 0 && inPreview(x, y) && previewCamera.press(x, y, button)) {
            setFocused(null);
            return true;
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (previewCamera.drag(x, y, button, dx, dy)) return true;
        if (button != 0 || dragging < 0) return super.mouseDragged(x, y, button, dx, dy);
        float sensitivity = tool == Tool.ROTATE ? 1 : tool == Tool.MOVE ? 0.12f : 0.02f;
        if (hasShiftDown()) sensitivity *= 0.2f;
        dragValue += (float) (dx * dragDirection.x + dy * dragDirection.y) * sensitivity;
        float value = dragValue;
        if (hasControlDown()) {
            float step = tool == Tool.ROTATE ? 5 : tool == Tool.MOVE ? 0.5f : 0.1f;
            value = Math.round(value / step) * step;
        }
        setAxis(dragging, value);
        refreshAxes();
        return true;
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (previewCamera.release(button)) return true;
        if (dragging >= 0 && button == 0) {
            dragging = -1;
            updatePreview();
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
        return minecraft.player != null && x >= left && x < left + previewWidth && y >= top + 16 && y < top + 137;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!(getFocused() instanceof EditBox)) {
            if (isCopy(keyCode)) {
                clipboard = attachment();
                return true;
            }
            if (isPaste(keyCode) && clipboard != null) {
                load(new Attachment(asset, bone, stow, clipboard.x(), clipboard.y(), clipboard.z(),
                        clipboard.pitch(), clipboard.yaw(), clipboard.roll(), clipboard.scale(), centerPivot, handScale));
                refreshAxes();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_X) {
                if (hasShiftDown() && slot.getType() == EquipmentSlot.Type.HAND && !asset.isBlank()) {
                    mirrorToOtherHand();
                    return true;
                }
                translation[0] = -translation[0];
                rotation[1] = -rotation[1];
                rotation[2] = -rotation[2];
                refreshAxes();
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void mirrorToOtherHand() {
        EquipmentSlot other = slot == EquipmentSlot.MAINHAND ? EquipmentSlot.OFFHAND : EquipmentSlot.MAINHAND;
        String targetKey = EquipmentAttachments.key(minecraft.player, other);
        if (targetKey.isEmpty()) {
            assetError = "other_hand_empty";
            return;
        }
        Attachment source = attachment();
        Attachment target = EquipmentAttachments.get(model, targetKey);
        String targetBone = target == null ? "" : target.bone();
        slot = other;
        key = targetKey;
        load(new Attachment(source.asset(), targetBone, source.stow(), -source.x(), source.y(), source.z(),
                source.pitch(), -source.yaw(), -source.roll(), source.scale(), source.centerPivot(), source.handScale()));
        rebuildWidgets();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        int left = previewX - previewWidth / 2;
        graphics.fill(left, top + 16, left + previewWidth, top + 137, 0xA013161C);
        graphics.flush();
        if (minecraft.player != null) {
            EquipmentAttachments.beginPreviewFrame();
            graphics.enableScissor(left, top + 16, left + previewWidth, top + 137);
            try {
                previewCamera.render(graphics, previewX, top + 123, 48, minecraft.player);
                graphics.pose().pushPose();
                try {
                    graphics.pose().translate(0, 0, 100);
                    renderGizmo(graphics, left);
                } finally {
                    graphics.pose().popPose();
                }
            } finally {
                graphics.disableScissor();
            }
        }
        graphics.drawString(font, title, left, top + 2, 0xFFF0F2F7);
        String item = key.isEmpty() ? Component.translatable(LANG + "empty").getString() : key.substring(key.indexOf('/') + 1);
        graphics.drawString(font, font.plainSubstrByWidth(item, panelWidth), panelX, top + 2, 0xFFD0D4DD);
        graphics.drawString(font, Component.translatable(LANG + "asset"), panelX, top + 38, 0xFFD0D4DD);
        graphics.drawString(font, Component.translatable(LANG + "bone"), panelX, top + 67, 0xFFD0D4DD);
        int count = tool == Tool.SCALE ? 1 : 3;
        for (int i = 0; i < count; i++) {
            int x = previewX - 25 + i * 18;
            graphics.fill(x, top + 143, x + 16, top + 160, 0xFF23262D);
            graphics.drawCenteredString(font, tool == Tool.SCALE ? "S" : AXES[i], x + 8, top + 148, AXIS_COLORS[i]);
            graphics.drawString(font, AXES[i], axisFields[i].getX(), top + 125, AXIS_COLORS[i]);
        }
        if (!assetError.isEmpty()) {
            graphics.drawString(font, Component.translatable(LANG + assetError), left, top + 208, 0xFFF19B9B);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void renderGizmo(GuiGraphics graphics, int left) {
        var projection = EquipmentAttachments.previewTransform();
        projectedHandles = false;
        if (projection == null) return;
        toScreen(projection.transformProject(new Vector3f()), origin);
        if (origin.x < left || origin.x >= left + previewWidth || origin.y < top + 16 || origin.y >= top + 137) return;
        projectedHandles = true;
        for (int axis = 0; axis < (tool == Tool.SCALE ? 1 : 3); axis++) {
            Vector3f unit = new Vector3f();
            unit.setComponent(axis, 1);
            Vector2f end = handles[axis];
            toScreen(projection.transformProject(unit), end);
            end.sub(origin);
            if (end.lengthSquared() < 0.02f) end.set(0, -1);
            end.normalize(17).add(origin);
            for (int step = 0; step <= 17; step++) {
                float fraction = step / 17f;
                int x = Math.round(origin.x + (end.x - origin.x) * fraction);
                int y = Math.round(origin.y + (end.y - origin.y) * fraction);
                graphics.fill(x, y, x + 2, y + 2, AXIS_COLORS[axis]);
            }
            graphics.drawCenteredString(font, tool == Tool.SCALE ? "S" : AXES[axis],
                    Math.round(end.x), Math.round(end.y) - 4, AXIS_COLORS[axis]);
        }
    }

    private void toScreen(Vector3f position, Vector2f output) {
        output.set((position.x + 1) * width / 2, (1 - position.y) * height / 2);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void removed() {
        EquipmentAttachments.setPreview(null, null, null);
    }
}
